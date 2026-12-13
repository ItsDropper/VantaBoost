package dev.itsdropper.vantaboost.vulkan.mc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;


import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

import dev.itsdropper.vantaboost.vulkan.core.ShaderCompiler;
import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryUtil;

import static org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_ALL_GRAPHICS_BIT;
import static org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_ALL_TRANSFER_BIT;
class VkMeshShaderSourceTest {


    @Test
    void renderTargetBarrierUsesOnlyGraphicsAndTransferWriters() {
        assertEquals(VK_PIPELINE_STAGE_2_ALL_GRAPHICS_BIT | VK_PIPELINE_STAGE_2_ALL_TRANSFER_BIT,
                VkStream.RENDER_SOURCE_STAGES);
    }

    @Test
    void compactDrawAbiUsesSeparateRegionRecords() {
        assertEquals(12, VkMeshPipeline.DRAW_RECORD_BYTES);
        assertEquals(40, VkMeshPipeline.REGION_RECORD_BYTES);
        assertEquals(16, VkMeshPipeline.REGION_GROUP_RECORD_BYTES);

        String task = VkMeshPipeline.taskShaderSource();
        assertTrue(task.contains("binding = 6, std430) readonly buffer DrawData"));
        assertTrue(task.contains("binding = 7, std430) readonly buffer RegionData"));
        assertTrue(task.contains("binding = 8, std430) readonly buffer RegionGroupData"));
        assertTrue(task.contains("regionGroups[gl_WorkGroupID.x]"));
        assertTrue(task.contains("veloPayload.regionIndex = veloRegionIndex"));
        assertTrue(task.contains("binding = 8, std430) readonly buffer RegionBatchData"));
        assertTrue(task.contains("regionBatchCommands[firstCommand.regionIndex]"));
        assertTrue(task.contains("veloRegionVisible"));
        assertTrue(task.contains("regionUpper = vec3(firstRegion.regionX + 130.0, firstRegion.regionY + 66.0, firstRegion.regionZ + 130.0)"));
        assertTrue(task.contains("lane < veloDrawCount"));

        assertTrue(task.contains("regionCommands[command.regionIndex]"));
    }

    @Test
    void regionDrawsExpandIntoOnlyRequiredTaskGroups() {
        assertEquals(0, SodiumTerrain.taskGroupCount(0));
        assertEquals(1, SodiumTerrain.taskGroupCount(1));
        assertEquals(1, SodiumTerrain.taskGroupCount(32));
        assertEquals(2, SodiumTerrain.taskGroupCount(33));
        assertEquals(3, SodiumTerrain.taskGroupCount(65));
    }

    @Test
    void regionMetadataIdsAreNotReusedUntilRetired() {
        TerrainRegionRegistry registry = new TerrainRegionRegistry();
        List<Integer> retired = new ArrayList<>();
        TerrainRegionRegistry.Entry first = registry.upsert(null, 0, 0, 0,
                1, 0, 64, 101, 2, 0, 32, 202, 3, 0, 16, 303, retired::add);
        TerrainRegionRegistry.Entry unchanged = registry.upsert(null, 0, 0, 0,
                1, 0, 64, 101, 2, 0, 32, 202, 3, 0, 16, 303, retired::add);
        assertEquals(first.id, unchanged.id);

        TerrainRegionRegistry.Entry changed = registry.upsert(null, 16, 0, 0,
                1, 0, 64, 101, 2, 0, 32, 202, 3, 0, 16, 303, retired::add);
        assertTrue(changed.id != first.id);
        assertEquals(List.of(first.id), retired);

        registry.release(first.id);
        TerrainRegionRegistry.Entry reused = registry.upsert(null, 32, 0, 0,
                1, 0, 64, 101, 2, 0, 32, 202, 3, 0, 16, 303, retired::add);
        assertEquals(first.id, reused.id);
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
