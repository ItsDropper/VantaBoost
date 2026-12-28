package dev.itsdropper.vantaboost.mixin;

import net.minecraft.client.renderer.rendertype.LayeringTransform;
import net.minecraft.client.renderer.rendertype.OutputTarget;
import net.minecraft.client.renderer.rendertype.RenderSetup;
import net.minecraft.client.renderer.rendertype.TextureTransform;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(RenderSetup.class)
public interface RenderSetupAccessor {
    @Accessor("layeringTransform")
    LayeringTransform vantaboost$layering();

    @Accessor("textureTransform")
    TextureTransform vantaboost$textureTransform();

    @Accessor("outputTarget")
    OutputTarget vantaboost$outputTarget();
}
