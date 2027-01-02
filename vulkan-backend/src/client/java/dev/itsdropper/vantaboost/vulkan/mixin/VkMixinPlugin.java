package dev.itsdropper.vantaboost.vulkan.mixin;

import java.util.List;
import java.util.Set;

import net.fabricmc.loader.api.FabricLoader;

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

/** Attempts Vulkan on every client launch and redirects GL window/state calls when preflight succeeds. */
public final class VkMixinPlugin implements IMixinConfigPlugin {
    private static final Logger LOGGER = LoggerFactory.getLogger("vantaboost-vulkan");
    private static final String BOOT = "dev/itsdropper/vantaboost/vulkan/VkBoot";
    private static final String DEVICE = "Lcom/mojang/blaze3d/systems/GpuDevice;";
    private static final String SODIUM = "dev/itsdropper/vantaboost/vulkan/VkSodium";
    private static final String SODIUM_GL_DEVICE = "net/caffeinemc/mods/sodium/client/gl/device/GLRenderDevice";
    private boolean enabled;

    @Override public void onLoad(String mixinPackage) {
        FabricLoader loader = FabricLoader.getInstance();
        boolean irisLoaded = loader.isModLoaded("iris");
        boolean distantHorizonsLoaded = loader.isModLoaded("distanthorizons");
        String sodiumVersion = loader.getModContainer("sodium")
                .map(container -> container.getMetadata().getVersion().getFriendlyString())
                .orElse(null);
        enabled = VulkanCompatibility.isBackendAllowed(irisLoaded, distantHorizonsLoaded, sodiumVersion);
        if (irisLoaded) {
            LOGGER.info("Iris detected: keeping Minecraft on OpenGL so Iris shader packs remain available; Vulkan backend redirects are disabled.");
        } else if (distantHorizonsLoaded) {
            LOGGER.info("Distant Horizons detected: its Minecraft 1.21.11 lightmap integration requires an OpenGL GlTexture, which the VantaBoost Vulkan backend does not provide. Keeping Minecraft on OpenGL so Distant Horizons remains enabled.");
        } else if (sodiumVersion == null) {
            LOGGER.info("Sodium is not installed: Vulkan terrain integration is unavailable. Keeping Minecraft on OpenGL.");
        } else if (!VulkanCompatibility.isSupportedSodiumVersion(sodiumVersion)) {
            LOGGER.warn("Unsupported Sodium version {} (VantaBoost Vulkan supports Sodium 0.8.12 to 0.8.15 on 1.21.11). Keeping Minecraft on OpenGL.", sodiumVersion);
        }
        if (enabled && System.getProperty("org.lwjgl.system.stackSize") == null) {
            System.setProperty("org.lwjgl.system.stackSize", "512");
        }
    }

    @Override public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        return enabled && (!mixinClassName.contains(".mixin.sodium.") || FabricLoader.getInstance().isModLoaded("sodium"));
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
                if (call.getOpcode() == Opcodes.INVOKESPECIAL && call.name.equals("<init>")
                        && call.owner.equals(SODIUM_GL_DEVICE) && method.name.equals("<clinit>")) {
                    AbstractInsnNode dup = call.getPrevious();
                    if (dup != null && dup.getOpcode() == Opcodes.DUP && dup.getPrevious() instanceof TypeInsnNode created
                            && created.getOpcode() == Opcodes.NEW && created.desc.equals(SODIUM_GL_DEVICE)) {
                        method.instructions.remove(created);
                        method.instructions.remove(dup);
                        call.setOpcode(Opcodes.INVOKESTATIC);
                        call.owner = SODIUM;
                        call.name = "createRenderDevice";
                        call.desc = "()Lnet/caffeinemc/mods/sodium/client/gl/device/RenderDevice;";
                        changed++;
                    }
                    continue;
                }
                if (call.getOpcode() == Opcodes.INVOKESTATIC && call.owner.equals("org/lwjgl/opengl/GL20C")
                        && call.name.equals("glGenBuffers") && call.desc.equals("()I")) {
                    call.owner = SODIUM;
                    call.name = "genBuffer";
                    changed++;
                    continue;
                }
                if (call.getOpcode() == Opcodes.INVOKESTATIC && call.owner.equals("org/lwjgl/opengl/GL")
                        && call.name.equals("getCapabilities") && marker.equals("RedirectSodiumConfigMixin")) {
                    call.owner = SODIUM;
                    call.name = "capabilities";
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