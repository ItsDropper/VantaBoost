package dev.itsdropper.vantaboost.vulkan.mixin.sodium;

import dev.itsdropper.vantaboost.vulkan.VkBoot;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Sodium 0.8.11 injects its post-render GL fence callback at runTick RETURN.
 * The callback is a synthetic handler added to Minecraft by Sodium's own
 * MinecraftMixin, so it cannot be selected as a target during another mixin's
 * prepare phase. Inject ahead of Sodium at the stable runTick RETURN instead.
 *
 * Cancelling at RETURN preserves the completed game tick while preventing
 * lower-priority RETURN callbacks, including Sodium's GL-only fence, from
 * running on a Vulkan-only window. OpenGL launches retain Sodium's behavior.
 */
@Mixin(value = Minecraft.class, priority = 2000)
public abstract class SodiumPostRenderMixin {
    @Inject(
            method = "runTick",
            at = @At("RETURN"),
            cancellable = true,
            require = 1,
            remap = false
    )
    private void vantaboost$skipOpenGlPostRenderFence(boolean tick, CallbackInfo ci) {
        if (VkBoot.device() != null) {
            ci.cancel();
        }
    }
}
