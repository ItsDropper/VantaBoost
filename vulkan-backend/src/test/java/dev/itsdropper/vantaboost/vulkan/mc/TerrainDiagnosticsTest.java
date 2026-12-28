package dev.itsdropper.vantaboost.vulkan.mc;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Map;

import org.junit.jupiter.api.Test;

class TerrainDiagnosticsTest {

    @Test
    void reasonsAreCountedPerPathAndClearedAfterReading() {
        TerrainDiagnostics.drainReasons();
        TerrainDiagnostics.record("gpu_mesh", "mesh_path_active", 4);
        TerrainDiagnostics.record("indexed", "gpu_mesh_path_disabled", 2);
        TerrainDiagnostics.record("indexed", new String("gpu_mesh_path_disabled"), 2);
        assertEquals(Map.of("gpu_mesh:mesh_path_active", 1, "indexed:gpu_mesh_path_disabled", 2),
                TerrainDiagnostics.drainReasons());
        assertEquals(Map.of(), TerrainDiagnostics.drainReasons());
    }
}
