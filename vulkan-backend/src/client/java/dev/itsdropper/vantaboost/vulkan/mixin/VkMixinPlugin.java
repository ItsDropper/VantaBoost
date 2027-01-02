package dev.itsdropper.vantaboost.vulkan.mixin;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import dev.itsdropper.vantaboost.vulkan.compat.DistantHorizonsConfig;
import net.fabricmc.loader.api.FabricLoader;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.FieldInsnNode;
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
        if (distantHorizonsLoaded && Boolean.getBoolean("vantaboost.dhSmoke")) {
            dumpDistantHorizonsLightTextureMixin();
        }

        String sodiumVersion = loader.getModContainer("sodium")
                .map(container -> container.getMetadata().getVersion().getFriendlyString())
                .orElse(null);

        String distantHorizonsVersion = loader.getModContainer("distanthorizons")
                .map(container -> container.getMetadata().getVersion().getFriendlyString())
                .orElse(null);
        boolean dhVersionSupported = !distantHorizonsLoaded
                || VulkanCompatibility.isSupportedDistantHorizonsVersion(distantHorizonsVersion);
        boolean dhBlaze3dApiConfigured = !distantHorizonsLoaded;
        Path dhConfig = loader.getConfigDir().resolve("DistantHorizons.toml");
        if (distantHorizonsLoaded && !irisLoaded && dhVersionSupported
                && VulkanCompatibility.isSodiumVersionAllowed(sodiumVersion)) {
            try {
                dhBlaze3dApiConfigured = DistantHorizonsConfig.enableBlaze3dApi(dhConfig);
                if (dhBlaze3dApiConfigured) {
                    LOGGER.info("Distant Horizons detected: selected renderingApi=BLAZE_3D for Minecraft 1.21.11. DH will use Minecraft's backend-neutral Blaze3D GPU API.");
                }
            } catch (IOException error) {
                dhBlaze3dApiConfigured = false;
                LOGGER.error("Could not select Distant Horizons' Blaze3D rendering API; keeping Minecraft on OpenGL to avoid its GlTexture/Vulkan texture cast.", error);
            }
        } else {
            try {
                DistantHorizonsConfig.restore(dhConfig);
            } catch (IOException error) {
                LOGGER.warn("Could not restore the user's original Distant Horizons renderingApi setting", error);
            }
        }

        enabled = VulkanCompatibility.isBackendAllowed(
                irisLoaded, distantHorizonsLoaded, dhVersionSupported, dhBlaze3dApiConfigured, sodiumVersion);

        if (irisLoaded) {
            LOGGER.info("Iris detected: keeping Minecraft on OpenGL so Iris shader packs remain available; Vulkan backend redirects are disabled.");
        } else if (distantHorizonsLoaded && !dhVersionSupported) {
            LOGGER.warn("Distant Horizons {} has not been validated with VantaBoost Vulkan. Only DH 3.5.0 is currently enabled for this integration; keeping Minecraft on OpenGL.", distantHorizonsVersion);
        } else if (distantHorizonsLoaded && !dhBlaze3dApiConfigured) {
            LOGGER.warn("Distant Horizons' Blaze3D rendering API could not be configured. Keeping Minecraft on OpenGL.");
        } else if (sodiumVersion == null) {
            LOGGER.info("Sodium is not installed: Vulkan terrain integration is unavailable. Keeping Minecraft on OpenGL.");
        } else if (!VulkanCompatibility.isSodiumVersionAllowed(sodiumVersion)) {
            LOGGER.warn("Unsupported Sodium version {} (VantaBoost Vulkan supports Sodium 0.8.12 to 0.8.15 on 1.21.11). Keeping Minecraft on OpenGL.", sodiumVersion);
        } else if (distantHorizonsLoaded) {
            LOGGER.info("Distant Horizons Blaze3D compatibility is enabled; VantaBoost may now select its Vulkan GpuDevice.");
        }

        if (enabled && System.getProperty("org.lwjgl.system.stackSize") == null) {
            System.setProperty("org.lwjgl.system.stackSize", "512");
        }
    }

    /**
     * Dumps the exact DH 3.5.0 mixin bytecode responsible for the Vulkan lightmap
     * crash. This is diagnostic-only and runs only in the dedicated DH smoke test.
     */
    private static void dumpDistantHorizonsLightTextureMixin() {
        String resource = "com/seibel/distanthorizons/fabric/mixins/client/MixinLightTexture.class";
        try (InputStream stream = VkMixinPlugin.class.getClassLoader().getResourceAsStream(resource)) {
            if (stream == null) {
                LOGGER.error("DH bytecode diagnostic: resource not found: {}", resource);
                return;
            }

            ClassNode type = new ClassNode();
            new ClassReader(stream).accept(type, ClassReader.SKIP_DEBUG);
            LOGGER.info("DH bytecode diagnostic: class={} methods={}", type.name, type.methods.size());
            for (MethodNode method : type.methods) {
                LOGGER.info("DH bytecode diagnostic: method {}{}", method.name, method.desc);
                for (AbstractInsnNode instruction : method.instructions) {
                    if (instruction instanceof TypeInsnNode cast && cast.getOpcode() == Opcodes.CHECKCAST) {
                        LOGGER.info("DH bytecode diagnostic: {}{} CHECKCAST {}", method.name, method.desc, cast.desc);
                    } else if (instruction instanceof MethodInsnNode call) {
                        LOGGER.info("DH bytecode diagnostic: {}{} INVOKE {}.{}{}", method.name, method.desc,
                                call.owner, call.name, call.desc);
                    } else if (instruction instanceof FieldInsnNode field) {
                        LOGGER.info("DH bytecode diagnostic: {}{} FIELD {}.{}:{}", method.name, method.desc,
                                field.owner, field.name, field.desc);
                    }
                }
            }
        } catch (IOException error) {
            LOGGER.error("DH bytecode diagnostic failed to read {}", resource, error);
        } catch (RuntimeException error) {
            LOGGER.error("DH bytecode diagnostic failed to parse {}", resource, error);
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
