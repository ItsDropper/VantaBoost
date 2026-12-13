package dev.itsdropper.vantaboost.vulkan.mc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;


import java.nio.ByteBuffer;

import dev.itsdropper.vantaboost.vulkan.core.ShaderCompiler;
import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryUtil;

import static org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_ALL_GRAPHICS_BIT;
import static org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_TRANSFER_BIT;
import org.lwjgl.system.MemoryUtil;

class VkMeshShaderSourceTest {


    @Test
    void renderTargetBarrierUsesOnlyGraphicsAndTransferWriters() {
        assertEquals(VK_PIPELINE_STAGE_2_ALL_GRAPHICS_BIT | VK_PIPELINE_STAGE_2_TRANSFER_BIT,
                VkStream.RENDER_SOURCE_STAGES);
    }

    @Test
    void compactDrawAbiUsesSeparateRegionRecords() {
        assertEquals(16, VkMeshPipeline.DRAW_RECORD_BYTES);
        assertEquals(40, VkMeshPipeline.REGION_RECORD_BYTES);

        String task = VkMeshPipeline.taskShaderSource();
        assertTrue(task.contains("binding = 6, std430) readonly buffer DrawData"));
        assertTrue(task.contains("binding = 7, std430) readonly buffer RegionData"));
        assertTrue(task.contains("regionCommands[command.regionIndex]"));
    }

    @Test
    void compactingTaskShaderCompilesToSpirv() {
        try (ShaderCompiler compiler = new ShaderCompiler()) {
            ByteBuffer spirv = compiler.compileTask(VkMeshPipeline.taskShaderSource(), "vantaboost-terrain-task");
            try {
                assertTrue(spirv.remaining() > 0, "task shader should produce SPIR-V");
            } finally {
                MemoryUtil.memFree(spirv);
            }
        }
    }
}
