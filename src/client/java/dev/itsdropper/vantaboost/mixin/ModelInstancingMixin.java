package dev.itsdropper.vantaboost.mixin;

import dev.itsdropper.vantaboost.entity.GpuEntities;
import net.minecraft.client.renderer.SubmitNodeStorage;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import net.minecraft.client.renderer.rendertype.RenderType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

import java.util.List;
import java.util.Map;

/** Takes crowds out of the opaque model batches and draws them instanced. */
@Mixin(ModelFeatureRenderer.class)
public abstract class ModelInstancingMixin {
    @ModifyVariable(method = "renderBatch", at = @At("HEAD"), argsOnly = true)
    private Map<RenderType, List<SubmitNodeStorage.ModelSubmit<?>>> vantaboost$instance(
            Map<RenderType, List<SubmitNodeStorage.ModelSubmit<?>>> batches) {
        return GpuEntities.draw(batches);
    }
}
