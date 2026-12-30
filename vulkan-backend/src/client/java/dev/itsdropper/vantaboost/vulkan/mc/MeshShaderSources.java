package dev.itsdropper.vantaboost.vulkan.mc;

import java.util.regex.Pattern;

/**
 * GLSL for the task/mesh terrain path, derived from Sodium's terrain shaders.
 * No Minecraft or LWJGL types here, so the sources can be compiled and rendered outside the game.
 */
final class MeshShaderSources {

	private static final Pattern LOOSE = Pattern.compile(
			"(?m)^[ \\t]*uniform[ \\t]+(float|int|uint|bool|vec2|vec3|vec4|ivec2|ivec3|ivec4|mat3|mat4)[ \\t]+(\\w+)[ \\t]*;[^\\n]*$");

	/** Sodium's own varyings. Their locations are fixed and shared by the mesh and fragment stages. */
	private static final java.util.Map<String, Integer> SODIUM_VARYINGS = java.util.Map.of(
			"v_Color", 0, "v_TexCoord", 1, "v_FragDistance", 2, "fadeFactor", 3, "v_Material", 4);

	/** A scalar or vector vertex output. Other mods patch extra ones into Sodium's terrain shader. */
	private static final Pattern VERTEX_OUTPUT = Pattern.compile(
			"(?m)^[ \\t]*(?:layout[ \\t]*\\([^)]*\\)[ \\t]*)?((?:(?:flat|smooth|noperspective|centroid|sample)[ \\t]+)*)"
					+ "out[ \\t]+(float|int|uint|vec[234]|ivec[234]|uvec[234])[ \\t]+(\\w+)[ \\t]*;");

	/** Locations for the vertex outputs Sodium does not declare itself, numbered after Sodium's. */
	private static java.util.Map<String, Integer> extraVaryings(String vertexSource) {
		java.util.Map<String, Integer> extras = new java.util.LinkedHashMap<>();
		java.util.regex.Matcher output = VERTEX_OUTPUT.matcher(vertexSource);
		while (output.find()) {
			String name = output.group(3);
			if (!SODIUM_VARYINGS.containsKey(name)) extras.putIfAbsent(name, SODIUM_VARYINGS.size() + extras.size());
		}
		return extras;
	}

	/**
	 * Turns each extra output into an ordinary global, so the vertex code stays as written, plus a per-vertex array
	 * that {@code veloEmitExtras} copies it into. The define keeps the copy under the same #if as the declaration.
	 */
	private static String arrayExtraOutputs(String source, java.util.Map<String, Integer> extras) {
		java.util.regex.Matcher output = VERTEX_OUTPUT.matcher(source);
		StringBuilder result = new StringBuilder();
		while (output.find()) {
			String name = output.group(3);
			Integer location = extras.get(name);
			if (location == null) continue;
			String type = output.group(2);
			String replacement = "#define VELO_HAS_" + name + "\n" + type + " " + name + ";\n"
					+ "layout(location = " + location + ") " + output.group(1) + "out " + type + " velo_" + name + "[];";
			output.appendReplacement(result, java.util.regex.Matcher.quoteReplacement(replacement));
		}
		output.appendTail(result);
		result.append("\nvoid veloEmitExtras(uint outputIndex) {\n");
		for (String name : extras.keySet()) {
			result.append("#ifdef VELO_HAS_").append(name).append("\n\tvelo_").append(name)
					.append("[outputIndex] = ").append(name).append(";\n#endif\n");
		}
		return result.append("}\n").toString();
	}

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
				uint64_t vertexSize;
				uint64_t indexSize;
				uint64_t chunkSize;
			};
			struct RegionGroupCommand { uint regionIndex; uint firstDrawAndCount; int currentTime; };
			layout(set = 0, binding = 6, std430) readonly buffer DrawData { DrawCommand drawCommands[]; };
			layout(set = 0, binding = 7, std430) readonly buffer RegionData { RegionCommand regionCommands[]; };
			layout(set = 0, binding = 8, std430) readonly buffer RegionGroupData { RegionGroupCommand regionGroups[]; };
			layout(buffer_reference, std430, buffer_reference_align = 4) readonly buffer VertexData { uint vertexWords[]; };
			layout(buffer_reference, std430, buffer_reference_align = 4) readonly buffer IndexData { uint indexWords[]; };
			layout(push_constant) uniform VeloPush { uint taskGroupBase; } veloPush;
			struct VeloTaskPayload {
				uint drawIndices[32];
				uint meshGroupOffsets[33];
				uint visibleCount;
				uint regionIndex;
				int currentTime;
			};
			taskPayloadSharedEXT VeloTaskPayload veloPayload;
			shared uint veloMeshGroupCounts[32];
			shared uint veloTotalMeshGroups;
			shared uint veloRegionVisible;
			shared uint veloRegionIndex;
			shared uint veloFirstDraw;
			shared uint veloDrawCount;
			shared int veloCurrentTime;
			void main() {
				uint lane = gl_LocalInvocationIndex;
				if (lane == 0u) {
					RegionGroupCommand group = regionGroups[gl_WorkGroupID.x + veloPush.taskGroupBase];
					veloRegionIndex = group.regionIndex;
					veloFirstDraw = group.firstDrawAndCount & ~31u;
					veloDrawCount = (group.firstDrawAndCount & 31u) + 1u;
					veloCurrentTime = group.currentTime;
					veloRegionVisible = veloRegionIndex < uint(regionCommands.length()) ? 1u : 0u;
				}
				barrier();

				uint drawIndex = veloFirstDraw + lane;
				bool visible = veloRegionVisible != 0u && lane < veloDrawCount;
				DrawCommand command;
				RegionCommand region;
				if (visible) visible = drawIndex < uint(drawCommands.length());
				if (visible) {
					command = drawCommands[drawIndex];
					region = regionCommands[veloRegionIndex];
					uint64_t indexEnd = uint64_t(command.firstIndex) + uint64_t(command.indexCount);
					visible = command.indexCount >= 6u && (command.indexCount % 6u) == 0u
							&& region.vertexAddress != 0ul && region.indexAddress != 0ul && region.chunkAddress != 0ul
							&& region.vertexSize >= 20ul && region.indexSize >= 4ul && region.chunkSize >= 1024ul
							&& (region.chunkAddress & 15ul) == 0ul
							&& (region.vertexAddress & 3ul) == 0ul && (region.indexAddress & 3ul) == 0ul
							&& indexEnd <= region.indexSize / 4ul;
				}
				veloMeshGroupCounts[lane] = visible ? (command.indexCount + 251u) / 252u : 0u;
				barrier();

				// One lane compacts in draw order. Handing out slots with atomics would reorder
				// draws, which breaks translucent sorting and depth ties.
				if (lane == 0u) {
					uint visibleCount = 0u;
					uint totalMeshGroups = 0u;
					for (uint i = 0u; i < veloDrawCount; i++) {
						if (veloMeshGroupCounts[i] == 0u) continue;
						veloPayload.drawIndices[visibleCount] = veloFirstDraw + i;
						veloPayload.meshGroupOffsets[visibleCount] = totalMeshGroups;
						totalMeshGroups += veloMeshGroupCounts[i];
						visibleCount++;
					}
					veloPayload.meshGroupOffsets[visibleCount] = totalMeshGroups;
					veloPayload.visibleCount = visibleCount;
					veloPayload.regionIndex = veloRegionIndex;
					veloPayload.currentTime = veloCurrentTime;
					veloTotalMeshGroups = totalMeshGroups;
				}
				barrier();

				// Exactly as many mesh workgroups as the visible draws need.
				EmitMeshTasksEXT(veloTotalMeshGroups, 1u, 1u);
			}
			""";
	}
	static String meshShaderSource(String vertexSource, String block) {
		ChunkReference chunk = addressChunkData(vertexSource);
		if (chunk == null) return null;
		String meshBlock = block.replace(
				"layout(push_constant) uniform VeloPush { vec3 u_RegionOffset; int u_CurrentTime; };",
				"layout(push_constant) uniform VeloPush { uint taskGroupBase; } veloPush;");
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
		// OpenGL clip depth (-w..w) to Vulkan's (0..w), as ShaderTranslator does for the indexed path.
		source = source.replaceAll("\\bgl_Position\\s*=\\s*([^;]+);", "vec4 veloClip = $1; veloClip.z = (veloClip.z + veloClip.w) * 0.5; "
				+ "gl_MeshVerticesEXT[outputIndex].gl_Position = veloClip;");
		source = source.replace("_vert_init();", decode + "\n\t_vert_init();")
				.replace("v_Color =", "v_Color[outputIndex] =")
				.replace("v_TexCoord =", "v_TexCoord[outputIndex] =")
				.replace("v_FragDistance =", "v_FragDistance[outputIndex] =")
				.replace("fadeFactor =", "fadeFactor[outputIndex] =")
				.replace("v_Material =", "v_Material[outputIndex] =");
		source = arrayExtraOutputs(source, extraVaryings(vertexSource));
		String declarations = """
			#version 460
			#extension GL_EXT_mesh_shader : require
			#extension GL_EXT_buffer_reference : require
			#extension GL_EXT_shader_explicit_arithmetic_types_int64 : require
			layout(local_size_x = 32) in;
			layout(triangles, max_vertices = 168, max_primitives = 84) out;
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
				uint64_t vertexSize;
				uint64_t indexSize;
				uint64_t chunkSize;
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
			shared uint veloInvalidDraw;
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
				if (firstIndex >= draw.indexCount || drawRegion.vertexAddress == 0ul || drawRegion.indexAddress == 0ul
						|| drawRegion.chunkAddress == 0ul || drawRegion.chunkSize < 1024ul || (drawRegion.chunkAddress & 15ul) != 0ul) {
					SetMeshOutputsEXT(0u, 0u);
					return;
				}
				uint segmentIndexCount = min(252u, draw.indexCount - firstIndex);
				if (segmentIndexCount < 6u || (segmentIndexCount % 6u) != 0u
						|| uint64_t(draw.firstIndex) + uint64_t(firstIndex) + uint64_t(segmentIndexCount) > drawRegion.indexSize / 4ul) {
					SetMeshOutputsEXT(0u, 0u);
					return;
				}
				uint quadCount = segmentIndexCount / 6u;
				uint vertexCount = quadCount * 4u;
				uint primitiveCount = quadCount * 2u;
				VertexData vertices = VertexData(drawRegion.vertexAddress);
				IndexData indices = IndexData(drawRegion.indexAddress);
				ChunkDataRef chunkData = ChunkDataRef(drawRegion.chunkAddress);

				// Validate source indices before fetching any vertex. One invalid quad
				// rejects this workgroup rather than reading outside a Sodium allocation.
				if (gl_LocalInvocationIndex == 0u) veloInvalidDraw = 0u;
				barrier();
				for (uint quad = gl_LocalInvocationIndex; quad < quadCount; quad += gl_WorkGroupSize.x) {
					uint indexBase = draw.firstIndex + firstIndex + quad * 6u;
					uint i0 = indices.indexWords[indexBase + 0u];
					uint i1 = indices.indexWords[indexBase + 1u];
					uint i2 = indices.indexWords[indexBase + 2u];
					uint i3 = indices.indexWords[indexBase + 3u];
					uint i4 = indices.indexWords[indexBase + 4u];
					uint i5 = indices.indexWords[indexBase + 5u];
					int64_t v0 = int64_t(i0) + int64_t(draw.vertexOffset);
					int64_t v1 = int64_t(i1) + int64_t(draw.vertexOffset);
					int64_t v2 = int64_t(i2) + int64_t(draw.vertexOffset);
					int64_t v3 = int64_t(i4) + int64_t(draw.vertexOffset);
					int64_t vertexLimit = int64_t(drawRegion.vertexSize / 20ul);
					bool validQuad = i3 == i2 && i5 == i0
							&& v0 >= 0l && v0 < vertexLimit
							&& v1 >= 0l && v1 < vertexLimit
							&& v2 >= 0l && v2 < vertexLimit
							&& v3 >= 0l && v3 < vertexLimit;
					if (!validQuad) atomicOr(veloInvalidDraw, 1u);
				}
				barrier();
				if (veloInvalidDraw != 0u) {
					SetMeshOutputsEXT(0u, 0u);
					return;
				}
				SetMeshOutputsEXT(vertexCount, primitiveCount);
				barrier();
				for (uint quad = gl_LocalInvocationIndex; quad < quadCount; quad += gl_WorkGroupSize.x) {
					uint indexBase = draw.firstIndex + firstIndex + quad * 6u;
					uint i0 = indices.indexWords[indexBase + 0u];
					uint i1 = indices.indexWords[indexBase + 1u];
					uint i2 = indices.indexWords[indexBase + 2u];
					uint i3 = indices.indexWords[indexBase + 4u];
					uint vertexBase = quad * 4u;
					processVertex(uint(int(i0) + draw.vertexOffset), vertexBase + 0u, draw, drawRegion, vertices, chunkData);
					veloEmitExtras(vertexBase + 0u);
					processVertex(uint(int(i1) + draw.vertexOffset), vertexBase + 1u, draw, drawRegion, vertices, chunkData);
					veloEmitExtras(vertexBase + 1u);
					processVertex(uint(int(i2) + draw.vertexOffset), vertexBase + 2u, draw, drawRegion, vertices, chunkData);
					veloEmitExtras(vertexBase + 2u);
					processVertex(uint(int(i3) + draw.vertexOffset), vertexBase + 3u, draw, drawRegion, vertices, chunkData);
					veloEmitExtras(vertexBase + 3u);
					gl_PrimitiveTriangleIndicesEXT[quad * 2u + 0u] =
							uvec3(vertexBase + 0u, vertexBase + 1u, vertexBase + 2u);
					gl_PrimitiveTriangleIndicesEXT[quad * 2u + 1u] =
							uvec3(vertexBase + 2u, vertexBase + 3u, vertexBase + 0u);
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
	static String fragmentShaderSource(String vertexSource, String fragmentSource, String block) {
		// Sodium sources are desktop-GLSL. Strip every inherited version directive,
		// including directives retained from imported snippets, then use Vulkan GLSL 460.
		String source = Pattern.compile("(?m)^[ \\t]*#version[^\\r\\n]*(?:\\r?\\n|$)")
				.matcher(declare(fragmentSource, block)).replaceAll("")
				.replace("layout(push_constant) uniform VeloPush { vec3 u_RegionOffset; int u_CurrentTime; };", "");
		source = "#version 460\n#define sampler velo_sampler\n" + source;

		// Vulkan SPIR-V requires explicit locations on every user interface variable.
		// Assign Sodium's stable varyings by name and number fragment outputs by declaration order.
		java.util.Map<String, Integer> knownInputs = new java.util.HashMap<>(SODIUM_VARYINGS);
		knownInputs.putAll(extraVaryings(vertexSource));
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
}
