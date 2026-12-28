package dev.itsdropper.vantaboost.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.ModifyConstant;

/**
 * Sodium gives every item layer of every render state a mesh with room for eight quads, and
 * render states are new each frame. Only mods that emit their own item quads ever fill it,
 * so start with room for one; it still doubles as quads are added.
 */
@Pseudo
@Mixin(targets = "net.caffeinemc.mods.sodium.client.render.frapi.mesh.MutableMeshImpl", remap = false)
public abstract class SodiumItemMeshMixin {
    @ModifyConstant(method = "<init>", constant = @Constant(intValue = 8), require = 0, remap = false)
    private int vantaboost$startWithOneQuad(int quads) {
        return 1;
    }
}
