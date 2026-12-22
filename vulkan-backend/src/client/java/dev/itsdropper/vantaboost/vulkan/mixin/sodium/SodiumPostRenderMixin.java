package dev.itsdropper.vantaboost.vulkan.mixin.sodium;

import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

/**
 * Ordering anchor for VkMixinPlugin's postApply bytecode patch.
 *
 * <p>This mixin has priority 2000, after Sodium's default-priority MinecraftMixin.
 * Its plugin callback rewrites only the GL sync calls inside Sodium's generated
 * preRender/postRender handlers. A RETURN cancellation is too late because the
 * generated postRender callback executes before the cancellation hook.
 */
@Mixin(value = Minecraft.class, priority = 2000)
public abstract class SodiumPostRenderMixin {
    @Unique
    private static final String VANTABOOST_SODIUM_SYNC_PATCH =
            "Sodium GL sync callbacks are replaced by VkStream timeline synchronization";
}
