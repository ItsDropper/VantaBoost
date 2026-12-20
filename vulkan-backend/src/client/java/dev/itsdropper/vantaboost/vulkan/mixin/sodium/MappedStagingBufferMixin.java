package dev.itsdropper.vantaboost.vulkan.mixin.sodium;

import net.caffeinemc.mods.sodium.client.gl.arena.staging.MappedStagingBuffer;
import net.caffeinemc.mods.sodium.client.gl.device.RenderDevice;
import dev.itsdropper.vantaboost.vulkan.VkBoot;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** No persistently mapped buffers: Sodium then uploads through its simple staging path (our scratch ring). */
@Mixin(value = MappedStagingBuffer.class, remap = false)
public class MappedStagingBufferMixin {

	@Inject(method = "isSupported", at = @At("HEAD"), cancellable = true)
	private static void velo$notWithVulkan(RenderDevice device, CallbackInfoReturnable<Boolean> cir) {
		if (VkBoot.device() != null) {
			cir.setReturnValue(false);
		}
	}
}
