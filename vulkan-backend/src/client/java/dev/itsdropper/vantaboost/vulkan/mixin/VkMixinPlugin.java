package dev.itsdropper.vantaboost.vulkan.mixin;

import java.util.List;
import java.util.Set;

import net.fabricmc.loader.api.FabricLoader;

import org.objectweb.asm.tree.ClassNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

/** Attempts Vulkan on every client launch and redirects GL window/state calls when preflight succeeds. */
public final class VkMixinPlugin implements IMixinConfigPlugin {
    private static final Logger LOGGER = LoggerFactory.getLogger("vantaboost-vulkan");
    private boolean enabled;

    @Override public void onLoad(String mixinPackage) {
        FabricLoader loader = FabricLoader.getInstance();
        boolean irisLoaded = loader.isModLoaded("iris");
        String sodiumVersion = loader.getModContainer("sodium")
                .map(container -> container.getMetadata().getVersion().getFriendlyString())
                .orElse(null);
        enabled = VulkanCompatibility.isBackendAllowed(irisLoaded, sodiumVersion);
        if (irisLoaded) {
            LOGGER.info("Iris detected: keeping Minecraft on OpenGL so Iris shader packs remain available; Vulkan backend redirects are disabled.");
        } else if (sodiumVersion != null && !enabled) {
            LOGGER.warn("Sodium {} is installed: the Vulkan terrain adapter supports only Sodium 0.8.11 on this Minecraft version. Keeping Minecraft on OpenGL.", sodiumVersion);
        }
        if (enabled && System.getProperty("org.lwjgl.system.stackSize") == null) {
            System.setProperty("org.lwjgl.system.stackSize", "512");
        }
    }

    @Override public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        return enabled && (!mixinClassName.contains(".mixin.sodium.") || FabricLoader.getInstance().isModLoaded("sodium"));
    }

    @Override public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {}
    @Override public String getRefMapperConfig() { return null; }
    @Override public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {}
    @Override public List<String> getMixins() { return null; }
    @Override public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {}
}