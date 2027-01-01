package dev.itsdropper.vantaboost.vulkan.mixin;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VulkanCompatibilityTest {
    @Test
    void redirectsBothSodiumWglReadsThroughVulkanAwareWrapper() {
        ClassNode target = new ClassNode();
        target.name = "com/mojang/blaze3d/systems/RenderSystem";
        MethodNode handler = new MethodNode(Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC,
                "handler$abc123$sodium$preSwapBuffers",
                "(Lorg/spongepowered/asm/mixin/injection/callback/CallbackInfo;)V",
                null, null);
        for (int i = 0; i < 2; i++) {
            handler.instructions.add(new InsnNode(Opcodes.ACONST_NULL));
            handler.instructions.add(new MethodInsnNode(Opcodes.INVOKESTATIC,
                    "org/lwjgl/opengl/WGL", "wglGetCurrentContext",
                    "(Ljava/nio/IntBuffer;)J", false));
            handler.instructions.add(new InsnNode(Opcodes.POP2));
        }
        handler.instructions.add(new InsnNode(Opcodes.RETURN));
        target.methods.add(handler);

        VkMixinPlugin.redirectSodiumWglContextReads(target);

        int redirected = 0;
        for (var instruction : handler.instructions.toArray()) {
            if (instruction instanceof MethodInsnNode call
                    && call.getOpcode() == Opcodes.INVOKESTATIC
                    && call.owner.equals("dev/itsdropper/vantaboost/vulkan/VkBoot")
                    && call.name.equals("wglGetCurrentContext")
                    && call.desc.equals("(Ljava/nio/IntBuffer;)J")) {
                redirected++;
            }
        }
        assertTrue(redirected == 2, "both Sodium WGL reads must use the Vulkan-aware wrapper");
    }

    @Test
    void failsIfSodiumWglContextReadsCannotBeFound() {
        ClassNode target = new ClassNode();
        target.name = "com/mojang/blaze3d/systems/RenderSystem";
        org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class,
                () -> VkMixinPlugin.redirectSodiumWglContextReads(target));
    }

    @Test
    void keepsOpenGlWhenIrisIsInstalled() {
        assertFalse(VulkanCompatibility.isBackendAllowed(true, null));
    }

    @Test
    void keepsOpenGlForUnsupportedSodiumVersions() {
        assertFalse(VulkanCompatibility.isBackendAllowed(false, "0.8.11+mc26.1.2"));
        assertFalse(VulkanCompatibility.isBackendAllowed(false, "0.9.1"));
    }

    @Test
    void allowsTheSodiumVersionTheAdapterIsBuiltAgainst() {
        assertTrue(VulkanCompatibility.isBackendAllowed(false, "0.9.4+mc26.1.2"));
        assertTrue(VulkanCompatibility.isBackendAllowed(false, "0.9.2+mc26.1.2"));
        assertFalse(VulkanCompatibility.isBackendAllowed(true, "0.9.4+mc26.1.2"));
    }

    @Test
    void allowsVulkanWithoutRendererMods() {
        assertTrue(VulkanCompatibility.isBackendAllowed(false, null));
    }
}
