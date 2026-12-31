package dev.itsdropper.vantaboost.vulkan.mc;

import java.nio.ByteBuffer;
import java.nio.LongBuffer;

import com.mojang.blaze3d.pipeline.BlendFunction;
import com.mojang.blaze3d.pipeline.ColorTargetState;
import com.mojang.blaze3d.pipeline.DepthStencilState;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.platform.PolygonMode;
import dev.itsdropper.vantaboost.vulkan.core.ShaderCompiler;
import dev.itsdropper.vantaboost.vulkan.core.VkCore;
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
 * Each task workgroup validates up to 32 Sodium section draws in parallel. Sodium has already culled them on the CPU.
 * It emits a compact mesh-workgroup grid for surviving draws; each mesh workgroup expands at most 42 quads
 * into 168 unique vertices and 84 triangles. The indexed fallback remains available on devices without task/mesh shader support.
 * Shader-pack, shadow, non-compact vertex and unsupported-device paths remain on the conventional renderer.
 */
final class VkMeshPipeline implements AutoCloseable {

	static final int PUSH_BYTES = 4;
	static final int TASK_GROUP_SIZE = 32;
	static final int DRAW_RECORD_BYTES = 12;
	static final int REGION_RECORD_BYTES = 64;
	static final int REGION_GROUP_RECORD_BYTES = 12;
	static final int MAX_DRAWS_PER_REGION = 256;

	static int taskGroupCount(int drawCount) {
		return (drawCount + TASK_GROUP_SIZE - 1) / TASK_GROUP_SIZE;
	}
	static final int QUADS_PER_MESH = 42;
	static final int INDICES_PER_MESH = QUADS_PER_MESH * 6;

	static long meshWorkGroupCount(long indexCount) {
		return indexCount <= 0 ? 0 : (indexCount + INDICES_PER_MESH - 1) / INDICES_PER_MESH;
	}
	private final VkCore core;
	private final long descriptorLayout;
	private final long layout;
	private final long pipeline;

	static String taskShaderSource() {
		return MeshShaderSources.taskShaderSource();
	}

	static String meshShaderSource(String vertexSource, String block) {
		return MeshShaderSources.meshShaderSource(vertexSource, block);
	}

	static String fragmentShaderSource(String vertexSource, String fragmentSource, String block) {
		return MeshShaderSources.fragmentShaderSource(vertexSource, fragmentSource, block);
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
				bindings.get(1).binding(2).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(1)
						.stageFlags(VK_SHADER_STAGE_FRAGMENT_BIT);
				bindings.get(2).binding(3).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(1)
						.stageFlags(VK_SHADER_STAGE_MESH_BIT_EXT);
				bindings.get(3).binding(6).descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER).descriptorCount(1).stageFlags(taskMesh);
				bindings.get(4).binding(7).descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER).descriptorCount(1).stageFlags(taskMesh);
				bindings.get(5).binding(8).descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER).descriptorCount(1).stageFlags(VK_SHADER_STAGE_TASK_BIT_EXT);
				bindings.get(6).binding(9).descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER).descriptorCount(1).stageFlags(VK_SHADER_STAGE_MESH_BIT_EXT);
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
				DepthStencilState depthState = state.getDepthStencilState();
			if (depthState != null && (depthState.depthBiasConstant() != 0 || depthState.depthBiasScaleFactor() != 0)) {
					raster.depthBiasEnable(true).depthBiasConstantFactor(depthState.depthBiasConstant())
						.depthBiasSlopeFactor(depthState.depthBiasScaleFactor());
				}
				VkPipelineMultisampleStateCreateInfo multisample = VkPipelineMultisampleStateCreateInfo.calloc(stack).sType$Default()
					.rasterizationSamples(VK_SAMPLE_COUNT_1_BIT);
				boolean test = depthFormat != 0 && depthState != null;
				VkPipelineDepthStencilStateCreateInfo depth = VkPipelineDepthStencilStateCreateInfo.calloc(stack).sType$Default()
					.depthTestEnable(test).depthWriteEnable(test && depthState.writeDepth())
					.depthCompareOp(test ? VkFormats.compare(depthState.depthTest()) : VK_COMPARE_OP_ALWAYS);
				boolean logic = false;
			ColorTargetState colorTarget = state.getColorTargetState();
				VkPipelineColorBlendAttachmentState.Buffer attachment = VkPipelineColorBlendAttachmentState.calloc(1, stack);
				attachment.get(0).colorWriteMask((colorTarget.writeRed() && colorTarget.writeGreen() && colorTarget.writeBlue()
						? VK_COLOR_COMPONENT_R_BIT | VK_COLOR_COMPONENT_G_BIT | VK_COLOR_COMPONENT_B_BIT : 0)
						| (colorTarget.writeAlpha() ? VK_COLOR_COMPONENT_A_BIT : 0));
				if (!logic && colorTarget.blendFunction().isPresent()) {
					BlendFunction blend = colorTarget.blendFunction().get();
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
			long timesBuffer, long timesOffset, long timesRange,
			long drawBuffer, long drawOffset, long drawRange,
			long regionBuffer, long regionOffset, long regionRange,
			long regionGroupBuffer, long regionGroupOffset, long regionGroupRange,
			int taskGroupCount) {
		try (MemoryStack stack = stackPush()) {
			VkDescriptorBufferInfo.Buffer globals = VkDescriptorBufferInfo.calloc(1, stack);
			globals.get(0).buffer(globalsBuffer).offset(globalsOffset).range(globalsRange);
			VkDescriptorBufferInfo.Buffer times = VkDescriptorBufferInfo.calloc(1, stack);
			times.get(0).buffer(timesBuffer).offset(timesOffset).range(timesRange);
			VkDescriptorBufferInfo.Buffer draws = VkDescriptorBufferInfo.calloc(1, stack);
			draws.get(0).buffer(drawBuffer).offset(drawOffset).range(drawRange);
			VkDescriptorBufferInfo.Buffer regions = VkDescriptorBufferInfo.calloc(1, stack);
			regions.get(0).buffer(regionBuffer).offset(regionOffset).range(regionRange);
			VkDescriptorBufferInfo.Buffer regionGroups = VkDescriptorBufferInfo.calloc(1, stack);
			regionGroups.get(0).buffer(regionGroupBuffer).offset(regionGroupOffset).range(regionGroupRange);
			VkDescriptorImageInfo.Buffer images = VkDescriptorImageInfo.calloc(2, stack);
			images.get(0).sampler(blocks.sampler().handle).imageView(blocks.view().sampled).imageLayout(VK_IMAGE_LAYOUT_GENERAL);
			images.get(1).sampler(light.sampler().handle).imageView(light.view().sampled).imageLayout(VK_IMAGE_LAYOUT_GENERAL);
			VkWriteDescriptorSet.Buffer writes = VkWriteDescriptorSet.calloc(7, stack);
			writes.get(0).sType$Default().dstBinding(0).descriptorType(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER).descriptorCount(1).pBufferInfo(globals);
			images.position(0);
			writes.get(1).sType$Default().dstBinding(2).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(1).pImageInfo(images);
			images.position(1);
			writes.get(2).sType$Default().dstBinding(3).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(1).pImageInfo(images);
			writes.get(3).sType$Default().dstBinding(6).descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER).descriptorCount(1).pBufferInfo(draws);
			writes.get(4).sType$Default().dstBinding(7).descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER).descriptorCount(1).pBufferInfo(regions);
			writes.get(5).sType$Default().dstBinding(8).descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER).descriptorCount(1).pBufferInfo(regionGroups);
			writes.get(6).sType$Default().dstBinding(9).descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER).descriptorCount(1).pBufferInfo(times);
			vkCmdPushDescriptorSetKHR(commands, VK_PIPELINE_BIND_POINT_GRAPHICS, layout, 0, writes);

			if (taskGroupCount < 0 || (long) taskGroupCount * REGION_GROUP_RECORD_BYTES > regionGroupRange) {
				throw new IllegalArgumentException("Terrain task dispatch exceeds its region-group descriptor range");
			}
			ByteBuffer push = stack.calloc(PUSH_BYTES);
			vkCmdBindPipeline(commands, VK_PIPELINE_BIND_POINT_GRAPHICS, pipeline);
			int dispatchLimit = core.maxTaskWorkGroupDispatch;
			for (int firstGroup = 0; firstGroup < taskGroupCount; ) {
				int dispatchCount = Math.min(dispatchLimit, taskGroupCount - firstGroup);
				TerrainDiagnostics.recordMeshDispatch(firstGroup, dispatchCount, taskGroupCount,
						drawRange, regionRange, regionGroupRange);
				push.putInt(0, firstGroup);
				vkCmdPushConstants(commands, layout, VK_SHADER_STAGE_TASK_BIT_EXT | VK_SHADER_STAGE_MESH_BIT_EXT, 0, push);
				vkCmdDrawMeshTasksEXT(commands, dispatchCount, 1, 1);
				firstGroup += dispatchCount;
			}
		}
	}

	@Override
	public void close() {
		vkDestroyPipeline(core.device, pipeline, null);
		vkDestroyPipelineLayout(core.device, layout, null);
		vkDestroyDescriptorSetLayout(core.device, descriptorLayout, null);
	}
}
