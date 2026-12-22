package dev.itsdropper.vantaboost.vulkan.mixin.sodium;

import com.mojang.blaze3d.systems.RenderSystem;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

/**
 * Priority marker applied after Sodium's RenderSystemMixin.
 * VkMixinPlugin uses postApply to guard Sodium's generated preSwapBuffers handler.
 */
@Mixin(value = RenderSystem.class, priority = 2000)
public abstract class SodiumRenderSystemMixin {
    @Unique
    private static final String VANTABOOST_SODIUM_VULKAN_PRESENT_GUARD =
            "The WGL context replacement probe is OpenGL-only";
}
