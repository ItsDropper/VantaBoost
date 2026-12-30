package dev.itsdropper.vantaboost.vulkan.mc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;


import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

import dev.itsdropper.vantaboost.vulkan.core.ShaderCompiler;
import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryUtil;

import static org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_ALL_GRAPHICS_BIT;
import static org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_ALL_TRANSFER_BIT;
class VkMeshShaderSourceTest {

    @Test
    void experimentalMeshTerrainRequiresNewExplicitOptIn() {
        Properties legacyForcedConfig = new Properties();
        legacyForcedConfig.setProperty("gpuMeshPath", "true");
        legacyForcedConfig.setProperty("gpuMeshPathExperimental", "true");
        assertTrue(!VantaBoostSettings.readGpuMeshPath(legacyForcedConfig),
                "legacy forced-enable configs must not reactivate the old mesh path");

        Properties optedInConfig = new Properties();
        optedInConfig.setProperty("gpuMeshPathQuadExpansion", "true");
        assertTrue(VantaBoostSettings.readGpuMeshPath(optedInConfig));

        assertTrue(!VantaBoostSettings.readGpuMeshPath(new Properties()),
                "the known-good indexed terrain path must remain the default");
    }


    @Test
    void renderTargetBarrierUsesOnlyGraphicsAndTransferWriters() {
        assertEquals(VK_PIPELINE_STAGE_2_ALL_GRAPHICS_BIT | VK_PIPELINE_STAGE_2_ALL_TRANSFER_BIT,
                VkStream.RENDER_SOURCE_STAGES);
    }

    @Test
    void compactDrawAbiUsesSeparateRegionRecords() {
        assertEquals(12, VkMeshPipeline.DRAW_RECORD_BYTES);
        assertEquals(64, VkMeshPipeline.REGION_RECORD_BYTES);
        assertEquals(12, VkMeshPipeline.REGION_GROUP_RECORD_BYTES);
        assertEquals(256, VkMeshPipeline.MAX_DRAWS_PER_REGION);

        String task = VkMeshPipeline.taskShaderSource();
        assertTrue(task.contains("binding = 6, std430) readonly buffer DrawData"));
        assertTrue(task.contains("binding = 7, std430) readonly buffer RegionData"));
        assertTrue(task.contains("binding = 8, std430) readonly buffer RegionGroupData"));
        assertTrue(task.contains("regionGroups[gl_WorkGroupID.x + veloPush.taskGroupBase]"));
        assertTrue(task.contains("veloPayload.regionIndex = veloRegionIndex"));
        assertTrue(task.contains("veloRegionVisible"));
        assertTrue(task.contains("region.vertexSize >= 20ul"));
        assertTrue(task.contains("region.indexSize >= 4ul"));
        assertTrue(task.contains("region.chunkSize >= 1024ul"));
        assertTrue(task.contains("(region.chunkAddress & 15ul) == 0ul"));
        assertTrue(task.contains("indexEnd <= region.indexSize / 4ul"));
        assertTrue(task.contains("veloRegionVisible = veloRegionIndex < uint(regionCommands.length()) ? 1u : 0u"));
        assertTrue(task.contains("lane < veloDrawCount"));
		assertTrue(task.contains("group.firstDrawAndCount & ~31u"));
		assertTrue(task.contains("(group.firstDrawAndCount & 31u) + 1u"));
		assertTrue(task.contains("veloCurrentTime = group.currentTime"));
        assertTrue(task.contains("uint taskGroupBase"));
        assertEquals(4, VkMeshPipeline.PUSH_BYTES);
        assertTrue(task.contains("EmitMeshTasksEXT(veloTotalMeshGroups, 1u, 1u)"));
        // Draws keep Sodium's order: atomics would shuffle translucent geometry.
        assertTrue(!task.contains("atomicAdd"));

        String directMesh = VkMeshPipeline.meshShaderSource(
                "layout(std140) uniform ChunkData { vec4 value; };\\nin uvec2 a_Position;\\nin vec4 a_Color;\\nin uvec2 a_TexCoord;\\nin uvec4 a_LightAndData;\\nout vec4 v_Color;\\nout vec2 v_TexCoord;\\nout vec2 v_FragDistance;\\nout float fadeFactor;\\nflat out uint v_Material;\\nuniform sampler2D u_LightTex;\\nvoid _vert_init() {}\\nvoid main() { _vert_init(); gl_Position = vec4(0.0); v_Color = vec4(1.0); v_TexCoord = vec2(0.0); v_FragDistance = vec2(0.0); fadeFactor = 1.0; v_Material = 0u; }",
                "layout(push_constant) uniform VeloPush { vec3 u_RegionOffset; int u_CurrentTime; };\\nlayout(std140) uniform VeloTerrain { mat4 u_ProjectionMatrix; };");
        assertTrue(directMesh.contains("processVertex(uint(int(i0) + draw.vertexOffset), vertexBase + 0u, draw, drawRegion, vertices, chunkData)"));
        assertTrue(!directMesh.contains("veloHashKeys"));



    }

    @Test
    void sodiumFragmentShaderIsNormalizedForVulkanSpirv() {
        String fragment = """
                #version 150
                in vec4 v_Color;
                in vec2 v_TexCoord;
                in vec2 v_FragDistance;
                in float fadeFactor;
                flat in uint v_Material;
                uniform sampler2D u_BlockTex;
                out vec4 fragColor;
                void main() {
                    fragColor = texture(u_BlockTex, v_TexCoord) * v_Color;
                }
                """;
        String normalized = VkMeshPipeline.fragmentShaderSource("", fragment,
                "layout(std140) uniform VeloTerrain { vec4 fogColor; };");
        assertTrue(normalized.startsWith("#version 460\n"));
        assertTrue(!normalized.contains("\\n#define sampler"), "GLSL header must contain a real line break");
        assertEquals(1, normalized.split("#version", -1).length - 1);
        assertTrue(normalized.contains("layout(location = 0) in vec4 v_Color;"));
        assertTrue(normalized.contains("layout(location = 4) flat in uint v_Material;"));
        assertTrue(normalized.contains("layout(location = 0) out vec4 fragColor;"));
        assertTrue(normalized.contains("layout(set = 0, binding = 2) uniform sampler2D u_BlockTex;"));
        try (ShaderCompiler compiler = new ShaderCompiler()) {
            ByteBuffer code = compiler.compile(normalized, false, "vantaboost-sodium-fragment");
            try {
                assertTrue(code.remaining() > 0, "normalized Sodium fragment shader should produce SPIR-V");
            } finally {
                MemoryUtil.memFree(code);
            }
        }
    }

    void arenaAllocationsReuseSufficientCapacityButNotRingBackedOrUndersizedStorage() {
        assertTrue(VkBufferArena.canReuseAllocation(4096, 2048, false));
        assertTrue(!VkBufferArena.canReuseAllocation(1024, 2048, false));
        assertTrue(!VkBufferArena.canReuseAllocation(4096, 2048, true));
        assertTrue(!VkBufferArena.canReuseAllocation(4096, 0, false));
    }

    @Test
    void oversizedUploadBlocksAreReusedOnlyAfterCompletionAndWhenLargeEnough() {
        assertTrue(VkStream.canReuseOversized(8L << 20, 6L << 20, 4, 4));
        assertTrue(!VkStream.canReuseOversized(8L << 20, 6L << 20, 5, 4));
        assertTrue(!VkStream.canReuseOversized(4L << 20, 6L << 20, 4, 4));
    }

    @Test
    void meshTaskEmissionCountUsesActualMeshOutputChunkSize() {
        assertEquals(0L, VkMeshPipeline.meshWorkGroupCount(0));
        assertEquals(1L, VkMeshPipeline.meshWorkGroupCount(3));
        assertEquals(1L, VkMeshPipeline.meshWorkGroupCount(252));
        assertEquals(2L, VkMeshPipeline.meshWorkGroupCount(253));
        assertEquals(4L, VkMeshPipeline.meshWorkGroupCount(1000));
    }

    @Test
    void regionDrawsExpandIntoOnlyRequiredTaskGroups() {
        assertEquals(0, VkMeshPipeline.taskGroupCount(0));
        assertEquals(1, VkMeshPipeline.taskGroupCount(1));
        assertEquals(1, VkMeshPipeline.taskGroupCount(32));
        assertEquals(2, VkMeshPipeline.taskGroupCount(33));
        assertEquals(3, VkMeshPipeline.taskGroupCount(65));
    }

    @Test
    void regionMetadataIdsAreNotReusedUntilRetired() {
        TerrainRegionRegistry registry = new TerrainRegionRegistry();
        List<TerrainRegionRegistry.Entry> retired = new ArrayList<>();
        TerrainRegionRegistry.Entry first = registry.upsert(null, 0, 0, 0,
                1, 0, 64, 101, 2, 0, 32, 202, 3, 0, 16, 303, retired::add);
        TerrainRegionRegistry.Entry unchanged = registry.upsert(null, 0, 0, 0,
                1, 0, 64, 101, 2, 0, 32, 202, 3, 0, 16, 303, retired::add);
        assertEquals(first.id, unchanged.id);

        first.drawSlot = 7;
        first.drawCount = 12;
        TerrainRegionRegistry.Entry changed = registry.upsert(null, 16, 0, 0,
                1, 0, 64, 101, 2, 0, 32, 202, 3, 0, 16, 303, retired::add);
        assertTrue(changed.id != first.id);
        assertEquals(List.of(first), retired);
        assertEquals(7, retired.get(0).drawSlot);

        registry.release(first.id);
        TerrainRegionRegistry.Entry reused = registry.upsert(null, 32, 0, 0,
                1, 0, 64, 101, 2, 0, 32, 202, 3, 0, 16, 303, retired::add);
        assertEquals(first.id, reused.id);
    }

    @Test
    void quadExpandedMeshShaderCompilesToSpirv() {
        String vertex = """
                #version 150
                layout(std140) uniform ChunkData { vec4 value; };
                in uvec2 a_Position;
                in vec4 a_Color;
                in uvec2 a_TexCoord;
                in uvec4 a_LightAndData;
                out vec4 v_Color;
                out vec2 v_TexCoord;
                out vec2 v_FragDistance;
                out float fadeFactor;
                flat out uint v_Material;
                uniform sampler2D u_LightTex;
                void _vert_init() {}
                void main() {
                    _vert_init();
                    gl_Position = vec4(0.0);
                    v_Color = vec4(1.0);
                    v_TexCoord = vec2(0.0);
                    v_FragDistance = vec2(0.0);
                    fadeFactor = 1.0;
                    v_Material = 0u;
                }
                """;
        String block = """
                layout(push_constant) uniform VeloPush { vec3 u_RegionOffset; int u_CurrentTime; };
                layout(std140) uniform VeloTerrain { mat4 u_ProjectionMatrix; };
                """;
        String meshSource = VkMeshPipeline.meshShaderSource(vertex, block);
        assertTrue(meshSource.contains("meshGroupOffsets[middle] <= taskIndex"));
        // Same clip depth as the indexed path, or terrain sorts wrongly against everything else.
        assertTrue(meshSource.contains("veloClip.z = (veloClip.z + veloClip.w) * 0.5"));
        assertTrue(meshSource.contains("max_vertices = 168, max_primitives = 84"));
        assertTrue(meshSource.contains("int64_t vertexLimit = int64_t(drawRegion.vertexSize / 20ul)"));
        assertTrue(meshSource.contains("drawRegion.chunkSize < 1024ul"));
        assertTrue(meshSource.contains("(drawRegion.chunkAddress & 15ul) != 0ul"));
        assertTrue(meshSource.contains("atomicOr(veloInvalidDraw, 1u)"));
        assertTrue(meshSource.contains("i3 == i2 && i5 == i0"));
        assertTrue(meshSource.contains("uint quadCount = segmentIndexCount / 6u"));
        assertTrue(meshSource.contains("uint i3 = indices.indexWords[indexBase + 4u]"));
        assertTrue(meshSource.contains("vertexCount = quadCount * 4u"));
        assertTrue(meshSource.contains("primitiveCount = quadCount * 2u"));
        assertTrue(meshSource.contains("uvec3(vertexBase + 0u, vertexBase + 1u, vertexBase + 2u)"));
        assertTrue(meshSource.contains("uvec3(vertexBase + 2u, vertexBase + 3u, vertexBase + 0u)"));
        assertTrue(!meshSource.contains("processVertex(vertexIndex, i, draw, drawRegion, vertices, chunkData)"));
        assertTrue(!meshSource.contains("for (uint i = gl_LocalInvocationIndex; i < vertexCount;"));
        try (ShaderCompiler compiler = new ShaderCompiler()) {
            ByteBuffer task = compiler.compileTask(VkMeshPipeline.taskShaderSource(), "vantaboost-terrain-task");
            ByteBuffer mesh = compiler.compileMesh(meshSource, "vantaboost-terrain-mesh");
            try {
                assertTrue(task.remaining() > 0, "task shader should produce SPIR-V");
                assertTrue(mesh.remaining() > 0, "mesh shader should produce SPIR-V");
            } finally {
                MemoryUtil.memFree(task);
                MemoryUtil.memFree(mesh);
            }
        }
    }

    @Test
    void varyingsAddedByOtherModsCompileAndKeepTheSameLocations() {
        // The declarations and assignments Sodium Extra patches into Sodium's terrain shaders.
        String vertex = """
                #version 150
                layout(std140) uniform ChunkData { vec4 value; };
                in uvec2 a_Position;
                in vec4 a_Color;
                in uvec2 a_TexCoord;
                in uvec4 a_LightAndData;
                out vec4 v_Color;
                out vec2 v_TexCoord;
                out float v_PlanarDistance;
                out vec2 v_SodiumExtraCylindricalDistance;
                out vec2 v_FragDistance;
                out float fadeFactor;
                flat out uint v_Material;
                void _vert_init() {}
                void main() {
                    _vert_init();
                    v_PlanarDistance = 1.0;
                    v_SodiumExtraCylindricalDistance = vec2(2.0);
                    gl_Position = vec4(0.0);
                    v_Color = vec4(1.0);
                    v_TexCoord = vec2(0.0);
                    v_FragDistance = vec2(0.0);
                    fadeFactor = 1.0;
                    v_Material = 0u;
                }
                """;
        String fragment = """
                #version 150
                in vec4 v_Color;
                in vec2 v_TexCoord;
                in vec2 v_SodiumExtraCylindricalDistance;
                in float v_PlanarDistance;
                out vec4 fragColor;
                void main() {
                    fragColor = v_Color + vec4(v_TexCoord, v_PlanarDistance, v_SodiumExtraCylindricalDistance.x);
                }
                """;
        String block = """
                layout(push_constant) uniform VeloPush { vec3 u_RegionOffset; int u_CurrentTime; };
                layout(std140) uniform VeloTerrain { mat4 u_ProjectionMatrix; };
                """;
        String mesh = VkMeshPipeline.meshShaderSource(vertex, block);
        String normalized = VkMeshPipeline.fragmentShaderSource(vertex, fragment, block);
        assertTrue(mesh.contains("layout(location = 5) out float velo_v_PlanarDistance[];"));
        assertTrue(mesh.contains("layout(location = 6) out vec2 velo_v_SodiumExtraCylindricalDistance[];"));
        assertTrue(mesh.contains("veloEmitExtras(vertexBase + 3u);"));
        assertTrue(normalized.contains("layout(location = 5) in float v_PlanarDistance;"));
        assertTrue(normalized.contains("layout(location = 6) in vec2 v_SodiumExtraCylindricalDistance;"));
        try (ShaderCompiler compiler = new ShaderCompiler()) {
            MemoryUtil.memFree(compiler.compileMesh(mesh, "vantaboost-terrain-mesh-extras"));
            MemoryUtil.memFree(compiler.compile(normalized, false, "vantaboost-terrain-fragment-extras"));
        }
    }
}
