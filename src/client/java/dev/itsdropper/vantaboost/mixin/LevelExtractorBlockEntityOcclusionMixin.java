package dev.itsdropper.vantaboost.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import dev.itsdropper.vantaboost.optimization.occlusion.BlockEntityOcclusionCuller;
import net.minecraft.client.Camera;
import net.minecraft.client.renderer.extract.LevelExtractor;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import org.spongepowered.asm.mixin.Mixin;

/**
 * Brackets the main visible-block-entity extraction pass, including exceptional
 * exits. Shadow and auxiliary renderer passes remain untouched.
 */
@Mixin(LevelExtractor.class)
public abstract class LevelExtractorBlockEntityOcclusionMixin {
    @WrapMethod(
            method = "extractVisibleBlockEntities(Lnet/minecraft/client/Camera;FLnet/minecraft/client/renderer/state/level/LevelRenderState;)V"
    )
    private void vantaboost$trackBlockEntityExtraction(
            Camera camera, float partialTick, LevelRenderState renderState,
            Operation<Void> original
    ) {
        boolean completed = false;
        try {
            BlockEntityOcclusionCuller.beginExtraction(camera.position());
            original.call(camera, partialTick, renderState);
            completed = true;
        } finally {
            BlockEntityOcclusionCuller.endExtraction(completed);
        }
    }
}
