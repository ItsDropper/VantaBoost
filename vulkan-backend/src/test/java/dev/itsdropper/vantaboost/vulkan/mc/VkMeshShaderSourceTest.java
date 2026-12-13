package dev.itsdropper.vantaboost.vulkan.mc;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;

import dev.itsdropper.vantaboost.vulkan.core.ShaderCompiler;
import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryUtil;

class VkMeshShaderSourceTest {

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
