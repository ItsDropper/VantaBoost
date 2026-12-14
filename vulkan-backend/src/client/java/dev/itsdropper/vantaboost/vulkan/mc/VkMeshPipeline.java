package dev.itsdropper.vantaboost.vulkan.mc;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.LongBuffer;
import java.util.regex.Pattern;

import com.mojang.blaze3d.pipeline.BlendFunction;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.platform.LogicOp;
import com.mojang.blaze3d.platform.PolygonMode;
import dev.itsdropper.vantaboost.vulkan.core.ShaderCompiler;
import dev.itsdropper.vantaboost.vulkan.core.VkCore;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.*;

import static dev.itsdropper.vantaboost.vulkan.core.VkCore.check;
import static org.lwjgl.system.MemoryStack.stackPush;
import static org.lwjgl.vulkan.EXTMeshShader.*;
import static org.lwjgl.vulkan.KHRPushDescriptor.*;
import static org.lwjgl.vulkan.VK13.*;

/**
 * GPU-driven Sodium terrain path for the compact 20-byte chunk format.
 *
 * Each task workgroup tests up to 32 Sodium section draws in parallel, rejecting sections outside the camera frustum.
 * It emits a compact rectangular mesh-workgroup grid for surviving draws; each mesh workgroup expands at most 252
 * indexed vertices. The indexed fallback remains available on devices without task/mesh shader support.
 * Shader-pack, shadow, non-compact vertex and unsupported-device paths remain on the conventional renderer.
 */
final class VkMeshPipeline implements AutoCloseable {

	private static final int PUSH_BYTES = 100;
	static final int TASK_GROUP_SIZE = 32;
	static final int DRAW_RECORD_BYTES = 12;
	static final int REGION_RECORD_BYTES = 40;
	static final int REGION_GROUP_RECORD_BYTES = 8;
	static final int MAX_DRAWS_PER_REGION = 256;

	static int taskGroupCount(int drawCount) {
		return (drawCount + TASK_GROUP_SIZE - 1) / TASK_GROUP_SIZE;
	}
	private static final int INDICES_PER_MESH = 252;
	private static final Pattern LOOSE = Pattern.compile(
			"(?m)^[ \\t]*uniform[ \\t]+(float|int|uint|bool|vec2|vec3|vec4|ivec2|ivec3|ivec4|mat3|mat4)[ \\t]+(\\w+)[ \\t]*;[^\\n]*$");

	private final VkCore core;
	private final long descriptorLayout;
	private final long layout;
	private final long pipeline;
	private final Matrix4f clip = new Matrix4f();

	static String taskShaderSource() {
		return """
			#version 460
			#extension GL_EXT_mesh_shader : require
			#extension GL_EXT_buffer_reference : require
			#extension GL_EXT_shader_explicit_arithmetic_types_int64 : require
			layout(local_size_x = 32) in;
			struct DrawCommand {
				uint indexCount;
				uint firstIndex;
				int vertexOffset;
			};
			struct RegionCommand {
				uint64_t vertexAddress;
				uint64_t indexAddress;
				uint64_t chunkAddress;
				float regionX;
				float regionY;
				float regionZ;
				uint reserved;
			};
			struct RegionGroupCommand { uint regionIndex; uint firstDrawAndCount; };
			layout(set = 0, binding = 6, std430) readonly buffer DrawData { DrawCommand drawCommands[]; };
			layout(set = 0, binding = 7, std430) readonly buffer RegionData { RegionCommand regionCommands[]; };
			layout(set = 0, binding = 8, std430) readonly buffer RegionGroupData { RegionGroupCommand regionGroups[]; };
			layout(set = 0, binding = 9, std140) uniform VeloHiZData { mat4 viewProjection; vec2 viewportSize; uint mipCount; uint enabled; } veloHiZ;
			layout(set = 0, binding = 10) uniform sampler2D veloHiZTexture;
			layout(buffer_reference, std430, buffer_reference_align = 4) readonly buffer VertexData { uint vertexWords[]; };
			layout(buffer_reference, std430, buffer_reference_align = 4) readonly buffer IndexData { uint indexWords[]; };
			layout(push_constant) uniform VeloPush { vec4 cullPlanes[6]; int currentTime; } veloPush;
			struct VeloTaskPayload {
				uint drawIndices[32];
				uint meshGroupOffsets[33];
				uint visibleCount;
				uint regionIndex;
				int currentTime;
			};
			taskPayloadSharedEXT VeloTaskPayload veloPayload;
			shared uint veloMeshGroupCounts[32];
			shared uint veloVisibleCount;
			shared uint veloRegionVisible;
			shared uint veloRegionIndex;
			shared uint veloFirstDraw;
			shared uint veloDrawCount;
			shared int veloCurrentTime;
			bool hizOccluded(vec3 lower, vec3 upper) {
				if (veloHiZ.enabled == 0u || veloHiZ.mipCount == 0u) return false;
				// Project the AABB as a center plus a conservative clip-space radius.
				// This replaces eight full matrix transforms with two and remains conservative
				// because each clip component is bounded independently before perspective division.
				vec3 center = (lower + upper) * 0.5;
				vec3 extent = (upper - lower) * 0.5;
				vec4 clipCenter = veloHiZ.viewProjection * vec4(center, 1.0);
				vec4 clipExtent = abs(veloHiZ.viewProjection[0]) * extent.x
						+ abs(veloHiZ.viewProjection[1]) * extent.y
						+ abs(veloHiZ.viewProjection[2]) * extent.z;
				vec4 clipMin = clipCenter - clipExtent;
				vec4 clipMax = clipCenter + clipExtent;
				if (clipMin.w <= 0.0001 || clipMin.z < 0.0) return false;
				if (clipCenter.z - clipCenter.w + clipExtent.z + clipExtent.w > 0.0) return false;

				float x0 = clipMin.x / clipMin.w;
				float x1 = clipMin.x / clipMax.w;
				float x2 = clipMax.x / clipMin.w;
				float x3 = clipMax.x / clipMax.w;
				float y0 = clipMin.y / clipMin.w;
				float y1 = clipMin.y / clipMax.w;
				float y2 = clipMax.y / clipMin.w;
				float y3 = clipMax.y / clipMax.w;
				vec2 uvMin = vec2(min(min(x0, x1), min(x2, x3)),
						min(min(y0, y1), min(y2, y3))) * 0.5 + 0.5;
				vec2 uvMax = vec2(max(max(x0, x1), max(x2, x3)),
						max(max(y0, y1), max(y2, y3))) * 0.5 + 0.5;
				if (any(lessThan(uvMin, vec2(0.0))) || any(greaterThan(uvMax, vec2(1.0)))) return false;
				vec2 padding = 1.0 / veloHiZ.viewportSize;
				uvMin -= padding;
				uvMax += padding;
				if (any(lessThan(uvMin, vec2(0.0))) || any(greaterThan(uvMax, vec2(1.0)))) return false;
				vec2 pixelSpan = (uvMax - uvMin) * veloHiZ.viewportSize;
				int mip = clamp(int(ceil(log2(max(max(pixelSpan.x, pixelSpan.y), 2.0)))) - 1,
						0, int(veloHiZ.mipCount) - 1);
				ivec2 levelSize = textureSize(veloHiZTexture, mip);
				ivec2 lo = clamp(ivec2(floor(uvMin * vec2(levelSize))), ivec2(0), levelSize - 1);
				ivec2 hi = clamp(ivec2(floor(uvMax * vec2(levelSize))), ivec2(0), levelSize - 1);
				if (any(greaterThan(hi - lo, ivec2(2)))) return false;
				float farthestOccluder = 0.0;
				for (int y = lo.y; y <= hi.y; y++) {
					for (int x = lo.x; x <= hi.x; x++) {
						farthestOccluder = max(farthestOccluder, texelFetch(veloHiZTexture, ivec2(x, y), mip).r);
					}
				}
				float nearestDepth = clipMin.z / clipMax.w;
				return nearestDepth > farthestOccluder + 0.0005;
			}
			void main() {
				uint lane = gl_LocalInvocationIndex;
				if (lane == 0u) {
					veloVisibleCount = 0u;
					RegionGroupCommand group = regionGroups[gl_WorkGroupID.x];
					veloRegionIndex = group.regionIndex;
					veloFirstDraw = group.firstDrawAndCount & ~31u;
					veloDrawCount = (group.firstDrawAndCount & 31u) + 1u;
					veloCurrentTime = veloPush.currentTime;
					RegionCommand firstRegion = regionCommands[veloRegionIndex];
					vec3 regionLower = vec3(firstRegion.regionX, firstRegion.regionY, firstRegion.regionZ) - vec3(2.0);
					vec3 regionUpper = vec3(firstRegion.regionX + 130.0, firstRegion.regionY + 66.0, firstRegion.regionZ + 130.0);
					bool regionVisible = true;
					for (int i = 0; i < 6; i++) {
						vec3 positive = mix(regionLower, regionUpper, greaterThanEqual(veloPush.cullPlanes[i].xyz, vec3(0.0)));
						if (dot(veloPush.cullPlanes[i].xyz, positive) + veloPush.cullPlanes[i].w < 0.0) {
							regionVisible = false;
							break;
						}
					}
					veloRegionVisible = regionVisible ? 1u : 0u;
				}
				barrier();

				uint drawIndex = veloFirstDraw + lane;
				bool visible = veloRegionVisible != 0u && lane < veloDrawCount;
				vec3 sectionLower = vec3(0.0);
				vec3 sectionUpper = vec3(0.0);
				DrawCommand command;
				RegionCommand region;
				if (visible) {
					command = drawCommands[drawIndex];
					region = regionCommands[veloRegionIndex];
					visible = command.indexCount >= 3u && region.vertexAddress != 0ul && region.indexAddress != 0ul;
				}
				if (visible) {
					VertexData vertices = VertexData(region.vertexAddress);
					IndexData indices = IndexData(region.indexAddress);
					uint firstVertex = uint(int(indices.indexWords[command.firstIndex]) + command.vertexOffset);
					uint sectionData = vertices.vertexWords[firstVertex * 5u + 4u];
					uint section = (sectionData >> 24u) & 255u;
					uvec3 relativeSection = (uvec3(section) >> uvec3(5u, 0u, 2u)) & uvec3(7u, 3u, 7u);
					sectionLower = vec3(region.regionX, region.regionY, region.regionZ) + vec3(relativeSection) * 16.0 - vec3(2.0);
					sectionUpper = sectionLower + vec3(20.0);
					for (int i = 0; i < 6; i++) {
						vec3 positive = mix(sectionLower, sectionUpper, greaterThanEqual(veloPush.cullPlanes[i].xyz, vec3(0.0)));
						if (dot(veloPush.cullPlanes[i].xyz, positive) + veloPush.cullPlanes[i].w < 0.0) {
							visible = false;
							break;
						}
					}
				}
				if (visible && veloHiZ.enabled != 0u) {
					visible = !hizOccluded(sectionLower, sectionUpper);
				}

				if (visible) {
					uint compactSlot = atomicAdd(veloVisibleCount, 1u);
					veloPayload.drawIndices[compactSlot] = drawIndex;
					veloMeshGroupCounts[compactSlot] = (command.indexCount + 251u) / 252u;
				}
				barrier();
				if (lane == 0u) {
					uint totalMeshGroups = 0u;
					for (uint i = 0u; i < veloVisibleCount; i++) {
						veloPayload.meshGroupOffsets[i] = totalMeshGroups;
						totalMeshGroups += veloMeshGroupCounts[i];
					}
					veloPayload.meshGroupOffsets[veloVisibleCount] = totalMeshGroups;
					veloPayload.visibleCount = veloVisibleCount;
					veloPayload.regionIndex = veloRegionIndex;
					veloPayload.currentTime = veloCurrentTime;
				}
				barrier();

				// Prefix-sum each visible draw's exact mesh-workgroup count. This avoids
				// launching the rectangular visibleCount * maxMeshGroups grid and its empty lanes.
				EmitMeshTasksEXT(veloPayload.meshGroupOffsets[veloVisibleCount], 1u, 1u);
			}
			""";
	}
	static String meshShaderSource(String vertexSource, String block) {
		ChunkReference chunk = addressChunkData(vertexSource);
		if (chunk == null) return null;
		String meshBlock = block.replace(
				"layout(push_constant) uniform VeloPush { vec3 u_RegionOffset; int u_CurrentTime; };",
				"layout(push_constant) uniform VeloPush { vec4 cullPlanes[6]; int currentTime; } veloPush;");
		String source = declare(chunk.source(), meshBlock)
				.replaceFirst("(?m)^#version[^\\r\\n]*\\R?", "")
				.replace("in uvec2 a_Position;", "uvec2 a_Position;")
				.replace("in vec4 a_Color;", "vec4 a_Color;")
				.replace("in uvec2 a_TexCoord;", "uvec2 a_TexCoord;")
				.replace("in uvec4 a_LightAndData;", "uvec4 a_LightAndData;")
				.replace("out vec4 v_Color;", "layout(location = 0) out vec4 v_Color[];")
				.replace("out vec2 v_TexCoord;", "layout(location = 1) out vec2 v_TexCoord[];")
				.replace("out vec2 v_FragDistance;", "layout(location = 2) out vec2 v_FragDistance[];")
				.replace("out float fadeFactor;", "layout(location = 3) out float fadeFactor[];")
				.replace("flat out uint v_Material;", "layout(location = 4) flat out uint v_Material[];")
				.replace("uniform sampler2D u_LightTex;", "layout(set = 0, binding = 3) uniform sampler2D u_LightTex;")
				.replace("layout(std140) uniform VeloTerrain", "layout(set = 0, binding = 0, std140) uniform VeloTerrain")
				.replace("void main() {", "void processVertex(uint vertexIndex, uint outputIndex, DrawCommand draw, RegionCommand drawRegion, VertexData vertices, ChunkDataRef chunkData) {");
		String decode = """
			uint wordOffset = vertexIndex * 5u;
			a_Position = uvec2(vertices.vertexWords[wordOffset], vertices.vertexWords[wordOffset + 1u]);
			a_Color = unpackUnorm4x8(vertices.vertexWords[wordOffset + 2u]);
			uint textureWord = vertices.vertexWords[wordOffset + 3u];
			a_TexCoord = uvec2(textureWord & 65535u, textureWord >> 16u);
			uint lightWord = vertices.vertexWords[wordOffset + 4u];
			a_LightAndData = uvec4(lightWord & 255u, (lightWord >> 8u) & 255u,
					(lightWord >> 16u) & 255u, lightWord >> 24u);
			""";
		source = source.replace("_vert_init();", decode + "\n\t_vert_init();")
				.replace("gl_Position =", "gl_MeshVerticesEXT[outputIndex].gl_Position =")
				.replace("v_Color =", "v_Color[outputIndex] =")
				.replace("v_TexCoord =", "v_TexCoord[outputIndex] =")
				.replace("v_FragDistance =", "v_FragDistance[outputIndex] =")
				.replace("fadeFactor =", "fadeFactor[outputIndex] =")
				.replace("v_Material =", "v_Material[outputIndex] =");
		String declarations = """
			#version 460
			#extension GL_EXT_mesh_shader : require
			#extension GL_EXT_buffer_reference : require
			#extension GL_EXT_shader_explicit_arithmetic_types_int64 : require
			layout(local_size_x = 32) in;
			layout(triangles, max_vertices = 252, max_primitives = 84) out;
			struct DrawCommand {
				uint indexCount;
				uint firstIndex;
				int vertexOffset;
			};
			struct RegionCommand {
				uint64_t vertexAddress;
				uint64_t indexAddress;
				uint64_t chunkAddress;
				float regionX;
				float regionY;
				float regionZ;
				uint reserved;
			};
			layout(set = 0, binding = 6, std430) readonly buffer DrawData { DrawCommand drawCommands[]; };
			layout(set = 0, binding = 7, std430) readonly buffer RegionData { RegionCommand regionCommands[]; };
			layout(buffer_reference, std430, buffer_reference_align = 4) readonly buffer VertexData { uint vertexWords[]; };
			layout(buffer_reference, std430, buffer_reference_align = 4) readonly buffer IndexData { uint indexWords[]; };
			%CHUNK_DECL%
			struct VeloTaskPayload {
				uint drawIndices[32];
				uint meshGroupOffsets[33];
				uint visibleCount;
				uint regionIndex;
				int currentTime;
			};
			taskPayloadSharedEXT VeloTaskPayload veloPayload;
			shared uint veloHashKeys[512];
			shared uint veloHashValues[512];
			shared uint veloUniqueVertices[252];
			shared uint veloOccurrenceMap[252];
			shared uint veloUniqueCount;
			#define u_RegionOffset vec3(drawRegion.regionX, drawRegion.regionY, drawRegion.regionZ)
			#define u_CurrentTime veloPayload.currentTime
			%CHUNK_MACROS%
			""";
		String main = """
			void main() {
				uint taskIndex = gl_WorkGroupID.x;
				uint low = 0u;
				uint high = veloPayload.visibleCount;
				while (low + 1u < high) {
					uint middle = (low + high) >> 1u;
					if (veloPayload.meshGroupOffsets[middle] <= taskIndex) low = middle;
					else high = middle;
				}
				uint drawSlot = low;
				uint segment = taskIndex - veloPayload.meshGroupOffsets[drawSlot];
				uint drawIndex = veloPayload.drawIndices[drawSlot];
				if (drawIndex == 0xffffffffu) {
					SetMeshOutputsEXT(0u, 0u);
					return;
				}
				DrawCommand draw = drawCommands[drawIndex];
				RegionCommand drawRegion = regionCommands[veloPayload.regionIndex];
				uint firstIndex = segment * 252u;
				if (firstIndex >= draw.indexCount || drawRegion.vertexAddress == 0ul || drawRegion.indexAddress == 0ul || drawRegion.chunkAddress == 0ul) {
					SetMeshOutputsEXT(0u, 0u);
					return;
				}
				uint vertexCount = min(252u, draw.indexCount - firstIndex);
				vertexCount -= vertexCount % 3u;
				uint primitiveCount = vertexCount / 3u;
				VertexData vertices = VertexData(drawRegion.vertexAddress);
				IndexData indices = IndexData(drawRegion.indexAddress);
				ChunkDataRef chunkData = ChunkDataRef(drawRegion.chunkAddress);

				// Build a workgroup-local vertex cache. The table is twice the maximum
				// index count, so linear probing always has free slots at <= 50% load.
				for (uint slot = gl_LocalInvocationIndex; slot < 512u; slot += gl_WorkGroupSize.x) {
					veloHashKeys[slot] = 0xffffffffu;
				}
				if (gl_LocalInvocationIndex == 0u) veloUniqueCount = 0u;
				barrier();

				for (uint i = gl_LocalInvocationIndex; i < vertexCount; i += gl_WorkGroupSize.x) {
					uint index = indices.indexWords[draw.firstIndex + firstIndex + i];
					uint vertexIndex = uint(int(index) + draw.vertexOffset);
					uint hash = (vertexIndex * 2654435761u) & 511u;
					for (uint probe = 0u; probe < 512u; probe++) {
						uint slot = (hash + probe) & 511u;
						uint previous = atomicCompSwap(veloHashKeys[slot], 0xffffffffu, vertexIndex);
						if (previous == 0xffffffffu) {
							uint unique = atomicAdd(veloUniqueCount, 1u);
							veloHashValues[slot] = unique;
							veloUniqueVertices[unique] = vertexIndex;
							veloOccurrenceMap[i] = slot;
							break;
						}
						if (previous == vertexIndex) {
							veloOccurrenceMap[i] = slot;
							break;
						}
					}
				}
				// Insertion winners publish both the key and compact ID before any
				// invocation resolves its saved hash slot into an output vertex ID.
				barrier();

				for (uint i = gl_LocalInvocationIndex; i < vertexCount; i += gl_WorkGroupSize.x) {
					veloOccurrenceMap[i] = veloHashValues[veloOccurrenceMap[i]];
				}
				barrier();

				SetMeshOutputsEXT(veloUniqueCount, primitiveCount);
				barrier();
				for (uint i = gl_LocalInvocationIndex; i < veloUniqueCount; i += gl_WorkGroupSize.x) {
					processVertex(veloUniqueVertices[i], i, draw, drawRegion, vertices, chunkData);
				}
				for (uint primitive = gl_LocalInvocationIndex; primitive < primitiveCount; primitive += gl_WorkGroupSize.x) {
					gl_PrimitiveTriangleIndicesEXT[primitive] =
						uvec3(veloOccurrenceMap[primitive * 3u],
							veloOccurrenceMap[primitive * 3u + 1u],
							veloOccurrenceMap[primitive * 3u + 2u]);
				}
			}
			""";
		return declarations.replace("%CHUNK_DECL%", chunk.declaration())
				.replace("%CHUNK_MACROS%", chunk.macros()) + source + "\n" + main;
	}

	private record ChunkReference(String source, String declaration, String macros) {
	}

	private static ChunkReference addressChunkData(String source) {
		Pattern blockPattern = Pattern.compile("layout\\s*\\(\\s*std140\\s*\\)\\s*uniform\\s+ChunkData\\s*\\{(.*?)\\}\\s*(\\w+)?\\s*;", Pattern.DOTALL);
		java.util.regex.Matcher block = blockPattern.matcher(source);
		if (!block.find()) return null;
		String members = block.group(1);
		String instance = block.group(2);
		StringBuilder declaration = new StringBuilder("layout(buffer_reference, std140, buffer_reference_align = 16) readonly buffer ChunkDataRef {")
				.append(members).append("};\n");
		StringBuilder macros = new StringBuilder();
		Pattern memberPattern = Pattern.compile("\\b(?:float|int|uint|bool|vec[234]|ivec[234]|uvec[234]|mat[234])\\s+(\\w+)\\s*(?:\\[[^]]*\\])?\\s*;");
		java.util.regex.Matcher member = memberPattern.matcher(members);
		while (member.find()) {
			String name = member.group(1);
			if (instance == null || instance.isBlank()) {
				macros.append("#define ").append(name).append(" chunkData.").append(name).append("\n");
			} else {
				source = source.replaceAll("\\b" + Pattern.quote(instance) + "\\s*\\.\\s*" + Pattern.quote(name) + "\\b",
						"chunkData." + name);
			}
		}
		return new ChunkReference(blockPattern.matcher(source).replaceFirst(""), declaration.toString(), macros.toString());
	}
	static String fragmentShaderSource(String fragmentSource, String block) {
		// Sodium sources are desktop-GLSL. Strip every inherited version directive,
		// including directives retained from imported snippets, then use Vulkan GLSL 460.
		String source = Pattern.compile("(?m)^[ \\t]*#version[^\\r\\n]*(?:\\r?\\n|$)")
				.matcher(declare(fragmentSource, block)).replaceAll("");
		source = "#version 460\n#define sampler velo_sampler\n" + source;

		// Vulkan SPIR-V requires explicit locations on every user interface variable.
		// Assign Sodium's stable varyings by name and number fragment outputs by declaration order.
		java.util.Map<String, Integer> knownInputs = java.util.Map.of(
				"v_Color", 0, "v_TexCoord", 1, "v_FragDistance", 2, "fadeFactor", 3, "v_Material", 4);
		java.util.Map<String, Integer> outputs = new java.util.LinkedHashMap<>();
		Pattern declarations = Pattern.compile(
				"(?m)^([ \\t]*)(?:layout[ \\t]*\\(([^)]*)\\)[ \\t]*)?((?:(?:flat|smooth|noperspective|centroid|sample)\\s+)*)"
						+ "(in|out)\\s+(\\w+)\\s+(\\w+)\\s*;");
		java.util.regex.Matcher matcher = declarations.matcher(source);
		StringBuffer located = new StringBuffer();
		int nextInput = knownInputs.size();
		while (matcher.find()) {
			String layout = matcher.group(2);
			String direction = matcher.group(4);
			String type = matcher.group(5);
			String name = matcher.group(6);
			if (layout != null && Pattern.compile("\\blocation\\s*=").matcher(layout).find()) {
				continue;
			}
			int location;
			if (direction.equals("in")) {
				location = knownInputs.containsKey(name) ? knownInputs.get(name) : nextInput++;
			} else {
				location = outputs.computeIfAbsent(name, ignored -> outputs.size());
			}
			String locationLayout = layout == null ? "layout(location = " + location + ") "
					: "layout(" + layout + ", location = " + location + ") ";
			String replacement = matcher.group(1) + locationLayout + matcher.group(3)
					+ direction + " " + type + " " + name + ";";
			matcher.appendReplacement(located, java.util.regex.Matcher.quoteReplacement(replacement));
		}
		matcher.appendTail(located);
		return located.toString()
				.replace("uniform sampler2D u_BlockTex;", "layout(set = 0, binding = 2) uniform sampler2D u_BlockTex;")
				.replace("layout(std140) uniform VeloTerrain", "layout(set = 0, binding = 0, std140) uniform VeloTerrain");
	}

	private static String declare(String source, String block) {
		String body = LOOSE.matcher(source).replaceAll("");
		java.util.regex.Matcher main = Pattern.compile(
				"(?m)^[ \\t]*(?:precision|in|out|uniform|layout|const|struct|vec\\d|uvec\\d|uint|float|void|bool)\\b").matcher(body);
		int at = main.find() ? main.start() : body.length();
		return body.substring(0, at) + block + "\n" + body.substring(at);
	}

	VkMeshPipeline(VkCore core, RenderPipeline state, String taskSource, String meshSource, String fragmentSource,
			int colorFormat, int depthFormat, String name) {
		if (!core.meshShader || !core.taskShader) {
			throw new UnsupportedOperationException(core.deviceName + " needs VK_EXT_mesh_shader task+mesh support");
		}
		if (colorFormat == 0 || meshSource == null || fragmentSource == null) {
			throw new IllegalArgumentException("A mesh shader, fragment shader and color target are required");
		}
		this.core = core;
		long task = 0;
		long mesh = 0;
		long fragment = 0;
		long createdSet = 0;
		long createdLayout = 0;
		long createdPipeline = 0;
		try (ShaderCompiler compiler = new ShaderCompiler()) {
			task = createModule(compiler.compileTask(taskSource, name + ".task"), name + ".task");
			mesh = createModule(compiler.compileMesh(meshSource, name + ".mesh"), name + ".mesh");
			fragment = createModule(compiler.compile(fragmentSource, false, name + ".frag"), name + ".frag");
			try (MemoryStack stack = stackPush()) {
				LongBuffer handle = stack.mallocLong(1);
				VkDescriptorSetLayoutBinding.Buffer bindings = VkDescriptorSetLayoutBinding.calloc(8, stack);
				int taskMesh = VK_SHADER_STAGE_TASK_BIT_EXT | VK_SHADER_STAGE_MESH_BIT_EXT;
				bindings.get(0).binding(0).descriptorType(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER).descriptorCount(1)
						.stageFlags(VK_SHADER_STAGE_MESH_BIT_EXT | VK_SHADER_STAGE_FRAGMENT_BIT);
				bindings.get(1).binding(2).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(1)
						.stageFlags(VK_SHADER_STAGE_FRAGMENT_BIT);
				bindings.get(2).binding(3).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(1)
						.stageFlags(VK_SHADER_STAGE_MESH_BIT_EXT);
				bindings.get(3).binding(6).descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER).descriptorCount(1).stageFlags(taskMesh);
				bindings.get(4).binding(7).descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER).descriptorCount(1).stageFlags(taskMesh);
				bindings.get(5).binding(8).descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER).descriptorCount(1).stageFlags(VK_SHADER_STAGE_TASK_BIT_EXT);
				bindings.get(6).binding(9).descriptorType(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER).descriptorCount(1).stageFlags(VK_SHADER_STAGE_TASK_BIT_EXT);
				bindings.get(7).binding(10).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(1).stageFlags(VK_SHADER_STAGE_TASK_BIT_EXT);
				VkDescriptorSetLayoutCreateInfo setInfo = VkDescriptorSetLayoutCreateInfo.calloc(stack).sType$Default()
						.flags(VK_DESCRIPTOR_SET_LAYOUT_CREATE_PUSH_DESCRIPTOR_BIT_KHR).pBindings(bindings);
				check(vkCreateDescriptorSetLayout(core.device, setInfo, null, handle), "terrain mesh descriptor layout");
				createdSet = handle.get(0);
				VkPushConstantRange.Buffer push = VkPushConstantRange.calloc(1, stack);
				push.get(0).stageFlags(taskMesh).offset(0).size(PUSH_BYTES);
				VkPipelineLayoutCreateInfo layoutInfo = VkPipelineLayoutCreateInfo.calloc(stack).sType$Default()
						.pSetLayouts(stack.longs(createdSet)).pPushConstantRanges(push);
				check(vkCreatePipelineLayout(core.device, layoutInfo, null, handle), "terrain mesh pipeline layout");
				createdLayout = handle.get(0);

				VkPipelineShaderStageCreateInfo.Buffer stages = VkPipelineShaderStageCreateInfo.calloc(3, stack);
				ByteBuffer entry = stack.UTF8("main");
				stages.get(0).sType$Default().stage(VK_SHADER_STAGE_TASK_BIT_EXT).module(task).pName(entry);
				stages.get(1).sType$Default().stage(VK_SHADER_STAGE_MESH_BIT_EXT).module(mesh).pName(entry);
				stages.get(2).sType$Default().stage(VK_SHADER_STAGE_FRAGMENT_BIT).module(fragment).pName(entry);

				VkPipelineViewportStateCreateInfo viewport = VkPipelineViewportStateCreateInfo.calloc(stack).sType$Default()
						.viewportCount(1).scissorCount(1);
				VkPipelineRasterizationStateCreateInfo raster = VkPipelineRasterizationStateCreateInfo.calloc(stack).sType$Default()
					.polygonMode(state.getPolygonMode() == PolygonMode.WIREFRAME && core.fillModeNonSolid
							? VK_POLYGON_MODE_LINE : VK_POLYGON_MODE_FILL)
					.cullMode(state.isCull() ? VK_CULL_MODE_BACK_BIT : VK_CULL_MODE_NONE)
					.frontFace(VK_FRONT_FACE_CLOCKWISE).lineWidth(1f);
				if (state.getDepthBiasConstant() != 0 || state.getDepthBiasScaleFactor() != 0) {
					raster.depthBiasEnable(true).depthBiasConstantFactor(state.getDepthBiasConstant())
						.depthBiasSlopeFactor(state.getDepthBiasScaleFactor());
				}
				VkPipelineMultisampleStateCreateInfo multisample = VkPipelineMultisampleStateCreateInfo.calloc(stack).sType$Default()
					.rasterizationSamples(VK_SAMPLE_COUNT_1_BIT);
				boolean test = depthFormat != 0 && state.getDepthTestFunction() != com.mojang.blaze3d.platform.DepthTestFunction.NO_DEPTH_TEST;
				VkPipelineDepthStencilStateCreateInfo depth = VkPipelineDepthStencilStateCreateInfo.calloc(stack).sType$Default()
					.depthTestEnable(test).depthWriteEnable(test && state.isWriteDepth())
					.depthCompareOp(VkFormats.compare(state.getDepthTestFunction()));
				boolean logic = state.getColorLogic() == LogicOp.OR_REVERSE && core.logicOp;
				VkPipelineColorBlendAttachmentState.Buffer attachment = VkPipelineColorBlendAttachmentState.calloc(1, stack);
				attachment.get(0).colorWriteMask((state.isWriteColor()
						? VK_COLOR_COMPONENT_R_BIT | VK_COLOR_COMPONENT_G_BIT | VK_COLOR_COMPONENT_B_BIT : 0)
						| (state.isWriteAlpha() ? VK_COLOR_COMPONENT_A_BIT : 0));
				if (!logic && state.getBlendFunction().isPresent()) {
					BlendFunction blend = state.getBlendFunction().get();
					attachment.get(0).blendEnable(true)
							.srcColorBlendFactor(VkFormats.factor(blend.sourceColor().name()))
							.dstColorBlendFactor(VkFormats.factor(blend.destColor().name()))
							.srcAlphaBlendFactor(VkFormats.factor(blend.sourceAlpha().name()))
							.dstAlphaBlendFactor(VkFormats.factor(blend.destAlpha().name()))
							.colorBlendOp(VK_BLEND_OP_ADD).alphaBlendOp(VK_BLEND_OP_ADD);
				}
				VkPipelineColorBlendStateCreateInfo blend = VkPipelineColorBlendStateCreateInfo.calloc(stack).sType$Default()
						.pAttachments(attachment);
				if (logic) blend.logicOpEnable(true).logicOp(VK_LOGIC_OP_OR_REVERSE);
				VkPipelineDynamicStateCreateInfo dynamic = VkPipelineDynamicStateCreateInfo.calloc(stack).sType$Default()
					.pDynamicStates(stack.ints(VK_DYNAMIC_STATE_VIEWPORT, VK_DYNAMIC_STATE_SCISSOR));
				VkPipelineRenderingCreateInfo rendering = VkPipelineRenderingCreateInfo.calloc(stack).sType$Default()
					.colorAttachmentCount(1).pColorAttachmentFormats(stack.ints(colorFormat)).depthAttachmentFormat(depthFormat);
				VkGraphicsPipelineCreateInfo.Buffer info = VkGraphicsPipelineCreateInfo.calloc(1, stack);
				info.get(0).sType$Default().pNext(rendering.address()).pStages(stages).pViewportState(viewport)
						.pRasterizationState(raster).pMultisampleState(multisample).pDepthStencilState(depth)
						.pColorBlendState(blend).pDynamicState(dynamic).layout(createdLayout);
				check(vkCreateGraphicsPipelines(core.device, 0, info, null, handle), "terrain mesh pipeline " + name);
				createdPipeline = handle.get(0);
			}
		} catch (RuntimeException e) {
			if (createdPipeline != 0) vkDestroyPipeline(core.device, createdPipeline, null);
			if (createdLayout != 0) vkDestroyPipelineLayout(core.device, createdLayout, null);
			if (createdSet != 0) vkDestroyDescriptorSetLayout(core.device, createdSet, null);
			throw e;
		} finally {
			if (task != 0) vkDestroyShaderModule(core.device, task, null);
			if (mesh != 0) vkDestroyShaderModule(core.device, mesh, null);
			if (fragment != 0) vkDestroyShaderModule(core.device, fragment, null);
		}
		descriptorLayout = createdSet;
		layout = createdLayout;
		pipeline = createdPipeline;
	}

	private long createModule(ByteBuffer code, String name) {
		try (MemoryStack stack = stackPush()) {
			LongBuffer handle = stack.mallocLong(1);
			check(vkCreateShaderModule(core.device, VkShaderModuleCreateInfo.calloc(stack).sType$Default().pCode(code), null, handle),
					"terrain shader module " + name);
			return handle.get(0);
		} finally {
			MemoryUtil.memFree(code);
		}
	}

	void draw(VkCommandBuffer commands,
			long globalsBuffer, long globalsOffset, long globalsRange,
			VkRenderPassImpl.Texture blocks, VkRenderPassImpl.Texture light,
			long drawBuffer, long drawOffset, long drawRange,
			long regionBuffer, long regionOffset, long regionRange,
			long regionGroupBuffer, long regionGroupOffset, long regionGroupRange,
			long hizBuffer, long hizOffset, long hizRange, long hizView, long hizSampler,
			Matrix4fc projection, Matrix4fc modelView, int currentTime, int taskGroupCount) {
		try (MemoryStack stack = stackPush()) {
			VkDescriptorBufferInfo.Buffer globals = VkDescriptorBufferInfo.calloc(1, stack);
			globals.get(0).buffer(globalsBuffer).offset(globalsOffset).range(globalsRange);
			VkDescriptorBufferInfo.Buffer draws = VkDescriptorBufferInfo.calloc(1, stack);
			draws.get(0).buffer(drawBuffer).offset(drawOffset).range(drawRange);
			VkDescriptorBufferInfo.Buffer regions = VkDescriptorBufferInfo.calloc(1, stack);
			regions.get(0).buffer(regionBuffer).offset(regionOffset).range(regionRange);
			VkDescriptorBufferInfo.Buffer regionGroups = VkDescriptorBufferInfo.calloc(1, stack);
			regionGroups.get(0).buffer(regionGroupBuffer).offset(regionGroupOffset).range(regionGroupRange);
			VkDescriptorBufferInfo.Buffer hizParams = VkDescriptorBufferInfo.calloc(1, stack);
			hizParams.get(0).buffer(hizBuffer).offset(hizOffset).range(hizRange);
			VkDescriptorImageInfo.Buffer images = VkDescriptorImageInfo.calloc(2, stack);
			VkDescriptorImageInfo.Buffer hizImage = VkDescriptorImageInfo.calloc(1, stack);
			hizImage.get(0).sampler(hizSampler).imageView(hizView).imageLayout(VK_IMAGE_LAYOUT_GENERAL);
			images.get(0).sampler(blocks.sampler().handle).imageView(blocks.view().sampled).imageLayout(VK_IMAGE_LAYOUT_GENERAL);
			images.get(1).sampler(light.sampler().handle).imageView(light.view().sampled).imageLayout(VK_IMAGE_LAYOUT_GENERAL);
			VkWriteDescriptorSet.Buffer writes = VkWriteDescriptorSet.calloc(8, stack);
			writes.get(0).sType$Default().dstBinding(0).descriptorType(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER).descriptorCount(1).pBufferInfo(globals);
			images.position(0);
			writes.get(1).sType$Default().dstBinding(2).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(1).pImageInfo(images);
			images.position(1);
			writes.get(2).sType$Default().dstBinding(3).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(1).pImageInfo(images);
			writes.get(3).sType$Default().dstBinding(6).descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER).descriptorCount(1).pBufferInfo(draws);
			writes.get(4).sType$Default().dstBinding(7).descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER).descriptorCount(1).pBufferInfo(regions);
			writes.get(5).sType$Default().dstBinding(8).descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER).descriptorCount(1).pBufferInfo(regionGroups);
			writes.get(6).sType$Default().dstBinding(9).descriptorType(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER).descriptorCount(1).pBufferInfo(hizParams);
			writes.get(7).sType$Default().dstBinding(10).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(1).pImageInfo(hizImage);
			vkCmdPushDescriptorSetKHR(commands, VK_PIPELINE_BIND_POINT_GRAPHICS, layout, 0, writes);

			clip.set(projection).mul(modelView);
			ByteBuffer push = stack.calloc(PUSH_BYTES).order(ByteOrder.nativeOrder());
			plane(push, 0, clip.m03() + clip.m00(), clip.m13() + clip.m10(), clip.m23() + clip.m20(), clip.m33() + clip.m30());
			plane(push, 1, clip.m03() - clip.m00(), clip.m13() - clip.m10(), clip.m23() - clip.m20(), clip.m33() - clip.m30());
			plane(push, 2, clip.m03() + clip.m01(), clip.m13() + clip.m11(), clip.m23() + clip.m21(), clip.m33() + clip.m31());
			plane(push, 3, clip.m03() - clip.m01(), clip.m13() - clip.m11(), clip.m23() - clip.m21(), clip.m33() - clip.m31());
			plane(push, 4, clip.m02(), clip.m12(), clip.m22(), clip.m32());
			plane(push, 5, clip.m03() - clip.m02(), clip.m13() - clip.m12(), clip.m23() - clip.m22(), clip.m33() - clip.m32());
			push.putInt(96, currentTime);
			vkCmdPushConstants(commands, layout, VK_SHADER_STAGE_TASK_BIT_EXT | VK_SHADER_STAGE_MESH_BIT_EXT, 0, push);
		}
		vkCmdBindPipeline(commands, VK_PIPELINE_BIND_POINT_GRAPHICS, pipeline);
		vkCmdDrawMeshTasksEXT(commands, taskGroupCount, 1, 1);
	}

	private static void plane(ByteBuffer target, int index, float x, float y, float z, float w) {
		int at = index * 16;
		target.putFloat(at, x).putFloat(at + 4, y).putFloat(at + 8, z).putFloat(at + 12, w);
	}

	@Override
	public void close() {
		vkDestroyPipeline(core.device, pipeline, null);
		vkDestroyPipelineLayout(core.device, layout, null);
		vkDestroyDescriptorSetLayout(core.device, descriptorLayout, null);
	}
}
