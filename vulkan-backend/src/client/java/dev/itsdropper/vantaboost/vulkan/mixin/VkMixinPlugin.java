package dev.itsdropper.vantaboost.vulkan.mixin;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import dev.itsdropper.vantaboost.vulkan.compat.DistantHorizonsConfig;
import net.fabricmc.loader.api.FabricLoader;

import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.MixinEnvironment;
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
    private boolean distantHorizonsLoaded;
    private Path distantHorizonsConfigPath;
    private boolean dhMixinRemovalChecked;
    private boolean dhMixinRemoved;

    @Override public void onLoad(String mixinPackage) {
        FabricLoader loader = FabricLoader.getInstance();
        boolean irisLoaded = loader.isModLoaded("iris");
        boolean distantHorizonsLoaded = loader.isModLoaded("distanthorizons");
        this.distantHorizonsLoaded = distantHorizonsLoaded;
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
        this.distantHorizonsConfigPath = dhConfig;
        if (distantHorizonsLoaded && !irisLoaded && dhVersionSupported
                && VulkanCompatibility.isSodiumVersionAllowed(sodiumVersion)) {
            try {
                dhBlaze3dApiConfigured = DistantHorizonsConfig.enableBlaze3dApi(dhConfig);
                if (dhBlaze3dApiConfigured) {
                    LOGGER.info("Distant Horizons 3.5.0 Blaze3D API selected. Its OpenGL-only lightmap injection will be replaced during ordered Mixin preparation.");
                }
            } catch (IOException error) {
                dhBlaze3dApiConfigured = false;
                try {
                    DistantHorizonsConfig.restore(dhConfig);
                } catch (IOException restoreError) {
                    error.addSuppressed(restoreError);
                }
                LOGGER.error("Could not configure Distant Horizons' Vulkan lightmap bridge; keeping Minecraft on OpenGL.", error);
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

        if (enabled && distantHorizonsLoaded) {
            LOGGER.info("DH Vulkan integration prepared. VantaBoost's Mixin config priority ensures the original GL-only DH lightmap hook can be replaced before DH's config is prepared.");
        }
        if (enabled && System.getProperty("org.lwjgl.system.stackSize") == null) {
            System.setProperty("org.lwjgl.system.stackSize", "512");
        }
    }

    @Override public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        // Mixin selects every config first, then prepares them in ascending priority
        // order. Our config is priority 900, ahead of DH's default priority, so this
        // callback runs before DH's config parses its declared mixin lists.
        if (enabled && distantHorizonsLoaded && !dhMixinRemovalChecked) {
            dhMixinRemovalChecked = true;
            dhMixinRemoved = removeDistantHorizonsLightTextureMixin();
            if (!dhMixinRemoved) {
                enabled = false;
                try {
                    DistantHorizonsConfig.restore(distantHorizonsConfigPath);
                } catch (IOException error) {
                    LOGGER.error("Could not restore Distant Horizons config after bridge setup failed.", error);
                }
                LOGGER.error("Could not remove DH's OpenGL-only MixinLightTexture before its config was prepared; disabling every VantaBoost Vulkan mixin and restoring the original DH config.");
            }
        }

        if (!enabled) return false;
        if (mixinClassName.endsWith(".DistantHorizonsLightTextureMixin")) {
            return distantHorizonsLoaded && dhMixinRemoved;
        }
        return !mixinClassName.contains(".mixin.sodium.") || FabricLoader.getInstance().isModLoaded("sodium");
    }

    /**
     * Removes only DH's Fabric LightTexture mixin, which performs an unconditional
     * GlTexture cast before also forwarding the same texture through the generic
     * GpuTexture API. VantaBoost replaces that handler with a backend-neutral one.
     *
     * This mirrors DH's VulkanMod compatibility extension's supported approach
     * for removing individual conflicting DH mixins before application.
     */
    private static boolean removeDistantHorizonsLightTextureMixin() {
        boolean foundDhConfig = false;
        boolean removed = false;
        try {
            // MixinProcessor.selectConfigs() consumes Mixins.getConfigs() before it
            // calls config.prepare(). At this callback the configs are therefore in
            // MixinProcessor.pendingConfigs, not the public global registration set.
            Object transformer = MixinEnvironment.getCurrentEnvironment().getActiveTransformer();
            if (transformer == null) {
                LOGGER.warn("DH Vulkan bridge: Mixin transformer is not active yet.");
                return false;
            }
            Object processor = readDeclaredField(transformer, "processor");
            Object pendingConfigs = processor == null ? null : readDeclaredField(processor, "pendingConfigs");
            if (!(pendingConfigs instanceof List<?> configs)) {
                LOGGER.warn("DH Vulkan bridge: could not inspect MixinProcessor.pendingConfigs.");
                return false;
            }

            for (Object mixinConfig : configs) {
                String configName = String.valueOf(mixinConfig);
                if (!configName.toLowerCase(java.util.Locale.ROOT).contains("distanthorizons")) {
                    continue;
                }
                foundDhConfig = true;

                for (Class<?> type = mixinConfig.getClass(); type != null; type = type.getSuperclass()) {
                    for (java.lang.reflect.Field field : type.getDeclaredFields()) {
                        if (!List.class.isAssignableFrom(field.getType())) {
                            continue;
                        }
                        field.setAccessible(true);
                        Object value = field.get(mixinConfig);
                        if (!(value instanceof List<?> list)) {
                            continue;
                        }
                        for (Object entry : List.copyOf(list)) {
                            if (entry instanceof String name
                                    && (name.equals("client.MixinLightTexture")
                                    || name.endsWith(".client.MixinLightTexture"))) {
                                @SuppressWarnings("unchecked")
                                List<Object> mutable = (List<Object>) list;
                                if (mutable.remove(entry)) {
                                    removed = true;
                                    LOGGER.info("DH Vulkan bridge: removed {} from pending config {} before it was prepared.", name, configName);
                                }
                            }
                        }
                    }
                }
            }
        } catch (ReflectiveOperationException | RuntimeException error) {
            LOGGER.error("DH Vulkan bridge: could not remove the OpenGL-only MixinLightTexture injection from pending configs.", error);
            return false;
        }

        if (!foundDhConfig) {
            LOGGER.warn("DH Vulkan bridge: Distant Horizons config is not in MixinProcessor.pendingConfigs; refusing Vulkan selection.");
            return false;
        }
        if (!removed) {
            LOGGER.warn("DH Vulkan bridge: could not find/remove client.MixinLightTexture in Distant Horizons' pending config.");
        }
        return removed;
    }

    private static Object readDeclaredField(Object owner, String name) throws ReflectiveOperationException {
        for (Class<?> type = owner.getClass(); type != null; type = type.getSuperclass()) {
            try {
                java.lang.reflect.Field field = type.getDeclaredField(name);
                field.setAccessible(true);
                return field.get(owner);
            } catch (NoSuchFieldException ignored) {
            }
        }
        return null;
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
