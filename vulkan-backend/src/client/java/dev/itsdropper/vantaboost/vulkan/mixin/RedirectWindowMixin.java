package dev.itsdropper.vantaboost.vulkan.mixin;

import net.minecraft.client.util.Window;
import org.spongepowered.asm.mixin.Mixin;

/** Marks the class for {@link VkMixinPlugin}'s call redirection (applied last, after other mods' mixins). */
@Mixin(value = Window.class, priority = 3000)
public class RedirectWindowMixin {
}
