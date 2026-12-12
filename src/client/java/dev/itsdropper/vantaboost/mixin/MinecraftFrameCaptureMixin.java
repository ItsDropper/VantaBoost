package dev.itsdropper.vantaboost.mixin;

import dev.itsdropper.vantaboost.performance.FrameTimeCapture;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Captures the wall-clock duration of rendered client frame-loop calls.
 * F8 starts/stops a CSV capture; no sampling occurs while capture is inactive.
 */
@Mixin(Minecraft.class)
public abstract class MinecraftFrameCaptureMixin {
    @Unique
    private long vantaboost$frameStartNanos;

    @Inject(method = "runTick(Z)V", at = @At("HEAD"))
    private void vantaboost$beginFrameCapture(boolean render, CallbackInfo ci) {
        vantaboost$frameStartNanos =
                FrameTimeCapture.beginFrame((Minecraft) (Object) this, render);
    }

    @Inject(method = "runTick(Z)V", at = @At("RETURN"))
    private void vantaboost$endFrameCapture(boolean render, CallbackInfo ci) {
        FrameTimeCapture.endFrame(vantaboost$frameStartNanos);
        vantaboost$frameStartNanos = 0L;
    }
}
