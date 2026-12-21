package dev.itsdropper.vantaboost.vulkan.mc;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.FilterMode;
import com.mojang.blaze3d.textures.GpuTextureView;
import net.caffeinemc.mods.sodium.client.gl.attribute.GlVertexAttributeBinding;
import net.caffeinemc.mods.sodium.client.gl.buffer.GlBuffer;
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
import net.minecraft.client.TextureFilteringMethod;
import net.minecraft.resources.Identifier;
import dev.itsdropper.vantaboost.vulkan.core.VkCore;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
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

	/**
	 * A shader pack's terrain programs in place of Sodium's (the pack runtime on 26.1 sets it). Sources are Sodium-style
	 * GLSL (Sodium's includes inlined, loose uniforms for its matrices) plus the pack's own blocks and samplers.
	 */
	public interface PackPrograms {
		/**
		 * {vertex, fragment} or {vertex, fragment, geometry} for this pass (the shadow pass's program when {@code shadow}), or null to keep Sodium's (in the
		 * shadow pass: draw nothing). Asked again after {@link #overrideGeneration} changes.
		 */
		String[] sources(TerrainRenderPass pass, boolean shadow);

		/**
		 * Before a pass's draws: the colour targets to draw into ({@code color}/{@code depth} are Sodium's), or null to draw
		 * Sodium's own way this time. In the shadow pass the depth target follows the colour targets (last element), and
		 * null draws nothing. Called outside any render pass.
		 */
		GpuTextureView[] begin(TerrainRenderPass pass, GpuTextureView color, GpuTextureView depth, boolean shadow);

		/** What the pack's program binds as {@code name}: {GpuTextureView, GpuSampler}, a GpuBuffer (uniform block), or null. */
		Object binding(String name);

		/** The pack's program for a pass couldn't be built: Sodium's is used from now on. */
		void failed(TerrainRenderPass pass, Throwable t);
	}

	public static volatile PackPrograms override;
	/**
	 * Inside a shadow pass (render thread): Sodium's draws go to the targets {@link PackPrograms#begin} gives for the
	 * shadow, with the shadow program - or nowhere.
	 */
	public static boolean shadowPass;
	/** Bumped when {@link #override} or its sources change. */
	public static volatile int overrideGeneration;

	private static final String BLOCK = "VeloTerrain";
	private static final int PUSH_BYTES = 16;
	/** What a pipeline binding is fed with; anything else comes from the shader pack. */
	private static final byte GLOBALS = 0, CHUNK_DATA = 1, BLOCK_TEXTURE = 2, LIGHT_TEXTURE = 3, OTHER = 4;
	private static final Pattern LOOSE = Pattern.compile(
			"(?m)^[ \\t]*uniform[ \\t]+(float|int|uint|bool|vec2|vec3|vec4|ivec2|ivec3|ivec4|mat3|mat4)[ \\t]+(\\w+)[ \\t]*;[^\\n]*$");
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
		final Map<String, Integer> offsets = new HashMap<>();
		ByteBuffer data;
		final long push = MemoryUtil.nmemCalloc(1, PUSH_BYTES);
		final Matrix4f projectionMatrix = new Matrix4f();
		final Matrix4f modelViewMatrix = new Matrix4f();
		boolean projectionSet;
		boolean modelViewSet;
		boolean dirty = true;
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
		GlBuffer chunkData;
		/** The pack's programs for this pass ([0] camera, [1] shadow; null: none) and the sources' generations. */
		final Terrain[] packs = new Terrain[2];
		final int[] packGenerations = {-1, -1};
		/** What this pass draws with now (set up by setupState; null: Sodium's way), its targets and (shadow) depth. */
		Terrain drawPack;
		VkGpuTextureView packDepth;
		VkGpuTextureView[] packTargets;
		VkGpuTextureView[] packExtra;
		int packKey;
		int[] packFormats;
		TerrainRenderPass terrainPass;

		@Override
		public void setupState(TerrainRenderPass pass, FogParameters fog, GpuSampler blockSampler) {
			RenderTarget target = pass.getTarget();
			color = (VkGpuTextureView) target.getColorTextureView();
			depth = (VkGpuTextureView) target.getDepthTextureView();
			Minecraft client = Minecraft.getInstance();
			GpuTextureView atlas = pass.getAtlas();
			blocks = new VkRenderPassImpl.Texture((VkGpuTextureView) atlas, (VkGpuSampler) blockSampler);
			light = new VkRenderPassImpl.Texture((VkGpuTextureView) client.gameRenderer.levelLightmap(),
					(VkGpuSampler) RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR));

			double width = atlas.getWidth(0);
			double height = atlas.getHeight(0);
			double subTexels = 1 << device.core.limits.subTexelPrecisionBits();
			put2("u_TexCoordShrink", (float) (1.0 / 32768 - 1.0 / width / subTexels), (float) (1.0 / 32768 - 1.0 / height / subTexels));
			put2("u_TexelSize", (float) (1.0 / width), (float) (1.0 / height));
			put1("u_FadePeriodInv", (float) (1.0 / (client.options.chunkSectionFadeInTime().get() * 1000.0)));
			putInt("u_UseRGSS", client.options.textureFiltering().get() == TextureFilteringMethod.RGSS ? 1 : 0);
			put4("u_FogColor", fog.red(), fog.green(), fog.blue(), fog.alpha());
			put2("u_EnvironmentFog", fog.environmentalStart(), fog.environmentalEnd());
			put2("u_RenderFog", fog.renderStart(), fog.renderEnd());
			packTargets = null;
			packDepth = null;
			drawPack = null;
			PackPrograms o = override;
			int slot = shadowPass ? 1 : 0;
			Terrain pack = packs[slot];
			if (pack != null && o != null) {
				pack.setupState(pass, fog, blockSampler);
				try {
					GpuTextureView[] targets = o.begin(pass, color, depth, shadowPass);
					int colors = targets == null ? 0 : shadowPass ? targets.length - 1 : targets.length;
					if (colors > 0) {
						packTargets = new VkGpuTextureView[colors];
						packFormats = new int[colors];
						for (int i = 0; i < colors; i++) {
							packTargets[i] = (VkGpuTextureView) targets[i];
							packFormats[i] = packTargets[i].texture().image.format();
						}
						packKey = colors > 1 ? VkPipelines.targetKey(packFormats) : packFormats[0];
						packDepth = shadowPass ? (VkGpuTextureView) targets[colors] : null;
						drawPack = pack;
					}
				} catch (RuntimeException e) {
					packs[slot] = null;
					device.stream.defer(pack::destroy);
					o.failed(pass, e);
				}
			}
		}

		@Override
		public void resetState() {
		}

		@Override
		public void setProjectionMatrix(Matrix4fc matrix) {
			matrix("u_ProjectionMatrix", matrix);
			projectionMatrix.set(matrix);
			projectionSet = true;
			if (drawPack != null) {
				drawPack.setProjectionMatrix(matrix);
			}
		}

		@Override
		public void setModelViewMatrix(Matrix4fc matrix) {
			matrix("u_ModelViewMatrix", matrix);
			modelViewMatrix.set(matrix);
			modelViewSet = true;
			if (drawPack != null) {
				drawPack.setModelViewMatrix(matrix);
			}
		}

		@Override
		public void setRegionOffset(float x, float y, float z) {
			MemoryUtil.memPutFloat(push, x);
			MemoryUtil.memPutFloat(push + 4, y);
			MemoryUtil.memPutFloat(push + 8, z);
			if (drawPack != null) {
				drawPack.setRegionOffset(x, y, z);
			}
		}

		@Override
		public void setChunkData(GlBuffer buffer, int time) {
			chunkData = buffer;
			MemoryUtil.memPutInt(push + 12, time);
			if (drawPack != null) {
				drawPack.setChunkData(buffer, time);
			}
		}

		private void matrix(String name, Matrix4fc matrix) {
			Integer at = offsets.get(name);
			if (at != null) {
				matrix.get(at, data);
				dirty = true;
			}
		}

		private void put1(String name, float a) {
			Integer at = offsets.get(name);
			if (at != null) {
				data.putFloat(at, a);
				dirty = true;
			}
		}

		private void putInt(String name, int a) {
			Integer at = offsets.get(name);
			if (at != null) {
				data.putInt(at, a);
				dirty = true;
			}
		}

		private void put2(String name, float a, float b) {
			Integer at = offsets.get(name);
			if (at != null) {
				data.putFloat(at, a).putFloat(at + 4, b);
				dirty = true;
			}
		}

		private void put4(String name, float a, float b, float c, float d) {
			Integer at = offsets.get(name);
			if (at != null) {
				data.putFloat(at, a).putFloat(at + 4, b).putFloat(at + 8, c).putFloat(at + 12, d);
				dirty = true;
			}
		}

		void destroy() {
			if (meshPipeline != null) {
				meshPipeline.close();
				meshPipeline = null;
			}
			for (int i = 0; i < packs.length; i++) {
				if (packs[i] != null) {
					packs[i].destroy();
					packs[i] = null;
				}
			}
			pipeline.destroy();
			MemoryUtil.memFree(data);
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
	private long globalsBuffer;
	private long globalsOffset;
	private long globalsSubmission;
	private Terrain globalsOwner;

	/** Reusable pass-level mesh batch state. The hot path stores primitive source ranges, not per-region objects. */
	private VkCommandBuffer pendingCommands;
	private VkMeshPipeline pendingPipeline;
	private long pendingGlobalsBuffer, pendingGlobalsOffset, pendingGlobalsRange;
	private VkRenderPassImpl.Texture pendingBlocks, pendingLight;
	private final Matrix4f pendingProjection = new Matrix4f();
	private final Matrix4f pendingModelView = new Matrix4f();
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
	private boolean pendingHizEnabled;
	private boolean hizCapturePending;
	private boolean frameStartPending = true;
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
		VkHiZ hiz = pendingHizEnabled ? device.hiz() : null;
		VkStream.Slice hizParams = device.stream.allocateForGpu(80);
		try (MemoryStack stack = stackPush()) {
			ByteBuffer params = stack.calloc(80).order(ByteOrder.nativeOrder());
			new Matrix4f(pendingProjection).mul(pendingModelView).get(0, params);
			params.putFloat(64, pendingColor.getWidth(0));
			params.putFloat(68, pendingColor.getHeight(0));
			params.putInt(72, hiz == null ? 0 : hiz.mipCount());
			params.putInt(76, hiz == null ? 0 : 1);
			MemoryUtil.memCopy(MemoryUtil.memAddress(params), hizParams.address, 80);
		}
		pendingPipeline.draw(pendingCommands,
				pendingGlobalsBuffer, pendingGlobalsOffset, pendingGlobalsRange,
				pendingBlocks, pendingLight,
				drawTable.handle(), 0, drawTableBytes,
				regionTable.handle(), 0, regionTableBytes,
				regionAggregate.buffer, regionAggregate.offset, pendingRegionBytes,
				hizParams.buffer, hizParams.offset, 80,
				hiz == null ? pendingLight.view().sampled : hiz.view(),
				hiz == null ? pendingLight.sampler().handle : hiz.sampler(),
				pendingProjection, pendingModelView, pendingTaskGroupCount);
		device.stream.statDraws -= pendingEntries - 1;
		device.stream.recordMeshBatch(pendingEntries, pendingDrawRecords, pendingTaskGroupCount);
		pendingEntries = 0;
		pendingDrawRecords = 0;
		pendingRegionBytes = 0;
		pendingTaskGroupCount = 0;
		pendingHizEnabled = false;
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
			MemoryUtil.memPutLong(at + 16, entry.chunkAddress);
			MemoryUtil.memPutFloat(at + 24, entry.x);
			MemoryUtil.memPutFloat(at + 28, entry.y);
			MemoryUtil.memPutFloat(at + 32, entry.z);
			MemoryUtil.memPutInt(at + 36, 0);
			MemoryUtil.memPutLong(at + 40, entry.vertexSize);
			MemoryUtil.memPutLong(at + 48, entry.indexSize);
			MemoryUtil.memPutLong(at + 56, entry.chunkSize);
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
			int drawSlot, int regionId, int currentTime, Matrix4fc projection, Matrix4fc modelView,
			VkGpuTextureView color, VkGpuTextureView depth, int count) {
		long maxStorage = device.core.limits.maxStorageBufferRange() & 0xFFFFFFFFL;
		int taskGroups = VkMeshPipeline.taskGroupCount(count);
		long currentRegionGeneration = regions.generation();
		boolean useHiz = device.isHiZValid(depth, projection, modelView, currentRegionGeneration);
		if (pendingEntries != 0 && pendingHizEnabled && !useHiz) {
			flushMeshBatch();
		}
		if (!useHiz) device.invalidateHiZ();
		boolean compatible = pendingEntries != 0
				&& pendingHizEnabled == useHiz
				&& pendingCommands == commands && pendingPipeline == pipeline
				&& pendingGlobalsBuffer == globalsBuffer && pendingGlobalsOffset == globalsOffset
				&& pendingGlobalsRange == globalsRange && pendingBlocks == blocks && pendingLight == light
				&& pendingColor == color && pendingDepth == depth
				&& pendingProjection.equals(projection) && pendingModelView.equals(modelView)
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
			pendingProjection.set(projection);
			pendingModelView.set(modelView);
			pendingHizEnabled = useHiz;
			pendingColor = color;
			pendingDepth = depth;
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
		if (frameStartPending) {
			frameStartPending = false;
			hizCapturePending = !pass.isTranslucent() && !shadowPass && override == null;
			device.invalidateHiZ();
		}
		if (shadowPass || override != null) {
			hizCapturePending = false;
			device.invalidateHiZ();
		} else {
			if (!pass.isTranslucent() && hizCapturePending
					&& active != null && active.terrainPass != null && !active.terrainPass.isTranslucent()) {
				var state = active.terrainPass.getPipeline().getDepthStencilState();
				int compare = state == null ? -1 : VkFormats.compare(state.depthTest());
				if (active.drawPack == null && active.depth != null && active.projectionSet && active.modelViewSet
						&& VkHiZ.shouldCapture(regions.size())
						&& state != null && state.writeDepth()
						&& (compare == VK_COMPARE_OP_LESS || compare == VK_COMPARE_OP_LESS_OR_EQUAL)) {
					device.captureHiZ(active.depth, active.projectionMatrix, active.modelViewMatrix, regions.generation());
				}
				hizCapturePending = false;
			}
			if (pass.isTranslucent()) {
				hizCapturePending = false;
				device.invalidateHiZ();
			}
		}
		Program program = programs.get(pass);
		if (program == null) {
			program = new Program(compile(pass, vertexType));
			programs.put(pass, program);
		}
		active = program.terrain;
		updatePack(program.terrain, pass, vertexType);
		return program;
	}

	void endFrame() {
		frameStartPending = true;
		hizCapturePending = false;
		device.invalidateHiZ();
	}

	/** Builds (or drops) the pack's program for this pass when the override or its sources changed. */
	private void updatePack(Terrain terrain, TerrainRenderPass pass, ChunkVertexType vertexType) {
		PackPrograms o = override;
		int generation = overrideGeneration;
		int slot = shadowPass ? 1 : 0;
		terrain.terrainPass = pass;
		if (terrain.packGenerations[slot] == generation) {
			return;
		}
		terrain.packGenerations[slot] = generation;
		if (terrain.packs[slot] != null) {
			Terrain old = terrain.packs[slot];
			terrain.packs[slot] = null;
			device.stream.defer(old::destroy);
		}
		if (o == null) {
			return;
		}
		try {
			String[] sources = o.sources(pass, shadowPass);
			if (sources != null) {
				terrain.packs[slot] = compile(pass, vertexType, sources[0], sources.length > 2 ? sources[2] : null, sources[1],
						shadowPass ? "shader pack shadow" : "shader pack terrain");
			}
		} catch (RuntimeException e) {
			o.failed(pass, e);
		}
	}

	private Terrain compile(TerrainRenderPass pass, ChunkVertexType vertexType) {
		ShaderConstants constants = new ChunkShaderOptions(ChunkFogMode.SMOOTH, pass, vertexType).constants();
		String vertex = source("blocks/block_layer_opaque.vsh", constants);
		String fragment = source("blocks/block_layer_opaque.fsh", constants);
		return compile(pass, vertexType, vertex, null, fragment, "sodium terrain");
	}

	/** Sodium's include ("chunk_vertex.glsl", "chunk_matrices.glsl", ...) with Sodium's #version/#import lines left out. */
	public static String include(String name) {
		return ShaderLoader.getShaderSource(Identifier.fromNamespaceAndPath("sodium", "include/" + name)).lines()
				.filter(l -> !l.startsWith("#version") && !l.startsWith("#import")).reduce("", (a, l) -> a + l + "\n");
	}

	private Terrain compile(TerrainRenderPass pass, ChunkVertexType vertexType, String vertex, String geometry, String fragment,
			String label) {

		// loose uniforms can't exist in Vulkan: the per-region ones become push constants, the rest one block
		Map<String, String> members = new LinkedHashMap<>();
		for (String source : geometry == null ? new String[] {vertex, fragment} : new String[] {vertex, geometry, fragment}) {
			for (Matcher m = LOOSE.matcher(source); m.find(); ) {
				if (!m.group(2).equals("u_RegionOffset") && !m.group(2).equals("u_CurrentTime")) {
					members.putIfAbsent(m.group(2), m.group(1));
				}
			}
		}
		Terrain terrain = new Terrain();
		StringBuilder block = new StringBuilder("layout(push_constant) uniform VeloPush { vec3 u_RegionOffset; int u_CurrentTime; };\n")
				.append("layout(std140) uniform ").append(BLOCK).append(" {\n");
		int size = 0;
		for (Map.Entry<String, String> member : members.entrySet()) {
			String type = member.getValue();
			int align = switch (type) {
				case "float", "int", "uint", "bool" -> 4;
				case "vec2", "ivec2" -> 8;
				default -> 16;
			};
			int bytes = switch (type) {
				case "float", "int", "uint", "bool" -> 4;
				case "vec2", "ivec2" -> 8;
				case "vec3", "ivec3" -> 12;
				case "mat3" -> 48;
				case "mat4" -> 64;
				default -> 16;
			};
			size = (size + align - 1) / align * align;
			terrain.offsets.put(member.getKey(), size);
			size += bytes;
			block.append("    ").append(type).append(' ').append(member.getKey()).append(";\n");
		}
		block.append("};\n");
		terrain.data = MemoryUtil.memCalloc((size + 15) / 16 * 16);

		List<VkPipelines.Attribute> attributes = new ArrayList<>();
		GlVertexAttributeBinding[] bindings = vertexType.getVertexFormat().getShaderBindings();
		int stride = vertexType.getVertexFormat().getStride();
		terrain.vertexStride = stride;
		for (GlVertexAttributeBinding binding : bindings) {
			attributes.add(new VkPipelines.Attribute(binding.getIndex(), format(binding), binding.getPointer()));
		}
		terrain.pipeline = device.pipelines.custom(pass.getPipeline(), declare(vertex, block.toString()),
				geometry == null ? null : declare(geometry, block.toString()), declare(fragment, block.toString()), INPUTS, attributes.toArray(VkPipelines.Attribute[]::new), stride, PUSH_BYTES,
				label);
		terrain.meshVertexLayoutSupported = supportsMeshVertexLayout(vertexType);
		if (geometry == null && terrain.meshVertexLayoutSupported) {
			terrain.meshTaskSource = VkMeshPipeline.taskShaderSource();
			terrain.meshVertexSource = VkMeshPipeline.meshShaderSource(vertex, block.toString());
			terrain.meshFragmentSource = VkMeshPipeline.fragmentShaderSource(fragment, block.toString());
		}
		VkPipelines.Binding[] declared = terrain.pipeline.bindings;
		terrain.slots = new byte[declared.length];
		for (int i = 0; i < declared.length; i++) {
			terrain.slots[i] = switch (declared[i].name()) {
				case BLOCK -> GLOBALS;
				case "ChunkData" -> CHUNK_DATA;
				case "u_BlockTex" -> BLOCK_TEXTURE;
				case "u_LightTex" -> LIGHT_TEXTURE;
				default -> OTHER;
			};
		}
		return terrain;
	}

	private static String source(String name, ShaderConstants constants) {
		return ShaderParser.parseShader(ShaderLoader.getShaderSource(Identifier.fromNamespaceAndPath("sodium", name)), constants).src();
	}

	/** Takes the loose declarations out and puts the blocks after the #version and #define lines. */
	private static String declare(String source, String block) {
		String body = LOOSE.matcher(source).replaceAll("");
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
			SodiumCommands.Storage chunkStorage, long vertexAddress, long indexAddress, long chunkAddress,
			long elementCounts, long elementPointers, int indexShift, GlIndexType indexType,
			int count, PackPrograms packOverride, VkGpuTextureView[] extra) {
		if (shadowPass) return "shadow_pass_uses_pack_path";
		if (packOverride != null || terrain.drawPack != null || extra != null) return "shader_pack_or_extra_targets";
		if (!VantaBoostSettings.gpuMeshPath()) return "gpu_mesh_path_disabled";
		if (!device.core.meshShader) return "mesh_shader_feature_unavailable";
		if (!device.core.taskShader) return "task_shader_feature_unavailable";
		if (!device.core.meshShaderLimitsSupported) return "mesh_shader_device_limits_unsupported";
		if (!device.core.bufferDeviceAddress) return "buffer_device_address_unavailable";
		if (vertexAddress == 0 || indexAddress == 0 || chunkAddress == 0) return "zero_device_address";
		if (terrain.vertexStride != 20) return "unsupported_vertex_stride_" + terrain.vertexStride;
		if (!terrain.meshVertexLayoutSupported) return "unsupported_compact_vertex_layout";
		// The mesh fetch reads uint32 indices and expands complete Sodium quads.
		if (indexType.getStride() != Integer.BYTES) return "mesh_index_type_unsupported";
		if (!meshBatchHasQuadAlignedDraws(elementCounts, elementPointers, indexShift, count)) {
			return "mesh_index_data_not_quad_aligned";
		}
		if (!terrain.projectionSet || !terrain.modelViewSet) return "terrain_matrices_not_ready";
		if (terrain.meshTaskSource == null || terrain.meshVertexSource == null) return "mesh_shader_source_missing";
		if (chunkStorage == null || chunkStorage.size < 1024) return "chunk_data_storage_too_small";
		if (!meshBatchWithinMeshDispatchLimits(terrain, elementCounts, count)) return "mesh_dispatch_limit_exceeded";
		return null;
	}

	private VkCommandBuffer beginTerrainRendering(VkStream stream, VkGpuTextureView color,
			VkGpuTextureView[] extra, VkGpuTextureView depth) {
		VkCommandBuffer commands = stream.beginRendering(color, extra, depth, false, 0, false, 1f);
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
		VkGpuTextureView[] extra = null;
		int colorKey;
		int[] formats = null;
		PackPrograms packOverride = override;
		if (shadowPass && (terrain.drawPack == null || !terrain.drawPack.pipeline.valid || packOverride == null)) {
			return; // a shadow pass without the pack's shadow program draws nothing
		}
		if (terrain.drawPack != null && terrain.packTargets != null && terrain.drawPack.pipeline.valid && packOverride != null) {
			VkGpuTextureView[] targets = terrain.packTargets;
			color = targets[0];
			if (terrain.packDepth != null) {
				depth = terrain.packDepth;
			}
			extra = targets.length > 1 ? (terrain.packExtra != null && terrain.packExtra.length == targets.length - 1
					&& sameViews(terrain.packExtra, targets) ? terrain.packExtra
					: (terrain.packExtra = java.util.Arrays.copyOfRange(targets, 1, targets.length))) : null;
			colorKey = terrain.packKey;
			formats = targets.length > 1 ? terrain.packFormats : null;
			terrain = terrain.drawPack;
		} else {
			packOverride = null;
			colorKey = color.texture().image.format();
		}
		if (extra != null) flushMeshBatch();
		else flushMeshBatchUnlessTarget(color, depth);
		VkCommandBuffer commands = beginTerrainRendering(stream, color, extra, depth);
		stream.statDraws++;
		long pipeline = terrain.pipeline.variant(colorKey, formats, depth == null ? 0 : depth.texture().image.format());
		if (terrain.dirty || globalsOwner != terrain || globalsSubmission != stream.serial()) {
			int size = terrain.data.capacity();
			VkStream.Slice slice = stream.allocateForGpu(size);
			MemoryUtil.memCopy(MemoryUtil.memAddress(terrain.data, 0), slice.address, size);
			globalsBuffer = slice.buffer;
			globalsOffset = slice.offset;
			globalsSubmission = stream.serial();
			globalsOwner = terrain;
			terrain.dirty = false;
		}

		// Resolve stable geometry residency for the GPU mesh path, but do not bind conventional graphics state yet.
		SodiumCommands.Storage chunkStorage = tessellation.chunkStorage;
		if (terrain.chunkData != null && tessellation.chunkData != terrain.chunkData) {
			tessellation.chunkData = terrain.chunkData;
			tessellation.chunkStorage = chunkStorage = commandList.storage(terrain.chunkData);
		}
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

		long chunkBuffer = chunkStorage == null ? 0 : commandList.handle(chunkStorage);
		long chunkOffset = chunkStorage == null ? 0 : SodiumCommands.offset(chunkStorage);
		long chunkSize = chunkStorage == null ? 0 : chunkStorage.size;
		long vertexAddress = commandList.deviceAddress(vertexStorage);
		long indexAddress = commandList.deviceAddress(indexStorage);
		long chunkAddress = commandList.deviceAddress(chunkStorage);

		// The fallback uses Sodium's indexed indirect format; the mesh path needs only its compact draw table.
		int shift = Integer.numberOfTrailingZeros(indexType.getStride());
		long elementCounts = batch.pElementCount;
		long elementPointers = batch.pElementPointer;
		long baseVertices = batch.pBaseVertex;
		String meshFallbackReason = meshPathFallbackReason(terrain, tessellation, chunkStorage,
				vertexAddress, indexAddress, chunkAddress, elementCounts, elementPointers, shift, indexType,
				count, packOverride, extra);
		if (meshFallbackReason == null) {
			TerrainRegionRegistry.Entry region = regions.upsert(tessellation,
					MemoryUtil.memGetFloat(terrain.push), MemoryUtil.memGetFloat(terrain.push + 4),
					MemoryUtil.memGetFloat(terrain.push + 8),
					vertices, vertexOffset, vertexStorage.size, vertexAddress,
					indices, indexOffset, indexStorage.size, indexAddress,
					chunkBuffer, chunkOffset, chunkSize, chunkAddress,
					this::retireRegion);
			if (!ensureRegionTable(region)) {
				meshFallbackReason = "region_table_capacity_exceeded";
			} else if (count > VkMeshPipeline.MAX_DRAWS_PER_REGION) {
				meshFallbackReason = "draws_per_region_limit_exceeded";
			} else if (terrain.data.capacity() > device.maxUniformRange) {
				meshFallbackReason = "terrain_uniform_range_exceeded";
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
						if (!stream.isRendering()) commands = beginTerrainRendering(stream, color, extra, depth);
						queueMeshDraw(commands, terrain.meshPipeline,
								globalsBuffer, globalsOffset, terrain.data.capacity(),
								terrain.blocks, terrain.light, drawSlot, region.id, currentTime,
								terrain.projectionMatrix, terrain.modelViewMatrix, color, depth, count);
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
		if (!stream.isRendering()) commands = beginTerrainRendering(stream, color, extra, depth);
		TerrainDiagnostics.record("indexed", meshFallbackReason == null ? "indexed_path_selected" : meshFallbackReason, count);
		// The mesh path above does not need the conventional graphics descriptors or vertex/index bindings.
		if (pipeline != boundPipeline) {
			vkCmdBindPipeline(commands, VK_PIPELINE_BIND_POINT_GRAPHICS, pipeline);
			boundPipeline = pipeline;
		}
		VkPipelines.Binding[] bindings = terrain.pipeline.bindings;
		for (int i = 0; i < bindings.length; i++) {
			long at = descriptors + (long) i * VkPipelines.DESCRIPTOR_STRIDE;
			switch (terrain.slots[i]) {
				case GLOBALS -> buffer(at, globalsBuffer, globalsOffset, terrain.data.capacity());
				case CHUNK_DATA -> {
					if (tessellation.chunkData != terrain.chunkData) {
						tessellation.chunkData = terrain.chunkData;
						tessellation.chunkStorage = chunkStorage = commandList.storage(terrain.chunkData);
					}
					buffer(at, commandList.handle(chunkStorage), SodiumCommands.offset(chunkStorage),
							Math.min(device.maxUniformRange, chunkStorage.size));
				}
				case BLOCK_TEXTURE -> texture(at, terrain.blocks);
				case LIGHT_TEXTURE -> texture(at, terrain.light);
				default -> {
					Object bound = packOverride == null ? null : packOverride.binding(bindings[i].name());
					VkPipelines.Kind kind = bindings[i].kind();
					if (bound instanceof Object[] pair && kind == VkPipelines.Kind.SAMPLER) {
						texture(at, new VkRenderPassImpl.Texture((VkGpuTextureView) pair[0], (VkGpuSampler) pair[1]));
					} else if (bound instanceof Object[] pair && kind == VkPipelines.Kind.STORAGE_IMAGE) {
						buffer(at, 0, ((VkGpuTextureView) pair[0]).sampled, VK_IMAGE_LAYOUT_GENERAL);
					} else if (bound instanceof VkGpuBuffer ubo && kind == VkPipelines.Kind.UNIFORM) {
						buffer(at, ubo.handle(), ubo.offset(), Math.min(device.maxUniformRange, ubo.size()));
					} else if (bound instanceof VkGpuBuffer ssbo && kind == VkPipelines.Kind.STORAGE_BUFFER) {
						buffer(at, ssbo.handle(), ssbo.offset(), ssbo.size());
					} else if (kind == VkPipelines.Kind.SAMPLER) {
						texture(at, bindings[i].volume() ? device.blankVolume : bindings[i].cube() ? device.blankCube : device.blank);
					} else if (kind == VkPipelines.Kind.STORAGE_IMAGE) {
						buffer(at, 0, device.blankStorage.sampled, VK_IMAGE_LAYOUT_GENERAL);
					} else if (kind == VkPipelines.Kind.STORAGE_BUFFER) {
						VkGpuBuffer zero = (VkGpuBuffer) device.zeroUniform.buffer();
						buffer(at, zero.handle(), zero.offset() + device.zeroUniform.offset(), device.zeroUniform.length());
					} else {
						buffer(at, ((VkGpuBuffer) device.zeroUniform.buffer()).handle(), 0, device.maxUniformRange);
					}
				}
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
		flushMeshBatch();
		if (pipeline != boundPipeline) {
			vkCmdBindPipeline(commands, VK_PIPELINE_BIND_POINT_GRAPHICS, pipeline);
			boundPipeline = pipeline;
		}
		if (device.core.multiDrawIndirect) {
			vkCmdDrawIndexedIndirect(commands, indirect.buffer, indirect.offset, count, 20);
		} else {
			for (int i = 0; i < count; i++) {
				vkCmdDrawIndexedIndirect(commands, indirect.buffer, indirect.offset + i * 20L, 1, 20);
			}
		}
	}

	/** Whether {@code extra} holds targets 1.. (the array object stays the same while they do: the rendering instance continues). */
	private static boolean sameViews(VkGpuTextureView[] extra, VkGpuTextureView[] targets) {
		for (int i = 0; i < extra.length; i++) {
			if (extra[i] != targets[i + 1]) {
				return false;
			}
		}
		return true;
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
		frameStartPending = true;
		hizCapturePending = false;
		device.invalidateHiZ();
		programs.values().forEach(program -> program.terrain.destroy());
		programs.clear();
		active = null;
		globalsOwner = null;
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
}
