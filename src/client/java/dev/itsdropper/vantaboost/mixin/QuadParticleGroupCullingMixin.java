package dev.itsdropper.vantaboost.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.itsdropper.vantaboost.optimization.particle.SodiumParticleCuller;
import net.minecraft.client.Camera;
import net.minecraft.client.particle.QuadParticleGroup;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.state.level.ParticleGroupRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Drops particles that passed the frustum test but sit where no visible terrain section can show them. */
@Mixin(QuadParticleGroup.class)
public abstract class QuadParticleGroupCullingMixin {
    @Inject(
            method = "extractRenderState(Lnet/minecraft/client/renderer/culling/Frustum;Lnet/minecraft/client/Camera;F)Lnet/minecraft/client/renderer/state/level/ParticleGroupRenderState;",
            at = @At("HEAD")
    )
    private void vantaboost$beginParticleCulling(
            Frustum frustum, Camera camera, float partialTickTime,
            CallbackInfoReturnable<ParticleGroupRenderState> cir
    ) {
        SodiumParticleCuller.beginGroup();
    }

    @WrapOperation(
            method = "extractRenderState(Lnet/minecraft/client/renderer/culling/Frustum;Lnet/minecraft/client/Camera;F)Lnet/minecraft/client/renderer/state/level/ParticleGroupRenderState;",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/renderer/culling/Frustum;pointInFrustum(DDD)Z"
            )
    )
    private boolean vantaboost$cullHiddenParticle(
            Frustum frustum, double x, double y, double z, Operation<Boolean> original
    ) {
        return original.call(frustum, x, y, z) && SodiumParticleCuller.isVisible(x, y, z);
    }
}
