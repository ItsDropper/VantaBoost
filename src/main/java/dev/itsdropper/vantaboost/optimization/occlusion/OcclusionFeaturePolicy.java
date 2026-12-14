package dev.itsdropper.vantaboost.optimization.occlusion;

/**
 * Shared default-on/force-disable policy for conservative occlusion features.
 */
public final class OcclusionFeaturePolicy {
    private OcclusionFeaturePolicy() {
    }

    public static boolean isEnabled(boolean enabledByDefault, boolean explicitlyEnabled, boolean explicitlyDisabled) {
        return (enabledByDefault || explicitlyEnabled) && !explicitlyDisabled;
    }
}
