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

	private static final int PUSH_BYTES = 112;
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
			layout(local_size_x = 32) in;
			struct DrawCommand { uint indexCount; uint instanceCount; uint firstIndex; int vertexOffset; uint firstInstance; };
			layout(set = 0, binding = 4, std430) readonly buffer VertexData { uint vertexWords[]; };
			layout(set = 0, binding = 5, std430) readonly buffer IndexData { uint indexWords[]; };
			layout(set = 0, binding = 6, std430) readonly buffer DrawData { DrawCommand drawCommands[]; };
			layout(push_constant) uniform VeloPush {
				vec4 cullPlanes[6];
				vec3 u_RegionOffset;
				int u_CurrentTime;
			};
			taskPayloadSharedEXT uint veloDrawIndices[32];
			shared uint veloMaxMeshGroups;
			void main() {
				uint lane = gl_LocalInvocationIndex;
				uint drawIndex = gl_WorkGroupID.x * 32u + lane;
				if (lane == 0u) veloMaxMeshGroups = 0u;
				bool visible = drawIndex < uint(drawCommands.length());
				DrawCommand command;
				if (visible) {
					command = drawCommands[drawIndex];
					visible = command.indexCount >= 3u;
				}
				if (visible) {
					uint firstVertex = uint(int(indexWords[command.firstIndex]) + command.vertexOffset);
					uint sectionData = vertexWords[firstVertex * 5u + 4u];
					uint section = (sectionData >> 24u) & 255u;
					uvec3 relativeSection = (uvec3(section) >> uvec3(5u, 0u, 2u)) & uvec3(7u, 3u, 7u);
					vec3 lower = u_RegionOffset + vec3(relativeSection) * 16.0 - vec3(2.0);
					vec3 upper = lower + vec3(20.0);
					for (int i = 0; i < 6; i++) {
						vec3 positive = mix(lower, upper, greaterThanEqual(cullPlanes[i].xyz, vec3(0.0)));
						if (dot(cullPlanes[i].xyz, positive) + cullPlanes[i].w < 0.0) {
							visible = false;
							break;
						}
					}
				}
				uint meshGroups = visible ? (command.indexCount + 251u) / 252u : 0u;
				veloDrawIndices[lane] = visible ? drawIndex : 0xffffffffu;
				if (meshGroups > 0u) atomicMax(veloMaxMeshGroups, meshGroups);
				barrier();
				EmitMeshTasksEXT(32u * veloMaxMeshGroups, 1u, 1u);
			}
			""";
	}

	static String meshShaderSource(String vertexSource, String block) {
		String meshBlock = block.replace(
				"layout(push_constant) uniform VeloPush { vec3 u_RegionOffset; int u_CurrentTime; };",
				"layout(push_constant) uniform VeloPush { vec4 cullPlanes[6]; vec3 u_RegionOffset; int u_CurrentTime; };");
		String source = declare(vertexSource, meshBlock)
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
				.replace("layout(std140) uniform ChunkData", "layout(set = 0, binding = 1, std140) uniform ChunkData")
				.replace("layout(std140) uniform VeloTerrain", "layout(set = 0, binding = 0, std140) uniform VeloTerrain")
				.replace("void main() {", "void processVertex(uint vertexIndex, uint outputIndex) {");
		String decode = """
			uint wordOffset = vertexIndex * 5u;
			a_Position = uvec2(vertexWords[wordOffset], vertexWords[wordOffset + 1u]);
			a_Color = unpackUnorm4x8(vertexWords[wordOffset + 2u]);
			uint textureWord = vertexWords[wordOffset + 3u];
			a_TexCoord = uvec2(textureWord & 65535u, textureWord >> 16u);
			uint lightWord = vertexWords[wordOffset + 4u];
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
			layout(local_size_x = 32) in;
			layout(triangles, max_vertices = 252, max_primitives = 84) out;
			struct DrawCommand { uint indexCount; uint instanceCount; uint firstIndex; int vertexOffset; uint firstInstance; };
			layout(set = 0, binding = 4, std430) readonly buffer VertexData { uint vertexWords[]; };
			layout(set = 0, binding = 5, std430) readonly buffer IndexData { uint indexWords[]; };
			layout(set = 0, binding = 6, std430) readonly buffer DrawData { DrawCommand drawCommands[]; };
			taskPayloadSharedEXT uint veloDrawIndices[32];
			""";
		String main = """
			void main() {
				uint drawSlot = gl_WorkGroupID.x & 31u;
				uint segment = gl_WorkGroupID.x >> 5u;
				uint drawIndex = veloDrawIndices[drawSlot];
				if (drawIndex == 0xffffffffu) {
					SetMeshOutputsEXT(0u, 0u);
					return;
				}
				DrawCommand command = drawCommands[drawIndex];
				uint firstIndex = segment * 252u;
				if (firstIndex >= command.indexCount) {
					SetMeshOutputsEXT(0u, 0u);
					return;
				}
				uint vertexCount = min(252u, command.indexCount - firstIndex);
				vertexCount -= vertexCount % 3u;
				uint primitiveCount = vertexCount / 3u;
				SetMeshOutputsEXT(vertexCount, primitiveCount);
				barrier();
				for (uint i = gl_LocalInvocationIndex; i < vertexCount; i += gl_WorkGroupSize.x) {
					uint index = indexWords[command.firstIndex + firstIndex + i];
					uint vertexIndex = uint(int(index) + command.vertexOffset);
					processVertex(vertexIndex, i);
				}
				for (uint primitive = gl_LocalInvocationIndex; primitive < primitiveCount; primitive += gl_WorkGroupSize.x) {
					gl_PrimitiveTriangleIndicesEXT[primitive] =
							uvec3(primitive * 3u, primitive * 3u + 1u, primitive * 3u + 2u);
				}
			}
			""";
		return declarations + source + "\n" + main;
	}

	static String fragmentShaderSource(String fragmentSource, String block) {
		return declare(fragmentSource, block)
				.replaceFirst("(?m)^#version[^\\r\\n]*\\R?", "#version 460\\n")
				.replace("in vec4 v_Color;", "layout(location = 0) in vec4 v_Color;")
				.replace("in vec2 v_TexCoord;", "layout(location = 1) in vec2 v_TexCoord;")
				.replace("in vec2 v_FragDistance;", "layout(location = 2) in vec2 v_FragDistance;")
				.replace("in float fadeFactor;", "layout(location = 3) in float fadeFactor;")
				.replace("flat in uint v_Material;", "layout(location = 4) flat in uint v_Material;")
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
				VkDescriptorSetLayoutBinding.Buffer bindings = VkDescriptorSetLayoutBinding.calloc(7, stack);
				int taskMesh = VK_SHADER_STAGE_TASK_BIT_EXT | VK_SHADER_STAGE_MESH_BIT_EXT;
				bindings.get(0).binding(0).descriptorType(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER).descriptorCount(1)
						.stageFlags(VK_SHADER_STAGE_MESH_BIT_EXT | VK_SHADER_STAGE_FRAGMENT_BIT);
				bindings.get(1).binding(1).descriptorType(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER).descriptorCount(1)
						.stageFlags(VK_SHADER_STAGE_MESH_BIT_EXT);
				bindings.get(2).binding(2).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(1)
						.stageFlags(VK_SHADER_STAGE_FRAGMENT_BIT);
				bindings.get(3).binding(3).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(1)
						.stageFlags(VK_SHADER_STAGE_MESH_BIT_EXT);
				for (int i = 4; i < 7; i++) {
					bindings.get(i).binding(i).descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER).descriptorCount(1).stageFlags(taskMesh);
				}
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
			long chunkBuffer, long chunkOffset, long chunkRange,
			VkRenderPassImpl.Texture blocks, VkRenderPassImpl.Texture light,
			long vertexBuffer, long vertexOffset, long vertexRange,
			long indexBuffer, long indexOffset, long indexRange,
			long drawBuffer, long drawOffset, long drawRange,
			Matrix4fc projection, Matrix4fc modelView, float regionX, float regionY, float regionZ, int currentTime,
			int drawCount) {
		try (MemoryStack stack = stackPush()) {
			VkDescriptorBufferInfo.Buffer[] buffers = new VkDescriptorBufferInfo.Buffer[5];
			long[] handles = {globalsBuffer, chunkBuffer, vertexBuffer, indexBuffer, drawBuffer};
			long[] offsets = {globalsOffset, chunkOffset, vertexOffset, indexOffset, drawOffset};
			long[] ranges = {globalsRange, chunkRange, vertexRange, indexRange, drawRange};
			for (int i = 0; i < buffers.length; i++) {
				buffers[i] = VkDescriptorBufferInfo.calloc(1, stack);
				buffers[i].get(0).buffer(handles[i]).offset(offsets[i]).range(ranges[i]);
			}
			VkDescriptorImageInfo.Buffer[] images = new VkDescriptorImageInfo.Buffer[2];
			images[0] = VkDescriptorImageInfo.calloc(1, stack);
			images[0].get(0).sampler(blocks.sampler().handle).imageView(blocks.view().sampled).imageLayout(VK_IMAGE_LAYOUT_GENERAL);
			images[1] = VkDescriptorImageInfo.calloc(1, stack);
			images[1].get(0).sampler(light.sampler().handle).imageView(light.view().sampled).imageLayout(VK_IMAGE_LAYOUT_GENERAL);
			VkWriteDescriptorSet.Buffer writes = VkWriteDescriptorSet.calloc(7, stack);
			writes.get(0).sType$Default().dstBinding(0).descriptorType(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER).descriptorCount(1).pBufferInfo(buffers[0]);
			writes.get(1).sType$Default().dstBinding(1).descriptorType(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER).descriptorCount(1).pBufferInfo(buffers[1]);
			writes.get(2).sType$Default().dstBinding(2).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(1).pImageInfo(images[0]);
			writes.get(3).sType$Default().dstBinding(3).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(1).pImageInfo(images[1]);
			for (int i = 4; i < 7; i++) {
				writes.get(i).sType$Default().dstBinding(i).descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER).descriptorCount(1)
						.pBufferInfo(buffers[i - 2]);
			}
			vkCmdPushDescriptorSetKHR(commands, VK_PIPELINE_BIND_POINT_GRAPHICS, layout, 0, writes);

			clip.set(projection).mul(modelView);
			ByteBuffer push = stack.calloc(PUSH_BYTES).order(ByteOrder.nativeOrder());
			plane(push, 0, clip.m03() + clip.m00(), clip.m13() + clip.m10(), clip.m23() + clip.m20(), clip.m33() + clip.m30());
			plane(push, 1, clip.m03() - clip.m00(), clip.m13() - clip.m10(), clip.m23() - clip.m20(), clip.m33() - clip.m30());
			plane(push, 2, clip.m03() + clip.m01(), clip.m13() + clip.m11(), clip.m23() + clip.m21(), clip.m33() + clip.m31());
			plane(push, 3, clip.m03() - clip.m01(), clip.m13() - clip.m11(), clip.m23() - clip.m21(), clip.m33() - clip.m31());
			plane(push, 4, clip.m02(), clip.m12(), clip.m22(), clip.m32());
			plane(push, 5, clip.m03() - clip.m02(), clip.m13() - clip.m12(), clip.m23() - clip.m22(), clip.m33() - clip.m32());
			push.putFloat(96, regionX).putFloat(100, regionY).putFloat(104, regionZ).putInt(108, currentTime);
			vkCmdPushConstants(commands, layout, VK_SHADER_STAGE_TASK_BIT_EXT | VK_SHADER_STAGE_MESH_BIT_EXT, 0, push);
		}
		vkCmdBindPipeline(commands, VK_PIPELINE_BIND_POINT_GRAPHICS, pipeline);
		vkCmdDrawMeshTasksEXT(commands, (drawCount + 31) / 32, 1, 1);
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
