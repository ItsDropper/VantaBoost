package dev.itsdropper.vantaboost.vulkan.mc;

/**
 * Runtime switches exposed through Vanta Client. Defaults are performance-oriented;
 * changing the mesh path takes effect on subsequent terrain submissions.
 */
public final class VantaBoostSettings {
    private static volatile boolean gpuMeshPath = true;

    private VantaBoostSettings() {}

    public static boolean gpuMeshPath() {
        return gpuMeshPath;
    }

    public static void setGpuMeshPath(boolean enabled) {
        gpuMeshPath = enabled;
    }
}
