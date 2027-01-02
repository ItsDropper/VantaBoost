package dev.itsdropper.vantaboost.vulkan.compat;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

import com.mojang.blaze3d.textures.GpuTexture;
import net.minecraft.client.Minecraft;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Forwards Minecraft's backend-neutral lightmap texture to DH once its client
 * rendering wrapper has been bound. DH can initialize that binding after the
 * first LightTexture update, so callers may safely retry this method.
 */
public final class DistantHorizonsLightmapBridge {
    private static final Logger LOGGER = LoggerFactory.getLogger("vantaboost-vulkan");

    private static Object wrapper;
    private static Method setLightmap;
    private static GpuTexture lastLightmap;
    private static boolean loggedSuccess;
    private static boolean loggedFailure;
    private static boolean failed;

    private DistantHorizonsLightmapBridge() {
    }

    /**
     * @return true once the current Minecraft lightmap has been forwarded to DH
     */
    public static synchronized boolean sync() {
        if (failed) {
            return false;
        }

        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level == null || minecraft.gameRenderer == null) {
            return false;
        }

        var lightmapView = minecraft.gameRenderer.lightTexture().getTextureView();
        if (lightmapView == null || lightmapView.isClosed()) {
            return false;
        }
        GpuTexture lightmap = lightmapView.texture();
        if (lightmap == lastLightmap && Boolean.getBoolean("vantaboost.dh.lightmap.bridge")) {
            return true;
        }

        try {
            if (wrapper == null) {
                ClassLoader loader = Minecraft.class.getClassLoader();
                Class<?> injectorType = Class.forName(
                        "com.seibel.distanthorizons.core.dependencyInjection.SingletonInjector", true, loader);
                Class<?> wrapperType = Class.forName(
                        "com.seibel.distanthorizons.common.wrappers.minecraft.MinecraftRenderWrapper", true, loader);

                Field instanceField = injectorType.getDeclaredField("INSTANCE");
                instanceField.setAccessible(true);
                Object injector = instanceField.get(null);
                if (injector == null) {
                    return false;
                }

                Method get = injectorType.getMethod("get", Class.class);
                wrapper = get.invoke(injector, wrapperType);
                if (wrapper == null) {
                    // This is a normal startup state: DH binds its client wrapper
                    // after Minecraft's first lightmap update.
                    return false;
                }
                setLightmap = wrapperType.getMethod("setLightmapGpuTexture", GpuTexture.class);
            }

            setLightmap.invoke(wrapper, lightmap);
            lastLightmap = lightmap;
            System.setProperty("vantaboost.dh.lightmap.bridge", "true");
            if (!loggedSuccess) {
                LOGGER.info("DH lightmap bridge active: forwarded Minecraft GpuTexture directly; skipped GL ID extraction.");
                loggedSuccess = true;
            }
            return true;
        } catch (ReflectiveOperationException | RuntimeException error) {
            failed = true;
            System.clearProperty("vantaboost.dh.lightmap.bridge");
            if (!loggedFailure) {
                LOGGER.error("Could not forward the DH lightmap through its backend-neutral GpuTexture API.", error);
                loggedFailure = true;
            }
            return false;
        }
    }
}
