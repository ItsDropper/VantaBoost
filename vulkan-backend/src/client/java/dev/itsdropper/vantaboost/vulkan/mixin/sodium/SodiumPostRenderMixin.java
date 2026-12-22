package dev.itsdropper.vantaboost.vulkan.mixin.sodium;

import dev.itsdropper.vantaboost.vulkan.VkBoot;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Sodium 0.8.11 installs a post-render callback on Minecraft.runTick which
 * submits an OpenGL sync fence. A Vulkan-only window has no current GL context,
 * so invoking that callback aborts the JVM inside LWJGL's native glFenceSync.
 *
 * The Vulkan presenter owns frame submission and synchronization instead. Keep
 * Sodium's callback unchanged on OpenGL launches and omit this GL-only hook only
 * while the Vulkan device is active.
 */
@Mixin(value = Minecraft.class, remap = false)
public abstract class SodiumPostRenderMixin {
    @Inject(
            method = "handler$cdb000$sodium$postRender",
            at = @At("HEAD"),
            cancellable = true,
            require = 1,
            remap = false
    )
    private void vantaboost$skipOpenGlPostRenderFence(CallbackInfo ci) {
        if (VkBoot.device() != null) {
            ci.cancel();
        }
    }
}
