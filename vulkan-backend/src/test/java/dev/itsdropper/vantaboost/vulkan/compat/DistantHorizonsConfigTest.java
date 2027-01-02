package dev.itsdropper.vantaboost.vulkan.compat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DistantHorizonsConfigTest {
    @TempDir
    Path temporaryDirectory;

    @Test
    void forcesOnlyTheRenderingApiInTheExperimentalSectionAndRestoresIt() throws IOException {
        Path config = temporaryDirectory.resolve("DistantHorizons.toml");
        Files.writeString(config, """
                [client]
                renderingApi = "DO_NOT_TOUCH"

                [client.advanced.graphics.experimental]
                ignoredDimensionCsv = ""
                renderingApi = "AUTO" # user's selection
                renderingEngine = "AUTO"
                """);

        assertTrue(DistantHorizonsConfig.enableBlaze3dApi(config));
        String enabled = Files.readString(config);
        assertTrue(enabled.contains("renderingApi = \"BLAZE_3D\" # user's selection"));
        assertTrue(enabled.contains("renderingEngine = \"AUTO\""));
        assertTrue(enabled.contains("[client]\nrenderingApi = \"DO_NOT_TOUCH\""));

        DistantHorizonsConfig.restore(config);
        String restored = Files.readString(config);
        assertTrue(restored.contains("renderingApi = \"AUTO\" # user's selection"));
        assertTrue(restored.contains("renderingEngine = \"AUTO\""));
        assertFalse(Files.exists(config.resolveSibling("DistantHorizons.toml.vantaboost-rendering-api.bak")));
    }

    @Test
    void createsMinimalConfigAndRemovesOnlyItsInsertedKeyOnRestore() throws IOException {
        Path config = temporaryDirectory.resolve("DistantHorizons.toml");

        assertTrue(DistantHorizonsConfig.enableBlaze3dApi(config));
        assertEquals("\"BLAZE_3D\"", DistantHorizonsConfig.readRenderingApi(config));

        DistantHorizonsConfig.restore(config);
        assertEquals(null, DistantHorizonsConfig.readRenderingApi(config));
        assertTrue(Files.readString(config).contains("[client.advanced.graphics.experimental]"));
    }

    @Test
    void insertsIntoAnExistingExperimentalSectionWithoutChangingItsOtherKeys() throws IOException {
        Path config = temporaryDirectory.resolve("DistantHorizons.toml");
        Files.writeString(config, """
                [client.advanced.graphics.experimental]
                ignoredDimensionCsv = ""

                [client.advanced.graphics.genericRendering]
                enableCloudRendering = true
                """);

        DistantHorizonsConfig.enableBlaze3dApi(config);
        String enabled = Files.readString(config);
        assertTrue(enabled.contains("ignoredDimensionCsv = \"\""));
        assertTrue(enabled.contains("renderingApi = \"BLAZE_3D\""));
        assertTrue(enabled.contains("[client.advanced.graphics.genericRendering]"));

        DistantHorizonsConfig.restore(config);
        String restored = Files.readString(config);
        assertFalse(restored.contains("renderingApi ="));
        assertTrue(restored.contains("enableCloudRendering = true"));
    }

    @Test
    void leavesAnExplicitUserBlaze3dChoiceAlone() throws IOException {
        Path config = temporaryDirectory.resolve("DistantHorizons.toml");
        Files.writeString(config, """
                [client.advanced.graphics.experimental]
                renderingApi = "BLAZE_3D"
                """);

        assertTrue(DistantHorizonsConfig.enableBlaze3dApi(config));
        DistantHorizonsConfig.restore(config);
        assertEquals("\"BLAZE_3D\"", DistantHorizonsConfig.readRenderingApi(config));
        assertFalse(Files.exists(config.resolveSibling("DistantHorizons.toml.vantaboost-rendering-api.bak")));
    }

    @Test
    void doesNotOverwriteAUserEditMadeAfterTheVantaBoostOverride() throws IOException {
        Path config = temporaryDirectory.resolve("DistantHorizons.toml");
        Files.writeString(config, """
                [client.advanced.graphics.experimental]
                renderingApi = "AUTO"
                """);

        DistantHorizonsConfig.enableBlaze3dApi(config);
        Files.writeString(config, """
                [client.advanced.graphics.experimental]
                renderingApi = "OPEN_GL"
                """);

        DistantHorizonsConfig.restore(config);
        assertEquals("\"OPEN_GL\"", DistantHorizonsConfig.readRenderingApi(config));
    }

    @Test
    void refreshesTheSavedValueWhenTheUserChangesItBetweenVantaBoostLaunches() throws IOException {
        Path config = temporaryDirectory.resolve("DistantHorizons.toml");
        Files.writeString(config, """
                [client.advanced.graphics.experimental]
                renderingApi = "AUTO"
                """);

        DistantHorizonsConfig.enableBlaze3dApi(config);
        assertEquals("\"BLAZE_3D\"", DistantHorizonsConfig.readRenderingApi(config));

        // Simulate an explicit user edit while VantaBoost is not running.
        Files.writeString(config, """
                [client.advanced.graphics.experimental]
                renderingApi = "OPEN_GL"
                """);

        DistantHorizonsConfig.enableBlaze3dApi(config);
        DistantHorizonsConfig.restore(config);

        assertEquals("\"OPEN_GL\"", DistantHorizonsConfig.readRenderingApi(config));
    }

    @Test
    void rejectsAmbiguousDuplicateSettingsInsteadOfEditingTheWrongOne() throws IOException {
        Path config = temporaryDirectory.resolve("DistantHorizons.toml");
        Files.writeString(config, """
                [client.advanced.graphics.experimental]
                renderingApi = "AUTO"
                renderingApi = "OPEN_GL"
                """);

        assertThrows(IOException.class, () -> DistantHorizonsConfig.enableBlaze3dApi(config));
    }
}
