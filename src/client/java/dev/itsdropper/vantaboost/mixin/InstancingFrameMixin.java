package dev.itsdropper.vantaboost.mixin;

import dev.itsdropper.vantaboost.entity.GpuEntities;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(FeatureRenderDispatcher.class)
public abstract class InstancingFrameMixin {
    @Inject(method = "endFrame", at = @At("TAIL"))
    private void vantaboost$nextInstanceBuffer(CallbackInfo ci) {
        GpuEntities.endFrame();
    }
}
