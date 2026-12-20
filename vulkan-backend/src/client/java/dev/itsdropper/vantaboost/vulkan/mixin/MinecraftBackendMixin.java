package dev.itsdropper.vantaboost.vulkan.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.opengl.GlBackend;
import dev.itsdropper.vantaboost.vulkan.VkBackend;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Minecraft builds its list of graphics backends in its constructor. Replacing the
 * OpenGL backend instance with {@link VkBackend} (a subclass that delegates to OpenGL
 * whenever Vulkan is unavailable) makes Vulkan selectable without touching window code.
 */
@Mixin(value = Minecraft.class, priority = 3000)
public abstract class MinecraftBackendMixin {
    @WrapOperation(
            method = "<init>",
            at = @At(value = "NEW", target = "com/mojang/blaze3d/opengl/GlBackend")
    )
    private GlBackend vantaboost$selectBackend(Operation<GlBackend> original) {
        return new VkBackend();
    }
}
