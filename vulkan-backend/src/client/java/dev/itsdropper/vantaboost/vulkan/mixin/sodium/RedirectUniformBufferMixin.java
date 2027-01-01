package dev.itsdropper.vantaboost.vulkan.mixin.sodium;

import org.spongepowered.asm.mixin.Mixin;

/** Marks a class whose OpenGL calls {@code VkMixinPlugin} rewrites. */
@Mixin(targets = "net.caffeinemc.mods.sodium.client.render.chunk.UniformBufferManager", remap = false)
public class RedirectUniformBufferMixin {
}
