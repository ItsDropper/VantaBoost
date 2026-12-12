package dev.itsdropper.vantaboost.vulkan.mixin;

import java.util.List;
import java.util.Set;

import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

/** Applies the backend only when explicitly selected and redirects remaining GL window/state calls. */
public final class VkMixinPlugin implements IMixinConfigPlugin {
    private static final Logger LOGGER = LoggerFactory.getLogger("vantaboost-vulkan");
    private static final String BOOT = "dev/itsdropper/vantaboost/vulkan/VkBoot";
    private static final String DEVICE = "Lcom/mojang/blaze3d/systems/GpuDevice;";
    private boolean enabled;

    @Override public void onLoad(String mixinPackage) {
        enabled = Boolean.getBoolean("vantaboost.vulkan");
        if (enabled && System.getProperty("org.lwjgl.system.stackSize") == null) {
            System.setProperty("org.lwjgl.system.stackSize", "512");
        }
    }

    @Override public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        return enabled;
    }

    @Override public void postApply(String targetClassName, ClassNode target, String mixinClassName, IMixinInfo mixinInfo) {
        String marker = mixinClassName.substring(mixinClassName.lastIndexOf('.') + 1);
        if (!marker.startsWith("Redirect")) return;
        int changed = 0;
        for (MethodNode method : target.methods) {
            TypeInsnNode glBackend = null;
            for (AbstractInsnNode node : method.instructions.toArray()) {
                if (node.getOpcode() == Opcodes.NEW && method.name.equals("initRenderer")) {
                    glBackend = (TypeInsnNode) node;
                }
                if (!(node instanceof MethodInsnNode call)) continue;
                if (glBackend != null && call.getOpcode() == Opcodes.INVOKESPECIAL && call.name.equals("<init>")
                        && call.owner.equals(glBackend.desc) && call.desc.startsWith("(JIZ")) {
                    method.instructions.remove(glBackend.getNext());
                    method.instructions.remove(glBackend);
                    call.setOpcode(Opcodes.INVOKESTATIC);
                    call.owner = BOOT;
                    call.name = "createDevice";
                    call.desc = call.desc.substring(0, call.desc.length() - 1) + DEVICE;
                    glBackend = null;
                    changed++;
                    continue;
                }
                if (call.getOpcode() != Opcodes.INVOKESTATIC) continue;
                String replacement = replacement(call.owner, call.name);
                if (replacement != null) {
                    call.owner = BOOT;
                    call.name = replacement;
                    changed++;
                }
            }
        }
        LOGGER.info("Vulkan: redirected {} calls in {}", changed, targetClassName);
    }

    private static String replacement(String owner, String name) {
        return switch (owner) {
            case "org/lwjgl/glfw/GLFW" -> switch (name) {
                case "glfwCreateWindow" -> "createWindow";
                case "glfwSwapInterval" -> "swapInterval";
                case "glfwSwapBuffers" -> "swapBuffers";
                default -> null;
            };
            case "com/mojang/blaze3d/opengl/GlStateManager" ->
                    name.equals("_glBindFramebuffer") ? "bindFramebuffer" : null;
            case "org/lwjgl/opengl/GL11" -> switch (name) {
                case "glEnable", "glDisable", "glScissor" -> name;
                default -> null;
            };
            case "org/lwjgl/opengl/GL32C" -> switch (name) {
                case "glFenceSync", "glClientWaitSync", "glDeleteSync" -> name;
                default -> null;
            };
            default -> null;
        };
    }

    @Override public String getRefMapperConfig() { return null; }
    @Override public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {}
    @Override public List<String> getMixins() { return null; }
    @Override public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {}
}