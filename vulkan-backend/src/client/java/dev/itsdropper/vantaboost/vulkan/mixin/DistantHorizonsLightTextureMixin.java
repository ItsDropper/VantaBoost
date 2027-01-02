package dev.itsdropper.vantaboost.vulkan.mixin;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

import com.mojang.blaze3d.textures.GpuTexture;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LightTexture;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Backend-neutral replacement for DH 3.5.0's Fabric MixinLightTexture.
 *
 * DH's original handler casts the Minecraft lightmap to GlTexture to obtain a
 * GL id, then forwards the same resource as GpuTexture. VantaBoost has no GL
 * texture IDs. The Blaze3D path only needs the second operation, so forward the
 * actual GPU texture to MinecraftRenderWrapper without performing the cast.
 */
@Mixin(LightTexture.class)
public abstract class DistantHorizonsLightTextureMixin {
    @Unique
    private static final Logger VANTABOOST_LOGGER = LoggerFactory.getLogger("vantaboost-vulkan");

    @Unique
    private static boolean vantaboost$loggedSuccess;

    @Unique
    private static boolean vantaboost$loggedFailure;

    @Inject(method = "updateLightTexture", at = @At("TAIL"), require = 1)
    private void vantaboost$syncGpuLightmap(float partialTick, CallbackInfo ci) {
        try {
            var lightmapView = Minecraft.getInstance().gameRenderer.lightTexture().getTextureView();
            if (lightmapView == null || lightmapView.isClosed()) {
                throw new IllegalStateException("Minecraft lightmap texture view is not available");
            }
            GpuTexture lightmap = lightmapView.texture();

            ClassLoader loader = LightTexture.class.getClassLoader();
            Class<?> injectorType = Class.forName(
                    "com.seibel.distanthorizons.core.dependencyInjection.SingletonInjector", true, loader);
            Class<?> wrapperType = Class.forName(
                    "com.seibel.distanthorizons.common.wrappers.minecraft.MinecraftRenderWrapper", true, loader);

            Field instanceField = injectorType.getDeclaredField("INSTANCE");
            instanceField.setAccessible(true);
            Object injector = instanceField.get(null);
            if (injector == null) {
                throw new IllegalStateException("Distant Horizons SingletonInjector is not initialized");
            }

            Method get = injectorType.getMethod("get", Class.class);
            Object wrapper = get.invoke(injector, wrapperType);
            if (wrapper == null) {
                throw new IllegalStateException("Distant Horizons MinecraftRenderWrapper is not bound");
            }

            Method setLightmap = wrapperType.getMethod("setLightmapGpuTexture", GpuTexture.class);
            setLightmap.invoke(wrapper, lightmap);
            System.setProperty("vantaboost.dh.lightmap.bridge", "true");

            if (!vantaboost$loggedSuccess) {
                VANTABOOST_LOGGER.info("DH lightmap bridge active: forwarded Minecraft GpuTexture directly; skipped GL ID extraction.");
                vantaboost$loggedSuccess = true;
            }
        } catch (ReflectiveOperationException | RuntimeException error) {
            System.clearProperty("vantaboost.dh.lightmap.bridge");
            if (!vantaboost$loggedFailure) {
                VANTABOOST_LOGGER.error("Could not forward the DH lightmap through its backend-neutral GpuTexture API.", error);
                vantaboost$loggedFailure = true;
            }
        }
    }
}
