package dev.itsdropper.vantaboost.optimization.particle;

/**
 * Answers "is anything near this point in a visible section?", remembering the last answer.
 * Particles come in clusters, so neighbours usually share the same span of sections.
 */
public final class SectionVisibilityMemo {
    /** How far a particle quad can reach from its position, in blocks. */
    static final double REACH = 1.0;

    /** Visibility of an axis-aligned box, as the terrain renderer sees it. */
    @FunctionalInterface
    public interface Query {
        boolean isVisible(double x1, double y1, double z1, double x2, double y2, double z2);
    }

    private boolean filled;
    private boolean visible;
    private int minX, minY, minZ, maxX, maxY, maxZ;

    /** Forget the last answer; call whenever visibility may have changed. */
    public void reset() {
        filled = false;
    }

    public boolean isVisible(double x, double y, double z, Query query) {
        int x1 = section(x - REACH), y1 = section(y - REACH), z1 = section(z - REACH);
        int x2 = section(x + REACH), y2 = section(y + REACH), z2 = section(z + REACH);
        if (filled && x1 == minX && y1 == minY && z1 == minZ && x2 == maxX && y2 == maxY && z2 == maxZ) {
            return visible;
        }
        // Ask about the sections themselves, so the answer holds for every point with the same span.
        // The half-block inset keeps the box from also touching the next section over.
        visible = query.isVisible(x1 * 16 + 0.5, y1 * 16 + 0.5, z1 * 16 + 0.5,
                x2 * 16 + 15.5, y2 * 16 + 15.5, z2 * 16 + 15.5);
        minX = x1;
        minY = y1;
        minZ = z1;
        maxX = x2;
        maxY = y2;
        maxZ = z2;
        filled = true;
        return visible;
    }

    private static int section(double coordinate) {
        return (int) Math.floor(coordinate / 16.0);
    }
}
