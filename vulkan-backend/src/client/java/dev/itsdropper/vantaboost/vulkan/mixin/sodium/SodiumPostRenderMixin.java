package dev.itsdropper.vantaboost.vulkan.mixin.sodium;

import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

/**
 * Ordering anchor for VkMixinPlugin's postApply bytecode patch.
 *
 * <p>This mixin has priority 2000, after Sodium's default-priority MinecraftMixin.
 * Its plugin callback then removes only Sodium's generated preRender/postRender
 * GL fence invocations from Minecraft.runTick. A RETURN cancellation is not
 * sufficient because it runs after Sodium's callback and cannot undo it.
 */
@Mixin(value = Minecraft.class, priority = 2000)
public abstract class SodiumPostRenderMixin {
    @Unique
    private static final String VANTABOOST_SODIUM_SYNC_PATCH =
            "Sodium GL sync callbacks are replaced by VkStream timeline synchronization";
}
