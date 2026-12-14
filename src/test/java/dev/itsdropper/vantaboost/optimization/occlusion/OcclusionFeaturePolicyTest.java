package dev.itsdropper.vantaboost.optimization.occlusion;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OcclusionFeaturePolicyTest {
    @Test
    void conservativeFeaturesAreEnabledByDefault() {
        assertTrue(OcclusionFeaturePolicy.isEnabled(true, false, false));
    }

    @Test
    void explicitOptInCanEnableAnOtherwiseDisabledFeature() {
        assertTrue(OcclusionFeaturePolicy.isEnabled(false, true, false));
    }

    @Test
    void explicitDisableOverridesDefaultAndOptIn() {
        assertFalse(OcclusionFeaturePolicy.isEnabled(true, true, true));
    }

    @Test
    void explicitlyDisabledFeatureStaysOffWithoutOptIn() {
        assertFalse(OcclusionFeaturePolicy.isEnabled(false, false, true));
    }
}
