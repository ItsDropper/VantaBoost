package dev.itsdropper.vantaboost.mixin;

import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import dev.itsdropper.vantaboost.optimization.vulkan.VulkanPipelineCache;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Persists the pipeline cache before the Vulkan device is destroyed. */
@Mixin(VulkanDevice.class)
public abstract class VulkanDevicePipelineCacheMixin {
    @Inject(method = "close", at = @At("HEAD"))
    private void vantaboost$savePipelineCache(CallbackInfo ci) {
        VulkanPipelineCache.saveAndDestroy(((VulkanDevice) (Object) this).vkDevice());
    }
}
