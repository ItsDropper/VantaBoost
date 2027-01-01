package dev.itsdropper.vantaboost.vulkan.mc;

import net.caffeinemc.mods.sodium.client.render.viewport.CameraTransform;
import net.caffeinemc.mods.sodium.client.render.chunk.region.RenderRegion;
import net.caffeinemc.mods.sodium.client.gl.buffer.GlTexelBuffer;
import net.caffeinemc.mods.sodium.client.SodiumClientMod;
import dev.itsdropper.vantaboost.vulkan.VkSodium;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.FilterMode;
import net.caffeinemc.mods.sodium.client.gl.attribute.GlVertexAttributeBinding;
import net.caffeinemc.mods.sodium.client.gl.device.MultiDrawBatch;
import net.caffeinemc.mods.sodium.client.gl.shader.GlProgram;
import net.caffeinemc.mods.sodium.client.gl.shader.ShaderConstants;
import net.caffeinemc.mods.sodium.client.gl.shader.ShaderLoader;
import net.caffeinemc.mods.sodium.client.gl.shader.ShaderParser;
import net.caffeinemc.mods.sodium.client.gl.tessellation.GlIndexType;
import net.caffeinemc.mods.sodium.client.render.chunk.shader.ChunkFogMode;
import net.caffeinemc.mods.sodium.client.render.chunk.shader.ChunkShaderInterface;
import net.caffeinemc.mods.sodium.client.render.chunk.shader.ChunkShaderOptions;
import net.caffeinemc.mods.sodium.client.render.chunk.terrain.TerrainRenderPass;
import net.caffeinemc.mods.sodium.client.render.chunk.vertex.format.ChunkVertexType;
import net.caffeinemc.mods.sodium.client.util.FogParameters;
import net.minecraft.client.Minecraft;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.textures.GpuSampler;
import net.minecraft.resources.Identifier;
import dev.itsdropper.vantaboost.vulkan.core.VkCore;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.*;

import static org.lwjgl.system.MemoryStack.stackPush;
import static org.lwjgl.vulkan.KHRPushDescriptor.vkCmdPushDescriptorSetWithTemplateKHR;
import static org.lwjgl.vulkan.VK13.*;

/**
 * Sodium's terrain on the Vulkan renderer: its own shaders (read from the installed Sodium, so they stay in step with
 * it) with their loose uniforms moved into a uniform block and push constants, and its multi-draws as one indirect draw
 * per region.
 */
public final class SodiumTerrain {
	/** vec3 u_RegionOffset, int u_CurrentTime, uint u_RegionID. */
	private static final int PUSH_BYTES = 20;
	static final String PUSH_BLOCK = "layout(push_constant) uniform VeloPush { vec3 u_RegionOffset; int u_CurrentTime; uint u_RegionID; };";
	/** What a pipeline binding is fed with. */
	private static final byte GLOBALS = 0, SECTION_TIMES = 1, BLOCK_TEXTURE = 2, LIGHT_TEXTURE = 3;
	/** The three uniforms Sodium sets per region; they become the push constant block. */
	private static final Pattern REGION_UNIFORM = Pattern.compile(
			"(?m)^[ \\t]*uniform[ \\t]+\\w+[ \\t]+(?:u_RegionOffset|u_CurrentTime|u_RegionID)[ \\t]*;[^\\n]*$");
	private static final List<String> INPUTS = List.of("a_Position", "a_Color", "a_TexCoord", "a_LightAndData");

	/** A program as Sodium sees it, holding our pipeline. */
	private static final class Program extends GlProgram<ChunkShaderInterface> {
		final Terrain terrain;

		Program(Terrain terrain) {
			super(1, context -> terrain);
			this.terrain = terrain;
		}

		@Override
		public void bind() {
		}

		@Override
		public void unbind() {
		}

		@Override
		public void delete() {
		}
	}

	/** The state Sodium sets on its shader interface, kept until the draw. */
	private final class Terrain implements ChunkShaderInterface {
		VkPipelines.Compiled pipeline;
		/** {@link #GLOBALS} and so on, per binding of the pipeline: names are compared once, not on every draw. */
		byte[] slots;
		final long push = MemoryUtil.nmemCalloc(1, PUSH_BYTES);
		int vertexStride;
		boolean meshVertexLayoutSupported;
		String meshTaskSource;
		String meshVertexSource;
		String meshFragmentSource;
		VkMeshPipeline meshPipeline;
		boolean meshFailed;
		boolean meshLimitFallbackLogged;
		int meshColorFormat;
		int meshDepthFormat;
		VkGpuTextureView color;
		VkGpuTextureView depth;
		VkRenderPassImpl.Texture blocks;
		VkRenderPassImpl.Texture light;
		/** Sodium's matrices, fog and atlas constants for this frame: its std140 u_Globals block. */
		GpuBufferSlice globals;
		/** When each section was built, 256 ints per region: what Sodium's GL path reads through a texel buffer. */
		VkGpuBuffer sectionTimes;
		TerrainRenderPass terrainPass;

		@Override
		public void setupState(TerrainRenderPass pass, FogParameters fog, GpuSampler blockSampler,
				GpuBufferSlice uniformData, GlTexelBuffer sectionTimeInfo) {
			RenderTarget target = pass.getTarget();
			color = (VkGpuTextureView) target.getColorTextureView();
			depth = (VkGpuTextureView) target.getDepthTextureView();
			Minecraft client = Minecraft.getInstance();
			blocks = new VkRenderPassImpl.Texture((VkGpuTextureView) pass.getAtlas(), (VkGpuSampler) blockSampler);
			light = new VkRenderPassImpl.Texture((VkGpuTextureView) client.gameRenderer.levelLightmap(),
					(VkGpuSampler) RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR));
			globals = uniformData;
			sectionTimes = (VkGpuBuffer) VkSodium.texelSource(sectionTimeInfo.handle());
		}

		@Override
		public void resetState() {
		}

		@Override
		public void setRegionData(CameraTransform camera, RenderRegion region) {
			MemoryUtil.memPutFloat(push, (region.getOriginX() - camera.intX) - camera.fracX);
			MemoryUtil.memPutFloat(push + 4, (region.getOriginY() - camera.intY) - camera.fracY);
			MemoryUtil.memPutFloat(push + 8, (region.getOriginZ() - camera.intZ) - camera.fracZ);
			MemoryUtil.memPutInt(push + 12, Math.toIntExact(System.currentTimeMillis() - region.getCreationTime()));
			MemoryUtil.memPutInt(push + 16, region.getId());
		}

		void destroy() {
			if (meshPipeline != null) {
				meshPipeline.close();
				meshPipeline = null;
			}
			pipeline.destroy();
			MemoryUtil.nmemFree(push);
		}
	}

	private final VkGpuDevice device;
	private final TerrainRegionRegistry regions = new TerrainRegionRegistry();
	private final Map<TerrainRenderPass, Program> programs = new IdentityHashMap<>();
	private Terrain active;

	private long epoch;
	private long boundPipeline;
	private long boundVertex;
	private long boundVertexOffset;
	private long boundIndex;
	private long boundIndexOffset;
	/** Reusable pass-level mesh batch state. The hot path stores primitive source ranges, not per-region objects. */
	private VkCommandBuffer pendingCommands;
	private VkMeshPipeline pendingPipeline;
	private long pendingGlobalsBuffer, pendingGlobalsOffset, pendingGlobalsRange;
	private long pendingTimesBuffer, pendingTimesOffset, pendingTimesRange;
	private VkRenderPassImpl.Texture pendingBlocks, pendingLight;
	private VkGpuTextureView pendingColor, pendingDepth;
	private long pendingRegionStagingAddress;
	private long pendingRegionStagingCapacity;
	private long pendingRegionBytes;
	private VkCore.Buffer regionTable;
	private int regionTableCapacity;
	private long regionTableBytes;
	private VkCore.Buffer drawTable;
	private int drawTableCapacity;
	private long drawTableBytes;
	private int nextDrawSlot;
	private final ArrayDeque<Integer> freeDrawSlots = new ArrayDeque<>();
	private int pendingEntries;
	private int pendingDrawRecords;
	private int pendingTaskGroupCount;
	private final long descriptors = MemoryUtil.nmemCalloc(16, VkPipelines.DESCRIPTOR_STRIDE);

	SodiumTerrain(VkGpuDevice device) {
		this.device = device;
	}

	/** Flushes compatible region tables as one GPU task/mesh dispatch. Render-thread only. */
	public void flushMeshBatch() {
		if (pendingEntries == 0) return;
		long profileStart = VkStream.STATS ? System.nanoTime() : 0;
		VkStream.Slice regionAggregate = device.stream.allocateForGpu(pendingRegionBytes);
		MemoryUtil.memCopy(pendingRegionStagingAddress, regionAggregate.address, pendingRegionBytes);
		pendingPipeline.draw(pendingCommands,
				pendingGlobalsBuffer, pendingGlobalsOffset, pendingGlobalsRange,
				pendingBlocks, pendingLight,
				pendingTimesBuffer, pendingTimesOffset, pendingTimesRange,
				drawTable.handle(), 0, drawTableBytes,
				regionTable.handle(), 0, regionTableBytes,
				regionAggregate.buffer, regionAggregate.offset, pendingRegionBytes,
				pendingTaskGroupCount);
		device.stream.statDraws -= pendingEntries - 1;
		device.stream.recordMeshBatch(pendingEntries, pendingDrawRecords, pendingTaskGroupCount);
		pendingEntries = 0;
		pendingDrawRecords = 0;
		pendingRegionBytes = 0;
		pendingTaskGroupCount = 0;
		pendingCommands = null;
		pendingPipeline = null;
		pendingBlocks = pendingLight = null;
		pendingColor = pendingDepth = null;
		boundPipeline = 0;
		if (profileStart != 0) device.stream.recordMeshFlush(System.nanoTime() - profileStart);
	}

	private boolean ensureRegionTable(TerrainRegionRegistry.Entry entry) {
		long maxStorage = device.core.limits.maxStorageBufferRange() & 0xFFFFFFFFL;
		long maxEntries = maxStorage / VkMeshPipeline.REGION_RECORD_BYTES;
		long required = (long) entry.id + 1;
		if (required > maxEntries) return false;

		if (required > regionTableCapacity) {
			int capacity = Math.max(64, regionTableCapacity);
			while (capacity < required && (long) capacity * 2 <= maxEntries) capacity <<= 1;
			if (capacity < required) capacity = (int) required;
			long bytes = (long) capacity * VkMeshPipeline.REGION_RECORD_BYTES;
			VkCore.Buffer replacement = device.core.createBuffer(bytes,
					VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_TRANSFER_SRC_BIT | VK_BUFFER_USAGE_TRANSFER_DST_BIT, false);
			VkCore.Buffer previous = regionTable;
			if (previous != null) {
				device.stream.copyBuffer(previous.handle(), 0, replacement.handle(), 0, regionTableBytes, true);
			}
			regionTable = replacement;
			regionTableCapacity = capacity;
			regionTableBytes = bytes;
			if (previous != null) {
				device.stream.defer(() -> device.core.destroy(previous));
			}
		}

		if (!entry.uploaded) {
			VkStream.Slice upload = device.stream.allocate(VkMeshPipeline.REGION_RECORD_BYTES);
			long at = upload.address;
			MemoryUtil.memPutLong(at, entry.vertexAddress);
			MemoryUtil.memPutLong(at + 8, entry.indexAddress);
			MemoryUtil.memPutLong(at + 16, 0);
			MemoryUtil.memPutFloat(at + 24, entry.x);
			MemoryUtil.memPutFloat(at + 28, entry.y);
			MemoryUtil.memPutFloat(at + 32, entry.z);
			MemoryUtil.memPutInt(at + 36, entry.regionId);
			MemoryUtil.memPutLong(at + 40, entry.vertexSize);
			MemoryUtil.memPutLong(at + 48, entry.indexSize);
			MemoryUtil.memPutLong(at + 56, 0);
			device.stream.copyBuffer(upload.buffer, upload.offset, regionTable.handle(),
					(long) entry.id * VkMeshPipeline.REGION_RECORD_BYTES, VkMeshPipeline.REGION_RECORD_BYTES);
			entry.uploaded = true;
		}
		return true;
	}

	private boolean ensureDrawTableCapacity(int slotsRequired) {
		long maxStorage = device.core.limits.maxStorageBufferRange() & 0xFFFFFFFFL;
		long slotBytes = (long) VkMeshPipeline.MAX_DRAWS_PER_REGION * VkMeshPipeline.DRAW_RECORD_BYTES;
		long maxSlots = maxStorage / slotBytes;
		if (slotsRequired > maxSlots) return false;
		if (slotsRequired <= drawTableCapacity) return true;
		int capacity = drawTableCapacity == 0 ? (int) Math.min(64L, maxSlots) : drawTableCapacity;
		while (capacity < slotsRequired && (long) capacity * 2 <= maxSlots) capacity <<= 1;
		if (capacity < slotsRequired) capacity = slotsRequired;
		long bytes = (long) capacity * slotBytes;
		VkCore.Buffer replacement = device.core.createBuffer(bytes,
				VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_TRANSFER_SRC_BIT | VK_BUFFER_USAGE_TRANSFER_DST_BIT, false);
		VkCore.Buffer previous = drawTable;
		if (previous != null) device.stream.copyBuffer(previous.handle(), 0, replacement.handle(), 0, drawTableBytes, true);
		drawTable = replacement;
		drawTableCapacity = capacity;
		drawTableBytes = bytes;
		if (previous != null) device.stream.defer(() -> device.core.destroy(previous));
		return true;
	}

	private int persistentDrawSlot(TerrainRegionRegistry.Entry entry, int count,
			long elementCounts, long elementPointers, long baseVertices, int indexShift) {
		if (count <= 0 || count > VkMeshPipeline.MAX_DRAWS_PER_REGION) return -1;
		int[] cached = entry.drawRecords;
		boolean unchanged = cached != null && entry.drawCount == count;
		if (unchanged) {
			for (int i = 0; i < count; i++) {
				int at = i * 3;
				if (cached[at] != MemoryUtil.memGetInt(elementCounts + (long) i * 4)
						|| cached[at + 1] != (int) (MemoryUtil.memGetAddress(elementPointers + (long) i * 8) >>> indexShift)
						|| cached[at + 2] != MemoryUtil.memGetInt(baseVertices + (long) i * 4)) {
					unchanged = false;
					break;
				}
			}
		}
		if (unchanged) {
			device.stream.recordPersistentDraw(true);
			return entry.drawSlot;
		}

		int slot = freeDrawSlots.isEmpty() ? nextDrawSlot : freeDrawSlots.peekFirst();
		if (!ensureDrawTableCapacity(slot + 1)) return -1;
		if (freeDrawSlots.isEmpty()) nextDrawSlot++;
		else freeDrawSlots.removeFirst();

		int[] records = cached == null || cached.length < count * 3 ? new int[count * 3] : cached;
		VkStream.Slice upload = device.stream.allocate((long) count * VkMeshPipeline.DRAW_RECORD_BYTES);
		long at = upload.address;
		for (int i = 0; i < count; i++) {
			int record = i * 3;
			int indexCount = MemoryUtil.memGetInt(elementCounts + (long) i * 4);
			int firstIndex = (int) (MemoryUtil.memGetAddress(elementPointers + (long) i * 8) >>> indexShift);
			int vertexOffset = MemoryUtil.memGetInt(baseVertices + (long) i * 4);
			records[record] = indexCount;
			records[record + 1] = firstIndex;
			records[record + 2] = vertexOffset;
			MemoryUtil.memPutInt(at, indexCount);
			MemoryUtil.memPutInt(at + 4, firstIndex);
			MemoryUtil.memPutInt(at + 8, vertexOffset);
			at += VkMeshPipeline.DRAW_RECORD_BYTES;
		}
		device.stream.copyBuffer(upload.buffer, upload.offset, drawTable.handle(),
				(long) slot * VkMeshPipeline.MAX_DRAWS_PER_REGION * VkMeshPipeline.DRAW_RECORD_BYTES,
				(long) count * VkMeshPipeline.DRAW_RECORD_BYTES);
		int previousSlot = entry.drawSlot;
		entry.drawRecords = records;
		entry.drawSlot = slot;
		entry.drawCount = count;
		if (previousSlot >= 0) device.stream.defer(() -> freeDrawSlots.addLast(previousSlot));
		device.stream.recordPersistentDraw(false);
		return slot;
	}

	private boolean meshBatchHasQuadAlignedDraws(long elementCounts, long elementPointers, int indexShift, int count) {
		for (int draw = 0; draw < count; draw++) {
			long indexCount = MemoryUtil.memGetInt(elementCounts + (long) draw * Integer.BYTES) & 0xFFFFFFFFL;
			long firstIndex = MemoryUtil.memGetAddress(elementPointers + (long) draw * Long.BYTES) >>> indexShift;
			if (indexCount != 0 && (indexCount % 6L != 0L || firstIndex % 6L != 0L)) return false;
		}
		return true;
	}

	private boolean meshBatchWithinMeshDispatchLimits(Terrain terrain, long elementCounts, int count) {
		int limit = device.core.maxMeshWorkGroupDispatch;
		for (int firstDraw = 0; firstDraw < count; firstDraw += VkMeshPipeline.TASK_GROUP_SIZE) {
			long emittedGroups = 0;
			int endDraw = Math.min(count, firstDraw + VkMeshPipeline.TASK_GROUP_SIZE);
			for (int draw = firstDraw; draw < endDraw; draw++) {
				long indexCount = MemoryUtil.memGetInt(elementCounts + (long) draw * Integer.BYTES) & 0xFFFFFFFFL;
				long meshGroups = VkMeshPipeline.meshWorkGroupCount(indexCount);
				if (meshGroups > limit - emittedGroups) {
					if (!terrain.meshLimitFallbackLogged) {
						org.slf4j.LoggerFactory.getLogger("vantaboost-vulkan").warn(
								"GPU-driven terrain batch needs more than the device's {} mesh workgroups in one task group; using Sodium's indexed path for this pass",
								limit);
						terrain.meshLimitFallbackLogged = true;
					}
					return false;
				}
				emittedGroups += meshGroups;
			}
		}
		return true;
	}

	private void retireRegion(TerrainRegionRegistry.Entry entry) {
		int drawSlot = entry.drawSlot;
		device.stream.defer(() -> {
			regions.release(entry.id);
			if (drawSlot >= 0) freeDrawSlots.addLast(drawSlot);
		});
	}

	private void flushMeshBatchUnlessTarget(VkGpuTextureView color, VkGpuTextureView depth) {
		if (pendingEntries != 0 && (pendingColor != color || pendingDepth != depth)) flushMeshBatch();
	}

	private void queueMeshDraw(VkCommandBuffer commands, VkMeshPipeline pipeline,
			long globalsBuffer, long globalsOffset, long globalsRange,
			VkRenderPassImpl.Texture blocks, VkRenderPassImpl.Texture light,
			VkGpuBuffer times, int drawSlot, int regionId, int currentTime,
			VkGpuTextureView color, VkGpuTextureView depth, int count) {
		long maxStorage = device.core.limits.maxStorageBufferRange() & 0xFFFFFFFFL;
		int taskGroups = VkMeshPipeline.taskGroupCount(count);
		boolean compatible = pendingEntries != 0
				&& pendingCommands == commands && pendingPipeline == pipeline
				&& pendingGlobalsBuffer == globalsBuffer && pendingGlobalsOffset == globalsOffset
				&& pendingGlobalsRange == globalsRange && pendingBlocks == blocks && pendingLight == light
				&& pendingColor == color && pendingDepth == depth
				&& pendingTimesBuffer == times.handle() && pendingTimesOffset == times.offset() && pendingTimesRange == times.size()
				&& pendingRegionBytes + (long) taskGroups * VkMeshPipeline.REGION_GROUP_RECORD_BYTES <= maxStorage;
		if (pendingEntries != 0 && !compatible) flushMeshBatch();
		if (pendingEntries == 0) {
			pendingCommands = commands;
			pendingPipeline = pipeline;
			pendingGlobalsBuffer = globalsBuffer;
			pendingGlobalsOffset = globalsOffset;
			pendingGlobalsRange = globalsRange;
			pendingBlocks = blocks;
			pendingLight = light;
			pendingColor = color;
			pendingDepth = depth;
			pendingTimesBuffer = times.handle();
			pendingTimesOffset = times.offset();
			pendingTimesRange = times.size();
		}
		long requiredRegions = pendingRegionBytes + (long) taskGroups * VkMeshPipeline.REGION_GROUP_RECORD_BYTES;
		if (requiredRegions > pendingRegionStagingCapacity) {
			long capacity = Math.max(requiredRegions, Math.max(4096, pendingRegionStagingCapacity << 1));
			long resized = pendingRegionStagingAddress == 0
					? MemoryUtil.nmemAlloc(capacity)
					: MemoryUtil.nmemRealloc(pendingRegionStagingAddress, capacity);
			if (resized == 0) throw new OutOfMemoryError("VantaBoost region batch staging allocation failed");
			pendingRegionStagingAddress = resized;
			pendingRegionStagingCapacity = capacity;
		}
		for (int i = 0; i < taskGroups; i++) {
			long at = pendingRegionStagingAddress + pendingRegionBytes + (long) i * VkMeshPipeline.REGION_GROUP_RECORD_BYTES;
			int firstDraw = drawSlot * VkMeshPipeline.MAX_DRAWS_PER_REGION + i * VkMeshPipeline.TASK_GROUP_SIZE;
			int groupDrawCount = Math.min(VkMeshPipeline.TASK_GROUP_SIZE, count - i * VkMeshPipeline.TASK_GROUP_SIZE);
			if ((firstDraw & 31) != 0 || groupDrawCount < 1 || groupDrawCount > VkMeshPipeline.TASK_GROUP_SIZE) {
				throw new IllegalStateException("Invalid VantaBoost task-group draw range");
			}
			MemoryUtil.memPutInt(at, regionId);
			MemoryUtil.memPutInt(at + 4, firstDraw | (groupDrawCount - 1));
			MemoryUtil.memPutInt(at + 8, currentTime);
		}
		pendingEntries++;
		pendingDrawRecords += count;
		pendingRegionBytes = requiredRegions;
		pendingTaskGroupCount += taskGroups;
	}

	/** The program for a terrain pass; it becomes the one the next draws use. */
	public GlProgram<ChunkShaderInterface> program(TerrainRenderPass pass, ChunkVertexType vertexType) {
		flushMeshBatch();
		Program program = programs.get(pass);
		if (program == null) {
			program = new Program(compile(pass, vertexType));
			programs.put(pass, program);
		}
		active = program.terrain;
		program.terrain.terrainPass = pass;
		return program;
	}

	private Terrain compile(TerrainRenderPass pass, ChunkVertexType vertexType) {
		// Changing the fog shape in Sodium's options rebuilds its renderer, which drops these programs.
		ShaderConstants constants = chunkOptions(pass, vertexType).constants();
		String vertex = MeshShaderSources.sectionTimesAsStorage(source("blocks/block_layer_opaque.vsh", constants));
		String fragment = source("blocks/block_layer_opaque.fsh", constants);
		Terrain terrain = new Terrain();

		List<VkPipelines.Attribute> attributes = new ArrayList<>();
		GlVertexAttributeBinding[] bindings = vertexType.getVertexFormat().getShaderBindings();
		int stride = vertexType.getVertexFormat().getStride();
		terrain.vertexStride = stride;
		for (GlVertexAttributeBinding binding : bindings) {
			attributes.add(new VkPipelines.Attribute(binding.getIndex(), format(binding), binding.getPointer()));
		}
		terrain.pipeline = device.pipelines.custom(pass.getPipeline(), declare(vertex, PUSH_BLOCK + "\n"),
				declare(fragment, PUSH_BLOCK + "\n"), INPUTS, attributes.toArray(VkPipelines.Attribute[]::new), stride, PUSH_BYTES,
				"sodium terrain");
		terrain.meshVertexLayoutSupported = supportsMeshVertexLayout(vertexType);
		if (terrain.meshVertexLayoutSupported) {
			terrain.meshTaskSource = VkMeshPipeline.taskShaderSource();
			terrain.meshVertexSource = VkMeshPipeline.meshShaderSource(vertex, PUSH_BLOCK);
			terrain.meshFragmentSource = VkMeshPipeline.fragmentShaderSource(vertex, fragment, PUSH_BLOCK);
		}
		VkPipelines.Binding[] declared = terrain.pipeline.bindings;
		terrain.slots = new byte[declared.length];
		for (int i = 0; i < declared.length; i++) {
			terrain.slots[i] = switch (declared[i].name()) {
				case "u_Globals" -> GLOBALS;
				case MeshShaderSources.SECTION_TIMES_BLOCK -> SECTION_TIMES;
				case "u_BlockTex" -> BLOCK_TEXTURE;
				case "u_LightTex" -> LIGHT_TEXTURE;
				default -> throw new IllegalStateException("Unexpected binding in Sodium's terrain shader: " + declared[i].name());
			};
		}
		return terrain;
	}

	private static String source(String name, ShaderConstants constants) {
		return ShaderParser.parseShader(ShaderLoader.getShaderSource(Identifier.fromNamespaceAndPath("sodium", name)), constants).src();
	}

	/** Takes the region uniforms out and puts their block after the #version and #define lines. */
	private static String declare(String source, String block) {
		String body = REGION_UNIFORM.matcher(source).replaceAll("");
		Matcher main = Pattern.compile("(?m)^[ \\t]*(?:precision|in|out|uniform|layout|const|struct|vec\\d|uvec\\d|uint|float|void|bool)\\b").matcher(body);
		int at = main.find() ? main.start() : body.length();
		return body.substring(0, at) + block + body.substring(at);
	}

	/** GL's attribute description to a Vulkan format. */
	private static boolean supportsMeshVertexLayout(ChunkVertexType vertexType) {
		if (vertexType.getVertexFormat().getStride() != 20) return false;
		GlVertexAttributeBinding[] bindings = vertexType.getVertexFormat().getShaderBindings();
		if (bindings.length != 4) return false;
		int[] formats = {0x1405, 0x1401, 0x1403, 0x1401}; // UINT, UBYTE, USHORT, UBYTE
		int[] counts = {2, 4, 2, 4};
		int[] offsets = {0, 8, 12, 16};
		boolean[] integer = {true, false, true, true};
		boolean[] normalized = {false, true, false, false};
		boolean[] found = new boolean[4];
		for (GlVertexAttributeBinding binding : bindings) {
			int index = binding.getIndex();
			if (index < 0 || index >= 4 || found[index]) return false;
			found[index] = true;
			if (binding.getFormat() != formats[index] || binding.getCount() != counts[index]
					|| binding.getPointer() != offsets[index] || binding.isIntType() != integer[index]
					|| binding.isNormalized() != normalized[index]) return false;
		}
		for (boolean present : found) if (!present) return false;
		return true;
	}

	private static int format(GlVertexAttributeBinding binding) {
		int count = binding.getCount();
		int[] formats = switch (binding.getFormat()) {
			case 0x1405 -> binding.isIntType()
					? new int[] {VK_FORMAT_R32_UINT, VK_FORMAT_R32G32_UINT, VK_FORMAT_R32G32B32_UINT, VK_FORMAT_R32G32B32A32_UINT}
					: null;
			case 0x1403 -> binding.isIntType()
					? new int[] {VK_FORMAT_R16_UINT, VK_FORMAT_R16G16_UINT, VK_FORMAT_R16G16B16_UINT, VK_FORMAT_R16G16B16A16_UINT}
					: binding.isNormalized()
							? new int[] {VK_FORMAT_R16_UNORM, VK_FORMAT_R16G16_UNORM, VK_FORMAT_R16G16B16_UNORM, VK_FORMAT_R16G16B16A16_UNORM}
							: new int[] {VK_FORMAT_R16_USCALED, VK_FORMAT_R16G16_USCALED, VK_FORMAT_R16G16B16_USCALED,
									VK_FORMAT_R16G16B16A16_USCALED};
			case 0x1401 -> binding.isIntType()
					? new int[] {VK_FORMAT_R8_UINT, VK_FORMAT_R8G8_UINT, VK_FORMAT_R8G8B8_UINT, VK_FORMAT_R8G8B8A8_UINT}
					: binding.isNormalized()
							? new int[] {VK_FORMAT_R8_UNORM, VK_FORMAT_R8G8_UNORM, VK_FORMAT_R8G8B8_UNORM, VK_FORMAT_R8G8B8A8_UNORM}
							: new int[] {VK_FORMAT_R8_USCALED, VK_FORMAT_R8G8_USCALED, VK_FORMAT_R8G8B8_USCALED, VK_FORMAT_R8G8B8A8_USCALED};
			case 0x1406 -> new int[] {VK_FORMAT_R32_SFLOAT, VK_FORMAT_R32G32_SFLOAT, VK_FORMAT_R32G32B32_SFLOAT,
					VK_FORMAT_R32G32B32A32_SFLOAT};
			default -> null;
		};
		if (formats == null) {
			throw new IllegalStateException("Unknown Sodium vertex attribute type " + binding.getFormat());
		}
		return formats[count - 1];
	}

	void draw(SodiumCommands commandList, SodiumTessellation tessellation, MultiDrawBatch batch, GlIndexType indexType) {
		long profileStart = VkStream.STATS ? System.nanoTime() : 0;
		try {
			drawInternal(commandList, tessellation, batch, indexType);
		} catch (RuntimeException | Error failure) {
			TerrainDiagnostics.failure(failure);
			throw failure;
		} finally {
			if (profileStart != 0) {
				device.stream.recordTerrainDraw(System.nanoTime() - profileStart);
			}
		}
	}

	private String meshPathFallbackReason(Terrain terrain, SodiumTessellation tessellation,
			long vertexAddress, long indexAddress,
			long elementCounts, long elementPointers, int indexShift, GlIndexType indexType,
			int count) {
		if (!VantaBoostSettings.gpuMeshPath()) return "gpu_mesh_path_disabled";
		if (!device.core.meshShader) return "mesh_shader_feature_unavailable";
		if (!device.core.taskShader) return "task_shader_feature_unavailable";
		if (!device.core.meshShaderLimitsSupported) return "mesh_shader_device_limits_unsupported";
		if (!device.core.bufferDeviceAddress) return "buffer_device_address_unavailable";
		if (vertexAddress == 0 || indexAddress == 0) return "zero_device_address";
		if (terrain.vertexStride != 20) return "unsupported_vertex_stride_" + terrain.vertexStride;
		if (!terrain.meshVertexLayoutSupported) return "unsupported_compact_vertex_layout";
		// The mesh fetch reads uint32 indices and expands complete Sodium quads.
		if (indexType.getStride() != Integer.BYTES) return "mesh_index_type_unsupported";
		if (!meshBatchHasQuadAlignedDraws(elementCounts, elementPointers, indexShift, count)) {
			return "mesh_index_data_not_quad_aligned";
		}
		if (terrain.meshTaskSource == null || terrain.meshVertexSource == null) return "mesh_shader_source_missing";
		if (!meshBatchWithinMeshDispatchLimits(terrain, elementCounts, count)) return "mesh_dispatch_limit_exceeded";
		return null;
	}

	private VkCommandBuffer beginTerrainRendering(VkStream stream, VkGpuTextureView color,
			VkGpuTextureView depth) {
		VkCommandBuffer commands = stream.beginRendering(color, null, depth, false, 0, false, 1f);
		if (epoch != stream.epoch || stream.boundBy != this) {
			epoch = stream.epoch;
			stream.boundBy = this;
			boundPipeline = 0;
			boundVertex = 0;
			boundIndex = 0;
			try (MemoryStack stack = stackPush()) {
				VkViewport.Buffer viewport = VkViewport.calloc(1, stack);
				viewport.get(0).width(color.getWidth(0)).height(color.getHeight(0)).maxDepth(1f);
				vkCmdSetViewport(commands, 0, viewport);
				VkRect2D.Buffer scissor = VkRect2D.calloc(1, stack);
				scissor.get(0).extent().set(color.getWidth(0), color.getHeight(0));
				vkCmdSetScissor(commands, 0, scissor);
			}
		}
		return commands;
	}

	private void drawInternal(SodiumCommands commandList, SodiumTessellation tessellation, MultiDrawBatch batch,
			GlIndexType indexType) {
		Terrain terrain = active;
		int count = batch.size;
		if (terrain == null || tessellation == null || count <= 0 || !terrain.pipeline.valid) {
			return;
		}
		VkStream stream = device.stream;
		VkGpuTextureView color = terrain.color;
		VkGpuTextureView depth = terrain.depth;
		flushMeshBatchUnlessTarget(color, depth);
		VkCommandBuffer commands = beginTerrainRendering(stream, color, depth);
		stream.statDraws++;
		long pipeline = terrain.pipeline.variant(color.texture().image.format(), null,
				depth == null ? 0 : depth.texture().image.format());
		VkGpuBuffer globals = (VkGpuBuffer) terrain.globals.buffer();
		long globalsBuffer = globals.handle();
		long globalsOffset = globals.offset() + terrain.globals.offset();
		long globalsRange = terrain.globals.length();
		VkGpuBuffer times = terrain.sectionTimes;

		// Resolve stable geometry residency for the GPU mesh path, but do not bind conventional graphics state yet.
		SodiumCommands.Storage vertexStorage = tessellation.vertexStorage;
		if (vertexStorage == null) {
			tessellation.vertexStorage = vertexStorage = commandList.storage(tessellation.vertices);
		}
		SodiumCommands.Storage indexStorage = tessellation.indexStorage;
		if (indexStorage == null) {
			tessellation.indexStorage = indexStorage = commandList.storage(tessellation.indices);
		}
		long vertices = commandList.handle(vertexStorage);
		long vertexOffset = SodiumCommands.offset(vertexStorage);
		long indices = commandList.handle(indexStorage);
		long indexOffset = SodiumCommands.offset(indexStorage);

		long vertexAddress = commandList.deviceAddress(vertexStorage);
		long indexAddress = commandList.deviceAddress(indexStorage);

		// The fallback uses Sodium's indexed indirect format; the mesh path needs only its compact draw table.
		int shift = Integer.numberOfTrailingZeros(indexType.getStride());
		long elementCounts = batch.pElementCount;
		long elementPointers = batch.pElementPointer;
		long baseVertices = batch.pBaseVertex;
		String meshFallbackReason = meshPathFallbackReason(terrain, tessellation,
				vertexAddress, indexAddress, elementCounts, elementPointers, shift, indexType, count);
		if (meshFallbackReason == null) {
			TerrainRegionRegistry.Entry region = regions.upsert(tessellation,
					MemoryUtil.memGetFloat(terrain.push), MemoryUtil.memGetFloat(terrain.push + 4),
					MemoryUtil.memGetFloat(terrain.push + 8),
					vertices, vertexOffset, vertexStorage.size, vertexAddress,
					indices, indexOffset, indexStorage.size, indexAddress,
					MemoryUtil.memGetInt(terrain.push + 16),
					this::retireRegion);
			if (!ensureRegionTable(region)) {
				meshFallbackReason = "region_table_capacity_exceeded";
			} else if (count > VkMeshPipeline.MAX_DRAWS_PER_REGION) {
				meshFallbackReason = "draws_per_region_limit_exceeded";
			} else {
				int drawSlot = persistentDrawSlot(region, count, elementCounts, elementPointers, baseVertices, shift);
				int currentTime = MemoryUtil.memGetInt(terrain.push + 12);
				int colorFormat = color.texture().image.format();
				int depthFormat = depth == null ? 0 : depth.texture().image.format();
				if (terrain.meshPipeline == null && !terrain.meshFailed) {
					try {
						terrain.meshPipeline = new VkMeshPipeline(device.core, terrain.terrainPass.getPipeline(),
								terrain.meshTaskSource, terrain.meshVertexSource, terrain.meshFragmentSource,
								colorFormat, depthFormat, "Sodium " + terrain.terrainPass);
						terrain.meshColorFormat = colorFormat;
						terrain.meshDepthFormat = depthFormat;
					} catch (RuntimeException e) {
						terrain.meshFailed = true;
						meshFallbackReason = "mesh_pipeline_creation_failed";
						org.slf4j.LoggerFactory.getLogger("vantaboost-vulkan")
								.warn("GPU-driven terrain pipeline creation failed; using indexed fallback", e);
					}
				}
				if (terrain.meshPipeline != null && (terrain.meshColorFormat != colorFormat || terrain.meshDepthFormat != depthFormat)) {
					terrain.meshPipeline.close();
					terrain.meshPipeline = null;
					terrain.meshFailed = false;
				}
				if (terrain.meshPipeline != null) {
					if (drawSlot >= 0) {
						if (!stream.isRendering()) commands = beginTerrainRendering(stream, color, depth);
						queueMeshDraw(commands, terrain.meshPipeline,
								globalsBuffer, globalsOffset, globalsRange,
								terrain.blocks, terrain.light, times, drawSlot, region.id, currentTime,
								color, depth, count);
						TerrainDiagnostics.record("gpu_mesh", "mesh_path_active", count);
						return;
					}
					meshFallbackReason = "persistent_draw_slot_unavailable";
				} else if (meshFallbackReason == null) {
					meshFallbackReason = terrain.meshFailed ? "mesh_pipeline_failed_cached" : "mesh_pipeline_unavailable";
				}
			}
		}
		// Table growth and uploads use transfer commands; resume dynamic rendering before graphics work.
		if (!stream.isRendering()) commands = beginTerrainRendering(stream, color, depth);
		TerrainDiagnostics.record("indexed", meshFallbackReason == null ? "indexed_path_selected" : meshFallbackReason, count);
		// A pending mesh batch must be recorded first: its pipeline layout would disturb the descriptors
		// and push constants bound below.
		flushMeshBatch();
		if (pipeline != boundPipeline) {
			vkCmdBindPipeline(commands, VK_PIPELINE_BIND_POINT_GRAPHICS, pipeline);
			boundPipeline = pipeline;
		}
		VkPipelines.Binding[] bindings = terrain.pipeline.bindings;
		for (int i = 0; i < bindings.length; i++) {
			long at = descriptors + (long) i * VkPipelines.DESCRIPTOR_STRIDE;
			switch (terrain.slots[i]) {
				case GLOBALS -> buffer(at, globalsBuffer, globalsOffset, globalsRange);
				case SECTION_TIMES -> buffer(at, times.handle(), times.offset(), times.size());
				case BLOCK_TEXTURE -> texture(at, terrain.blocks);
				default -> texture(at, terrain.light);
			}
		}
		vkCmdPushDescriptorSetWithTemplateKHR(commands, terrain.pipeline.template, terrain.pipeline.layout, 0, descriptors);
		nvkCmdPushConstants(commands, terrain.pipeline.layout, VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT, 0,
				PUSH_BYTES, terrain.push);

		if (vertices != boundVertex || vertexOffset != boundVertexOffset) {
			try (MemoryStack stack = stackPush()) {
				vkCmdBindVertexBuffers(commands, 0, stack.longs(vertices), stack.longs(vertexOffset));
			}
			boundVertex = vertices;
			boundVertexOffset = vertexOffset;
		}
		if (indices != boundIndex || indexOffset != boundIndexOffset) {
			vkCmdBindIndexBuffer(commands, indices, indexOffset, VK_INDEX_TYPE_UINT32);
			boundIndex = indices;
			boundIndexOffset = indexOffset;
		}
		// Build the indexed command list lazily: a successful GPU-driven draw must not pay for fallback work.
		VkStream.Slice indirect = stream.allocateForGpu((long) count * 20);
		long out = indirect.address;
		for (int i = 0; i < count; i++) {
			MemoryUtil.memPutLong(out, MemoryUtil.memGetInt(elementCounts + (long) i * 4) & 0xFFFFFFFFL | 1L << 32);
			MemoryUtil.memPutLong(out + 8, MemoryUtil.memGetAddress(elementPointers + (long) i * 8) >>> shift & 0xFFFFFFFFL
					| (long) MemoryUtil.memGetInt(baseVertices + (long) i * 4) << 32);
			MemoryUtil.memPutInt(out + 16, 0);
			out += 20;
		}
		if (device.core.multiDrawIndirect) {
			vkCmdDrawIndexedIndirect(commands, indirect.buffer, indirect.offset, count, 20);
		} else {
			for (int i = 0; i < count; i++) {
				vkCmdDrawIndexedIndirect(commands, indirect.buffer, indirect.offset + i * 20L, 1, 20);
			}
		}
	}


	private static void buffer(long at, long buffer, long offset, long range) {
		MemoryUtil.memPutLong(at, buffer);
		MemoryUtil.memPutLong(at + 8, offset);
		MemoryUtil.memPutLong(at + 16, range);
	}

	private static void texture(long at, VkRenderPassImpl.Texture texture) {
		MemoryUtil.memPutLong(at, texture.sampler().handle);
		MemoryUtil.memPutLong(at + 8, texture.view().sampled);
		MemoryUtil.memPutLong(at + 16, VK_IMAGE_LAYOUT_GENERAL);
	}

	/** Forgets compiled programs (shader reload). The GPU must be idle. */
	void clear() {
		flushMeshBatch();
		programs.values().forEach(program -> program.terrain.destroy());
		programs.clear();
		active = null;
	}

	void removeRegion(SodiumTessellation tessellation) {
		TerrainRegionRegistry.Entry removed = regions.remove(tessellation);
		if (removed != null) retireRegion(removed);
	}

	int residentRegionCount() {
		return regions.size();
	}

	long regionGeneration() {
		return regions.generation();
	}

	void close() {
		clear();
		regions.clear();
		if (regionTable != null) {
			device.core.destroy(regionTable);
			regionTable = null;
		}
		if (drawTable != null) {
			device.core.destroy(drawTable);
			drawTable = null;
		}
		regionTableCapacity = drawTableCapacity = 0;
		regionTableBytes = drawTableBytes = 0;
		if (pendingRegionStagingAddress != 0) MemoryUtil.nmemFree(pendingRegionStagingAddress);
		pendingRegionStagingAddress = 0;
		pendingRegionStagingCapacity = 0;
		nextDrawSlot = 0;
		freeDrawSlots.clear();
		MemoryUtil.nmemFree(descriptors);
	}

	/** Sodium 0.9.4 added the spherical fog choice to these options; 0.9.2 has no such argument or setting. */
	private static ChunkShaderOptions chunkOptions(TerrainRenderPass pass, ChunkVertexType vertexType) {
		try {
			for (var constructor : ChunkShaderOptions.class.getConstructors()) {
				if (constructor.getParameterCount() == 3) {
					return (ChunkShaderOptions) constructor.newInstance(ChunkFogMode.SMOOTH, pass, vertexType);
				}
				if (constructor.getParameterCount() == 4) {
					Object performance = SodiumClientMod.options().performance;
					boolean spherical = performance.getClass().getField("useSphericalRenderFog").getBoolean(performance);
					return (ChunkShaderOptions) constructor.newInstance(ChunkFogMode.SMOOTH, pass, vertexType, spherical);
				}
			}
			throw new IllegalStateException("Unknown Sodium chunk shader options");
		} catch (ReflectiveOperationException error) {
			throw new IllegalStateException("Sodium's chunk shader options could not be built", error);
		}
	}
}
