package dev.itsdropper.vantaboost.vulkan.mc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
    void gpuMeshTerrainRemainsExplicitOptIn() {
        Properties legacyForcedConfig = new Properties();
        legacyForcedConfig.setProperty("gpuMeshPath", "true");
        legacyForcedConfig.setProperty("gpuMeshPathExperimental", "true");
        assertFalse(VantaBoostSettings.readGpuMeshPath(legacyForcedConfig),
                "legacy forced-enable configs must not reactivate the old mesh path");

        Properties optedInConfig = new Properties();
        optedInConfig.setProperty("gpuMeshPathQuadExpansion", "true");
        assertTrue(VantaBoostSettings.readGpuMeshPath(optedInConfig));

        assertFalse(VantaBoostSettings.readGpuMeshPath(new Properties()),
                "the GPU-driven terrain path must remain opt-in until hardware validation");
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
        assertTrue(task.contains("uint regionId;"));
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

    }

    @Test
    void sodiumFragmentShaderIsNormalizedForVulkanSpirv() {
        String fragment = """
                #version 150
                in vec4 v_Color;
                in vec2 v_TexCoord;
                in vec2 v_FragDistance;
                in float v_fadeFactor;
                flat in uint v_Material;
                uniform sampler2D u_BlockTex;
                out vec4 fragColor;
                void main() {
                    fragColor = texture(u_BlockTex, v_TexCoord) * v_Color;
                }
                """;
        String normalized = VkMeshPipeline.fragmentShaderSource("", fragment,
                "layout(std140) uniform u_Globals { vec4 u_FogColor; };");
        assertTrue(normalized.startsWith("#version 460\n"));
        assertTrue(!normalized.contains("\\n#define sampler"), "GLSL header must contain a real line break");
        assertEquals(1, normalized.split("#version", -1).length - 1);
        assertTrue(normalized.contains("layout(location = 0) in vec4 v_Color;"));
        assertTrue(normalized.contains("layout(location = 3) in float v_fadeFactor;"));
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

    /** The declarations and section time lookup of Sodium 0.9's terrain vertex shader. */
    private static String sodiumVertex(String fade, String extraOutputs, String extraMain) {
        return """
                #version 330 core
                #define USE_FOG
                layout(std140) uniform u_Globals {
                    mat4 u_ProjectionMatrix;
                    mat4 u_ModelViewMatrix;
                    float u_FadePeriodInv;
                };
                in uvec2 a_Position;
                in vec4 a_Color;
                in uvec2 a_TexCoord;
                in uvec4 a_LightAndData;
                out vec4 v_Color;
                out vec2 v_TexCoord;
                flat out uint v_Material;
                %s
                out vec2 v_FragDistance;
                out float FADE;
                uniform sampler2D u_LightTex; // The light map texture sampler
                uniform isamplerBuffer u_SectionTimeInfo;
                uniform vec3 u_RegionOffset;
                uniform int u_CurrentTime;
                uniform uint u_RegionID;
                uint _draw_id;
                void _vert_init() { _draw_id = a_LightAndData[3]; }
                void main() {
                    _vert_init();
                    int chunkFade = texelFetch(u_SectionTimeInfo, int((u_RegionID * 256u) + uint(int(_draw_id)))).r;
                    FADE = clamp(float(u_CurrentTime - chunkFade) * u_FadePeriodInv, 0.0, 1.0);
                    %s
                    gl_Position = u_ProjectionMatrix * u_ModelViewMatrix * vec4(u_RegionOffset, 1.0);
                    v_Color = vec4(1.0) * texture(u_LightTex, vec2(0.0));
                    v_TexCoord = vec2(0.0);
                    v_FragDistance = vec2(0.0);
                    v_Material = 0u;
                }
                """.formatted(extraOutputs, extraMain).replace("FADE", fade);
    }

    @Test
    void sectionTimesBecomeAStorageBuffer() {
        String source = MeshShaderSources.sectionTimesAsStorage(sodiumVertex("v_fadeFactor", "", ""));
        assertTrue(source.contains("readonly buffer VeloSectionTimes { int velo_sectionTimes[]; };"));
        assertTrue(source.contains("velo_sectionTimes[ int((u_RegionID * 256u) + uint(int(_draw_id)))];"));
        assertFalse(source.contains("u_SectionTimeInfo"));
    }

    @Test
    void quadExpandedMeshShaderCompilesToSpirv() {
        for (String fade : new String[] {"fadeFactor", "v_fadeFactor"}) { // Sodium 0.9.2 and 0.9.4
            String vertex = MeshShaderSources.sectionTimesAsStorage(sodiumVertex(fade, "", ""));
            String meshSource = VkMeshPipeline.meshShaderSource(vertex, SodiumTerrain.PUSH_BLOCK);
            assertTrue(meshSource.contains("meshGroupOffsets[middle] <= taskIndex"));
            // Same clip depth as the indexed path, or terrain sorts wrongly against everything else.
            assertTrue(meshSource.contains("veloClip.z = (veloClip.z + veloClip.w) * 0.5"));
            assertTrue(meshSource.contains("max_vertices = 168, max_primitives = 84"));
            assertTrue(meshSource.contains("int64_t vertexLimit = int64_t(drawRegion.vertexSize / 20ul)"));
            assertTrue(meshSource.contains("#define u_RegionID drawRegion.regionId"));
            assertTrue(meshSource.contains("binding = 9, std430) readonly buffer VeloSectionTimes"));
            assertTrue(meshSource.contains("layout(location = 3) out float " + fade + "[];"));
            assertTrue(meshSource.contains(fade + "[outputIndex] ="));
            assertTrue(meshSource.contains("atomicOr(veloInvalidDraw, 1u)"));
            assertTrue(meshSource.contains("i3 == i2 && i5 == i0"));
            assertTrue(meshSource.contains("uvec3(vertexBase + 2u, vertexBase + 3u, vertexBase + 0u)"));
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
    }

    @Test
    void varyingsAddedByOtherModsCompileAndKeepTheSameLocations() {
        // The declarations and assignments Sodium Extra patches into Sodium's terrain shaders.
        String vertex = MeshShaderSources.sectionTimesAsStorage(sodiumVertex("v_fadeFactor",
                "out float v_PlanarDistance;\nout vec2 v_SodiumExtraCylindricalDistance;",
                "v_PlanarDistance = 1.0; v_SodiumExtraCylindricalDistance = vec2(2.0);"));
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
        String mesh = VkMeshPipeline.meshShaderSource(vertex, SodiumTerrain.PUSH_BLOCK);
        String normalized = VkMeshPipeline.fragmentShaderSource(vertex, fragment, SodiumTerrain.PUSH_BLOCK);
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
