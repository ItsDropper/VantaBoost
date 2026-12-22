package dev.itsdropper.vantaboost.vulkan.mixin;

import java.util.List;
import java.util.Set;

import net.fabricmc.loader.api.FabricLoader;

import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

/** Attempts Vulkan on every client launch and redirects GL window/state calls when preflight succeeds. */
public final class VkMixinPlugin implements IMixinConfigPlugin {
    private static final Logger LOGGER = LoggerFactory.getLogger("vantaboost-vulkan");
    private static final String SODIUM_SYNC_MIXIN =
            "dev.itsdropper.vantaboost.vulkan.mixin.sodium.SodiumPostRenderMixin";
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

    /**
     * Sodium injects its GL fence callbacks into runTick as calls to generated
     * handler methods. The VantaBoost marker mixin has priority 2000, so its
     * postApply runs after Sodium's default-priority MinecraftMixin has merged.
     * Remove only those two generated calls, preserving every other runTick
     * callback and Sodium's unrelated Minecraft optimizations.
     */
    @Override
    public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
        if (!SODIUM_SYNC_MIXIN.equals(mixinClassName)) {
            return;
        }

        int preRenderCalls = 0;
        int postRenderCalls = 0;
        for (MethodNode method : targetClass.methods) {
            if (!"runTick".equals(method.name)) {
                continue;
            }

            for (AbstractInsnNode instruction = method.instructions.getFirst();
                    instruction != null;) {
                AbstractInsnNode next = instruction.getNext();
                if (instruction instanceof MethodInsnNode call
                        && targetClass.name.equals(call.owner)) {
                    if (call.name.contains("$sodium$preRender")) {
                        method.instructions.remove(call);
                        preRenderCalls++;
                    } else if (call.name.contains("$sodium$postRender")) {
                        method.instructions.remove(call);
                        postRenderCalls++;
                    }
                }
                instruction = next;
            }
        }

        if (preRenderCalls != 1 || postRenderCalls != 1) {
            throw new IllegalStateException("Expected to remove exactly one Sodium GL sync callback "
                    + "from Minecraft.runTick, but found preRender=" + preRenderCalls
                    + ", postRender=" + postRenderCalls
                    + ". Refusing to start Vulkan with an unpatched Sodium mixin.");
        }

        LOGGER.info("Disabled Sodium's two OpenGL-only runTick fence callbacks for Vulkan; "
                + "all other Sodium hooks remain active and Vulkan uses its timeline semaphore for submission lifetime.");
    }

    @Override public String getRefMapperConfig() { return null; }
    @Override public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {}
    @Override public List<String> getMixins() { return null; }
    @Override public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {}
}
