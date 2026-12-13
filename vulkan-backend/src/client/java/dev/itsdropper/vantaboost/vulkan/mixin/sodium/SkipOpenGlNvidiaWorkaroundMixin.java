package dev.itsdropper.vantaboost.vulkan.mixin.sodium;

import dev.itsdropper.vantaboost.vulkan.VkBoot;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Sodium's NVIDIA context workaround calls GL.getCapabilities() and GL32C.glEnable().
 * A Vulkan-only GLFW window has no OpenGL context, so those operations are invalid.
 * Keep Sodium's renderer and environment workaround; skip only its GL-context mutation.
 */
@Mixin(targets = "net.caffeinemc.mods.sodium.client.compatibility.workarounds.nvidia.NvidiaWorkarounds", remap = false)
public abstract class SkipOpenGlNvidiaWorkaroundMixin {
    @Inject(method = "applyContextChanges", at = @At("HEAD"), cancellable = true, remap = false)
    private static void vantaboost$skipOpenGlContextWorkaround(Object context, CallbackInfo ci) {
        if (VkBoot.device() != null) {
            ci.cancel();
        }
    }
}
