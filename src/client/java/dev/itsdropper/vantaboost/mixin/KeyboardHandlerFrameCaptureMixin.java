package dev.itsdropper.vantaboost.mixin;

import dev.itsdropper.vantaboost.performance.FrameTimeCapture;
import net.minecraft.client.KeyboardHandler;
import net.minecraft.client.input.KeyEvent;
import org.lwjgl.glfw.GLFW;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Receives the F8 capture hotkey without polling input from the frame loop. */
@Mixin(KeyboardHandler.class)
public abstract class KeyboardHandlerFrameCaptureMixin {
    @Inject(
            method = "keyPress(JILnet/minecraft/client/input/KeyEvent;)V",
            at = @At("HEAD")
    )
    private void vantaboost$toggleFrameCapture(
            long window, int action, KeyEvent input, CallbackInfo ci
    ) {
        FrameTimeCapture.onKeyEvent(input.key(), action);
    }
}
