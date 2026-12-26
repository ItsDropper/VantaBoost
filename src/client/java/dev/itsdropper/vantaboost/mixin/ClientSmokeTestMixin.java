package dev.itsdropper.vantaboost.mixin;

import dev.itsdropper.vantaboost.optimization.occlusion.OcclusionFeaturePolicy;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * CI-only startup probe. It is inert in normal launches and exits after forcing
 * the optimization targets and renderer name-tag invokers through the Mixin transformer.
 */
@Mixin(Minecraft.class)
public abstract class ClientSmokeTestMixin {
    @Unique
    private boolean vantaboost$smokeChecked;

    @Unique
    private int vantaboost$completedRunTicks;

    @Inject(method = "runTick", at = @At("HEAD"))
    private void vantaboost$verifyPreviousRunTickCompleted(boolean tick, CallbackInfo ci) {
        if (!Boolean.getBoolean("vantaboost.ciSmoke")
                || !Boolean.getBoolean("vantaboost.vulkan")) {
            return;
        }

        // Force the exact Sodium buffer-construction path that terrain setup uses.
        // This runs only in the dedicated Sodium + Vulkan CI smoke launch.
        if (vantaboost$completedRunTicks == 0) {
            vantaboost$verifySodiumBufferBridge(Minecraft.class.getClassLoader());
        }

        // Reaching the next runTick HEAD proves the previous RETURN callbacks
        // completed, including Sodium's post-render synchronization callback.
        if (++vantaboost$completedRunTicks >= 2) {
            System.out.println("VantaBoost Sodium/Vulkan runTick smoke test passed after "
                    + (vantaboost$completedRunTicks - 1) + " completed runTick return");
            Runtime.getRuntime().halt(0);
        }
    }

    @Unique
    private static void vantaboost$verifySodiumBufferBridge(ClassLoader classLoader) {
        try {
            Class<?> boot = Class.forName(
                    "dev.itsdropper.vantaboost.vulkan.VkBoot", true, classLoader);
            Object device = boot.getMethod("device").invoke(null);
            if (device == null) {
                throw new IllegalStateException("Vulkan smoke launch has no active VkGpuDevice");
            }

            // Loading SodiumConfigBuilder applies the exact mixin used by Video Settings.
            // Its capability provider must not ask LWJGL for a current GL context on Vulkan.
            Class.forName(
                    "net.caffeinemc.mods.sodium.client.gui.SodiumConfigBuilder", true, classLoader);

            Class<?> factory = Class.forName(
                    "dev.itsdropper.vantaboost.vulkan.VkSodium", true, classLoader);
            Object capabilities = factory.getMethod("capabilities").invoke(null);
            if (capabilities == null) {
                throw new IllegalStateException("Sodium Vulkan capability provider returned null");
            }

            Object sodiumDevice = factory.getMethod("createRenderDevice").invoke(null);
            Class<?> renderDeviceApi = Class.forName(
                    "net.caffeinemc.mods.sodium.client.gl.device.RenderDevice", false, classLoader);
            Object commands = renderDeviceApi.getMethod("createCommandList").invoke(sodiumDevice);
            Class<?> commandListApi = Class.forName(
                    "net.caffeinemc.mods.sodium.client.gl.device.CommandList", false, classLoader);
            Object buffer = commandListApi.getMethod("createMutableBuffer").invoke(commands);
            if (buffer == null) {
                throw new IllegalStateException("Sodium Vulkan adapter returned a null mutable buffer");
            }

            System.out.println("VantaBoost Sodium/Vulkan video-settings capability smoke test passed");
            System.out.println("VantaBoost Sodium/Vulkan GlBuffer construction smoke test passed");
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException(
                    "Sodium/Vulkan buffer bridge failed before terrain initialization", exception);
        }
    }

    @Inject(method = "tick()V", at = @At("TAIL"))
    private void vantaboost$runClientMixinSmokeTest(CallbackInfo ci) {
        if (vantaboost$smokeChecked) {
            return;
        }
        vantaboost$smokeChecked = true;

        if (!Boolean.getBoolean("vantaboost.ciSmoke")) {
            return;
        }

        ClassLoader classLoader = Minecraft.class.getClassLoader();
        try {
            Class<?> keyboardHandler = Class.forName(
                    "net.minecraft.client.KeyboardHandler", false, classLoader);
            Class<?> livingRenderer = Class.forName(
                    "net.minecraft.client.renderer.entity.LivingEntityRenderer", false, classLoader);
            Class<?> mobRenderer = Class.forName(
                    "net.minecraft.client.renderer.entity.MobRenderer", false, classLoader);
            Class<?> entityRenderer = Class.forName(
                    "net.minecraft.client.renderer.entity.EntityRenderer", false, classLoader);
            Class<?> clientLevel = Class.forName(
                    "net.minecraft.client.multiplayer.ClientLevel", false, classLoader);
            Class<?> blockEntityDispatcher = Class.forName(
                    "net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher", false, classLoader);
            Class<?> levelRenderer = Class.forName(
                    "net.minecraft.client.renderer.LevelRenderer", false, classLoader);
            Class<?> particleEngine = Class.forName(
                    "net.minecraft.client.particle.ParticleEngine", false, classLoader);
            Class<?> quadParticleGroup = Class.forName(
                    "net.minecraft.client.particle.QuadParticleGroup", false, classLoader);

            boolean entityOcclusionEnabled = OcclusionFeaturePolicy.isEnabled(
                    true,
                    Boolean.getBoolean("vantaboost.enableEntityOcclusion"),
                    Boolean.getBoolean("vantaboost.disableEntityOcclusion"));
            boolean blockEntityOcclusionEnabled = OcclusionFeaturePolicy.isEnabled(
                    true,
                    Boolean.getBoolean("vantaboost.enableBlockEntityOcclusion"),
                    Boolean.getBoolean("vantaboost.disableBlockEntityOcclusion"));
            boolean particleProfilerEnabled = Boolean.getBoolean("vantaboost.profileParticleExtraction");
            boolean anyOcclusionEnabled = entityOcclusionEnabled || blockEntityOcclusionEnabled;

            assertInterface(livingRenderer,
                    "dev.itsdropper.vantaboost.mixin.LivingEntityRendererNameTagInvoker",
                    entityOcclusionEnabled);
            assertInterface(mobRenderer,
                    "dev.itsdropper.vantaboost.mixin.MobRendererNameTagInvoker",
                    entityOcclusionEnabled);

            assertHandler(Minecraft.class, "vantaboost$beginFrameCapture", true);
            assertHandler(Minecraft.class, "vantaboost$endFrameCapture", true);
            assertHandler(keyboardHandler, "vantaboost$toggleFrameCapture", true);
            assertHandler(entityRenderer, "vantaboost$applyEntityOcclusion", entityOcclusionEnabled);
            assertHandler(clientLevel, "vantaboost$invalidateAfterBlockChange", anyOcclusionEnabled);
            assertHandler(clientLevel, "vantaboost$invalidateAfterVerifiedBlockState", anyOcclusionEnabled);
            assertHandler(clientLevel, "vantaboost$invalidateAfterPredictedBlockState", anyOcclusionEnabled);
            assertHandler(clientLevel, "vantaboost$invalidateAfterSectionActivation", anyOcclusionEnabled);
            assertHandler(clientLevel, "vantaboost$invalidateAfterChunkLoad", anyOcclusionEnabled);
            assertHandler(clientLevel, "vantaboost$invalidateAfterChunkUnload", anyOcclusionEnabled);
            assertHandler(blockEntityDispatcher, "vantaboost$applyBlockEntityOcclusion",
                    blockEntityOcclusionEnabled);
            assertHandler(levelRenderer, "vantaboost$trackMainEntityExtraction", entityOcclusionEnabled);
            assertHandler(levelRenderer, "vantaboost$trackBlockEntityExtraction", blockEntityOcclusionEnabled);
            assertHandler(particleEngine, "vantaboost$beginParticleExtraction", particleProfilerEnabled);
            assertHandler(particleEngine, "vantaboost$endParticleExtraction", particleProfilerEnabled);
            assertHandler(quadParticleGroup, "vantaboost$beginQuadParticleExtraction", particleProfilerEnabled);
            assertHandler(quadParticleGroup, "vantaboost$endQuadParticleExtraction", particleProfilerEnabled);
            assertHandler(quadParticleGroup, "vantaboost$recordParticleFrustumResult", particleProfilerEnabled);
            assertHandler(quadParticleGroup, "vantaboost$cullHiddenParticle",
                    !Boolean.getBoolean("vantaboost.disableParticleCulling"));
        } catch (ClassNotFoundException exception) {
            throw new IllegalStateException("Could not load VantaBoost mixin smoke-test targets", exception);
        }

        System.out.println("VantaBoost mixin smoke test passed");
        if (!Boolean.getBoolean("vantaboost.vulkan")) {
            Runtime.getRuntime().halt(0);
        }
    }

    @Unique
    private static void assertInterface(Class<?> target, String interfaceName, boolean expected) {
        boolean present = implementsInterfaceNamed(target, interfaceName);
        if (present != expected) {
            throw new IllegalStateException(
                    "Mixin interface application state did not match feature state for "
                            + target.getName() + ": " + interfaceName);
        }
    }

    @Unique
    private static boolean implementsInterfaceNamed(Class<?> type, String interfaceName) {
        if (type == null) {
            return false;
        }
        for (Class<?> implemented : type.getInterfaces()) {
            if (implemented.getName().equals(interfaceName)
                    || implementsInterfaceNamed(implemented, interfaceName)) {
                return true;
            }
        }
        return implementsInterfaceNamed(type.getSuperclass(), interfaceName);
    }

    @Unique
    private static void assertHandler(Class<?> target, String handlerName, boolean expected) {
        for (var method : target.getDeclaredMethods()) {
            if (method.getName().contains(handlerName)) {
                if (!expected) {
                    throw new IllegalStateException(
                            "Disabled VantaBoost mixin handler was still merged into "
                                    + target.getName() + ": " + handlerName);
                }
                return;
            }
        }
        if (expected) {
            throw new IllegalStateException(
                    "Expected VantaBoost mixin handler was not merged into " + target.getName()
                            + ": " + handlerName);
        }
    }
}
