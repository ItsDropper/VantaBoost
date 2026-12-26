package dev.itsdropper.vantaboost.optimization.particle;

import dev.itsdropper.vantaboost.VantaBoost;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;

/**
 * Skips particles in chunk sections Sodium has already found to be hidden.
 *
 * <p>Sodium is optional, so it is reached through method handles. Anything unexpected leaves
 * every particle visible.</p>
 */
public final class SodiumParticleCuller {
    private static final SectionVisibilityMemo MEMO = new SectionVisibilityMemo();
    private static final MethodHandle INSTANCE;
    private static final MethodHandle IS_BOX_VISIBLE;

    static {
        MethodHandle instance = null;
        MethodHandle visible = null;
        try {
            Class<?> renderer = Class.forName("net.caffeinemc.mods.sodium.client.render.SodiumWorldRenderer",
                    false, SodiumParticleCuller.class.getClassLoader());
            MethodHandles.Lookup lookup = MethodHandles.publicLookup();
            instance = lookup.findStatic(renderer, "instanceNullable", MethodType.methodType(renderer))
                    .asType(MethodType.methodType(Object.class));
            visible = lookup.findVirtual(renderer, "isBoxVisible", MethodType.methodType(boolean.class,
                            double.class, double.class, double.class, double.class, double.class, double.class))
                    .asType(MethodType.methodType(boolean.class, Object.class,
                            double.class, double.class, double.class, double.class, double.class, double.class));
        } catch (ClassNotFoundException notInstalled) {
            // Without Sodium there is no section visibility to reuse.
        } catch (ReflectiveOperationException changed) {
            VantaBoost.LOGGER.warn("This Sodium version is not supported by particle culling.", changed);
        }
        INSTANCE = instance;
        IS_BOX_VISIBLE = visible;
    }

    private static Object renderer;

    private SodiumParticleCuller() {
    }

    /** Call before a group of particles is extracted. */
    public static void beginGroup() {
        MEMO.reset();
        renderer = null;
        if (IS_BOX_VISIBLE == null) return;
        try {
            renderer = (Object) INSTANCE.invokeExact();
        } catch (Throwable failure) {
            renderer = null;
        }
    }

    public static boolean isVisible(double x, double y, double z) {
        Object current = renderer;
        if (current == null) return true;
        return MEMO.isVisible(x, y, z, (x1, y1, z1, x2, y2, z2) -> {
            try {
                return (boolean) IS_BOX_VISIBLE.invokeExact(current, x1, y1, z1, x2, y2, z2);
            } catch (Throwable failure) {
                return true;
            }
        });
    }
}
