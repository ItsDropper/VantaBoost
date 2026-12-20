package dev.itsdropper.vantaboost.vulkan;

import com.mojang.blaze3d.GLFWErrorCapture;
import com.mojang.blaze3d.opengl.GlBackend;
import com.mojang.blaze3d.shaders.GpuDebugOptions;
import com.mojang.blaze3d.shaders.ShaderSource;
import com.mojang.blaze3d.systems.BackendCreationException;
import com.mojang.blaze3d.systems.GpuDevice;
import org.lwjgl.glfw.GLFW;

/** Vulkan graphics backend; behaves exactly like the OpenGL backend when Vulkan is unavailable. */
public final class VkBackend extends GlBackend {
    @Override
    public String getName() {
        return VkBoot.active() ? "Vulkan" : super.getName();
    }

    @Override
    public void setWindowHints() {
        if (VkBoot.active()) {
            GLFW.glfwWindowHint(GLFW.GLFW_CLIENT_API, GLFW.GLFW_NO_API);
        } else {
            super.setWindowHints();
        }
    }

    @Override
    public void handleWindowCreationErrors(GLFWErrorCapture.Error error) throws BackendCreationException {
        if (VkBoot.active()) {
            if (error != null) {
                throw new BackendCreationException("Could not create a Vulkan window: " + error);
            }
        } else {
            super.handleWindowCreationErrors(error);
        }
    }

    @Override
    public GpuDevice createDevice(long window, ShaderSource shaderSources, GpuDebugOptions debugOptions) {
        if (!VkBoot.active()) {
            return super.createDevice(window, shaderSources, debugOptions);
        }
        return new GpuDevice(VkBoot.createDevice(window, shaderSources));
    }
}
