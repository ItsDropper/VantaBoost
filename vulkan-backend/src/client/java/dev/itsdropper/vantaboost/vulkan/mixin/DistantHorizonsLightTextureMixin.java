package dev.itsdropper.vantaboost.vulkan.mixin;

import dev.itsdropper.vantaboost.vulkan.compat.DistantHorizonsLightmapBridge;
import net.minecraft.client.renderer.LightTexture;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Backend-neutral replacement for DH 3.5.0's Fabric MixinLightTexture.
 * The original handler casts the lightmap to GlTexture to obtain a GL id.
 * VantaBoost instead forwards the actual Blaze3D GpuTexture to DH.
 */
@Mixin(LightTexture.class)
public abstract class DistantHorizonsLightTextureMixin {
    @Inject(method = "updateLightTexture", at = @At("TAIL"), require = 1)
    private void vantaboost$syncGpuLightmap(float partialTick, CallbackInfo ci) {
        DistantHorizonsLightmapBridge.sync();
    }
}
