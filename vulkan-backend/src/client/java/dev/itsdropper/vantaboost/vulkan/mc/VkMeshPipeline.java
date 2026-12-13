package dev.itsdropper.vantaboost.vulkan.mc;

import java.nio.ByteBuffer;
import java.nio.LongBuffer;

import dev.itsdropper.vantaboost.vulkan.core.ShaderCompiler;
import dev.itsdropper.vantaboost.vulkan.core.VkCore;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.*;

import static dev.itsdropper.vantaboost.vulkan.core.VkCore.check;
import static org.lwjgl.system.MemoryStack.stackPush;
import static org.lwjgl.vulkan.EXTMeshShader.*;
import static org.lwjgl.vulkan.VK13.*;

/**
 * A small dynamic-rendering mesh-shader pipeline.
 *
 * This is deliberately separate from Sodium's current vertex-buffer path: callers can only create it when
 * VK_EXT_mesh_shader is enabled. Devices without the extension continue using SodiumTerrain's ordinary pipeline.
 * Descriptor and push-constant layouts will be added with the GPU-resident chunk-data interface.
 */
public final class VkMeshPipeline implements AutoCloseable {

	private final VkCore core;
	private final long layout;
	private final long pipeline;

	public VkMeshPipeline(VkCore core, String taskSource, String meshSource, String fragmentSource,
			int colorFormat, int depthFormat, String name) {
		if (!core.meshShader) {
			throw new UnsupportedOperationException(core.deviceName + " does not support VK_EXT_mesh_shader");
		}
		if (taskSource != null && !core.taskShader) {
			throw new UnsupportedOperationException(core.deviceName + " does not support task shaders");
		}
		if (meshSource == null || fragmentSource == null || colorFormat == 0) {
			throw new IllegalArgumentException("A mesh shader, fragment shader and color format are required");
		}
		this.core = core;

		long task = 0;
		long mesh = 0;
		long fragment = 0;
		long createdLayout = 0;
		long createdPipeline = 0;
		try (ShaderCompiler compiler = new ShaderCompiler()) {
			if (taskSource != null) {
				task = createModule(compiler.compileTask(taskSource, name + ".task"), name + ".task");
			}
			mesh = createModule(compiler.compileMesh(meshSource, name + ".mesh"), name + ".mesh");
			fragment = createModule(compiler.compile(fragmentSource, false, name + ".frag"), name + ".frag");

			try (MemoryStack stack = stackPush()) {
				LongBuffer handle = stack.mallocLong(1);
				check(vkCreatePipelineLayout(core.device, VkPipelineLayoutCreateInfo.calloc(stack).sType$Default(), null, handle),
						"mesh pipeline layout " + name);
				createdLayout = handle.get(0);

				int stageCount = task == 0 ? 2 : 3;
				VkPipelineShaderStageCreateInfo.Buffer stages = VkPipelineShaderStageCreateInfo.calloc(stageCount, stack);
				ByteBuffer entry = stack.UTF8("main");
				int stage = 0;
				if (task != 0) {
					stages.get(stage++).sType$Default().stage(VK_SHADER_STAGE_TASK_BIT_EXT).module(task).pName(entry);
				}
				stages.get(stage++).sType$Default().stage(VK_SHADER_STAGE_MESH_BIT_EXT).module(mesh).pName(entry);
				stages.get(stage).sType$Default().stage(VK_SHADER_STAGE_FRAGMENT_BIT).module(fragment).pName(entry);

				VkPipelineViewportStateCreateInfo viewport = VkPipelineViewportStateCreateInfo.calloc(stack).sType$Default()
						.viewportCount(1).scissorCount(1);
				VkPipelineRasterizationStateCreateInfo raster = VkPipelineRasterizationStateCreateInfo.calloc(stack).sType$Default()
						.polygonMode(VK_POLYGON_MODE_FILL).cullMode(VK_CULL_MODE_NONE)
						.frontFace(VK_FRONT_FACE_CLOCKWISE).lineWidth(1f);
				VkPipelineMultisampleStateCreateInfo multisample = VkPipelineMultisampleStateCreateInfo.calloc(stack).sType$Default()
						.rasterizationSamples(VK_SAMPLE_COUNT_1_BIT);
				boolean hasDepth = depthFormat != 0;
				VkPipelineDepthStencilStateCreateInfo depth = VkPipelineDepthStencilStateCreateInfo.calloc(stack).sType$Default()
						.depthTestEnable(hasDepth).depthWriteEnable(hasDepth).depthCompareOp(VK_COMPARE_OP_LESS_OR_EQUAL);
				VkPipelineColorBlendAttachmentState.Buffer attachment = VkPipelineColorBlendAttachmentState.calloc(1, stack);
				attachment.get(0).colorWriteMask(VK_COLOR_COMPONENT_R_BIT | VK_COLOR_COMPONENT_G_BIT
						| VK_COLOR_COMPONENT_B_BIT | VK_COLOR_COMPONENT_A_BIT);
				VkPipelineColorBlendStateCreateInfo blend = VkPipelineColorBlendStateCreateInfo.calloc(stack).sType$Default()
						.pAttachments(attachment);
			VkPipelineDynamicStateCreateInfo dynamic = VkPipelineDynamicStateCreateInfo.calloc(stack).sType$Default()
						.pDynamicStates(stack.ints(VK_DYNAMIC_STATE_VIEWPORT, VK_DYNAMIC_STATE_SCISSOR));
			VkPipelineRenderingCreateInfo rendering = VkPipelineRenderingCreateInfo.calloc(stack).sType$Default()
						.colorAttachmentCount(1).pColorAttachmentFormats(stack.ints(colorFormat))
						.depthAttachmentFormat(depthFormat);

				VkGraphicsPipelineCreateInfo.Buffer info = VkGraphicsPipelineCreateInfo.calloc(1, stack);
				info.get(0).sType$Default().pNext(rendering.address()).pStages(stages)
						.pViewportState(viewport).pRasterizationState(raster).pMultisampleState(multisample)
						.pDepthStencilState(depth).pColorBlendState(blend).pDynamicState(dynamic).layout(createdLayout);
				check(vkCreateGraphicsPipelines(core.device, 0, info, null, handle), "mesh graphics pipeline " + name);
				createdPipeline = handle.get(0);
			}
		} catch (RuntimeException e) {
			if (createdPipeline != 0) vkDestroyPipeline(core.device, createdPipeline, null);
			if (createdLayout != 0) vkDestroyPipelineLayout(core.device, createdLayout, null);
			throw e;
		} finally {
			if (task != 0) vkDestroyShaderModule(core.device, task, null);
			if (mesh != 0) vkDestroyShaderModule(core.device, mesh, null);
			if (fragment != 0) vkDestroyShaderModule(core.device, fragment, null);
		}
		layout = createdLayout;
		pipeline = createdPipeline;
	}

	private long createModule(ByteBuffer code, String name) {
		try (MemoryStack stack = stackPush()) {
			LongBuffer handle = stack.mallocLong(1);
			check(vkCreateShaderModule(core.device, VkShaderModuleCreateInfo.calloc(stack).sType$Default().pCode(code), null, handle),
					"shader module " + name);
			return handle.get(0);
		} finally {
			MemoryUtil.memFree(code);
		}
	}

	/** Binds this pipeline and emits mesh workgroups. Call while the matching dynamic render pass is active. */
	public void draw(VkCommandBuffer commandBuffer, int groupsX, int groupsY, int groupsZ) {
		if (groupsX <= 0 || groupsY <= 0 || groupsZ <= 0) {
			throw new IllegalArgumentException("Mesh workgroup counts must be positive");
		}
		vkCmdBindPipeline(commandBuffer, VK_PIPELINE_BIND_POINT_GRAPHICS, pipeline);
		vkCmdDrawMeshTasksEXT(commandBuffer, groupsX, groupsY, groupsZ);
	}

	@Override
	public void close() {
		vkDestroyPipeline(core.device, pipeline, null);
		vkDestroyPipelineLayout(core.device, layout, null);
	}
}
