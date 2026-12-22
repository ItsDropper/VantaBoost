package dev.itsdropper.vantaboost.vulkan.mixin;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VulkanCompatibilityTest {
    @Test
    void skipsSodiumWglContextChecksWhenVulkanDeviceExists() {
        ClassNode target = new ClassNode();
        target.name = "com/mojang/blaze3d/systems/RenderSystem";
        MethodNode handler = new MethodNode(Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC,
                "handler$abc123$sodium$preSwapBuffers",
                "(Lorg/spongepowered/asm/mixin/injection/callback/CallbackInfo;)V",
                null, null);
        handler.instructions.add(new InsnNode(Opcodes.RETURN));
        target.methods.add(handler);

        VkMixinPlugin.guardSodiumPreSwapBuffers(target);

        var instructions = handler.instructions.toArray();
        assertTrue(instructions[0] instanceof MethodInsnNode call
                && call.getOpcode() == Opcodes.INVOKESTATIC
                && call.owner.equals("dev/itsdropper/vantaboost/vulkan/VkBoot")
                && call.name.equals("device"));
        assertTrue(instructions[1] instanceof JumpInsnNode jump
                && jump.getOpcode() == Opcodes.IFNULL);
        assertTrue(instructions[2] instanceof InsnNode instruction
                && instruction.getOpcode() == Opcodes.RETURN);
    }

    @Test
    void failsIfSodiumContextCheckHandlerCannotBeFound() {
        ClassNode target = new ClassNode();
        target.name = "com/mojang/blaze3d/systems/RenderSystem";
        org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class,
                () -> VkMixinPlugin.guardSodiumPreSwapBuffers(target));
    }

    @Test
    void keepsOpenGlWhenIrisIsInstalled() {
        assertFalse(VulkanCompatibility.isBackendAllowed(true, null));
    }

    @Test
    void keepsOpenGlForUnsupportedSodiumVersions() {
        assertFalse(VulkanCompatibility.isBackendAllowed(false, "0.9.0"));
    }

    @Test
    void allowsTheSodiumVersionTheAdapterIsBuiltAgainst() {
        assertTrue(VulkanCompatibility.isBackendAllowed(false, "0.8.11+mc26.1.2"));
        assertFalse(VulkanCompatibility.isBackendAllowed(true, "0.8.11+mc26.1.2"));
    }

    @Test
    void allowsVulkanWithoutRendererMods() {
        assertTrue(VulkanCompatibility.isBackendAllowed(false, null));
    }
}
