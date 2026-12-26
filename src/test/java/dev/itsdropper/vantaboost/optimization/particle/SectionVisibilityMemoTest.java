package dev.itsdropper.vantaboost.optimization.particle;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class SectionVisibilityMemoTest {
    private final List<double[]> queries = new ArrayList<>();
    private final SectionVisibilityMemo memo = new SectionVisibilityMemo();

    private boolean ask(double x, double y, double z, boolean answer) {
        return memo.isVisible(x, y, z, (x1, y1, z1, x2, y2, z2) -> {
            queries.add(new double[]{x1, y1, z1, x2, y2, z2});
            return answer;
        });
    }

    @Test
    void particlesInTheSameSectionShareOneQuery() {
        assertFalse(ask(8, 8, 8, false));
        assertFalse(ask(9, 7, 10, true));

        assertEquals(1, queries.size());
        assertArrayEquals(new double[]{0.5, 0.5, 0.5, 15.5, 15.5, 15.5}, queries.get(0));
    }

    @Test
    void aParticleNearABoundaryAlsoAsksAboutTheNeighbour() {
        ask(15.5, -8, 8, true);

        assertArrayEquals(new double[]{0.5, -15.5, 0.5, 31.5, -0.5, 15.5}, queries.get(0));
    }

    @Test
    void resetForcesANewQuery() {
        ask(8, 8, 8, true);
        memo.reset();

        assertFalse(ask(8, 8, 8, false));
        assertEquals(2, queries.size());
    }
}
