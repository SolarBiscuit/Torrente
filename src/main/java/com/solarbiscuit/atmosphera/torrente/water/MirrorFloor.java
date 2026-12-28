package com.solarbiscuit.atmosphera.torrente.water;

/**
 * 0.11.5 (NeoVoxy NVX-031): how far above the water something must lie for {@link Mirror} to reflect it.
 * <p>
 * NeoVoxy pulls its LODs towards the camera in the depth buffer, so that vanilla water does not draw over them
 * ({@code lodWindowDepth} in its {@code composite_common.glsl}): 0.1 blocks, 0.002 more a block of distance, and up to 0.5
 * where the depths beside a pixel differ. Seen from above, that lifts the sea it draws by a few centimeters. With the
 * fixed 0.05 the mirror took a ring of that sea for an object and reflected the sea itself, darkened, instead of the sky.
 * No game classes here: the numbers are checked by a JUnit test.
 */
final class MirrorFloor {
    /** Blocks above the plane for everything nearer than the LODs, and the room on top of the lift. */
    static final float BASE = 0.05f;
    /** The longest pull towards the camera: blocks, and blocks per block of distance. */
    static final float PULL = 0.6f;
    static final float PULL_PER_BLOCK = 0.002f;

    private MirrorFloor() {
    }

    /**
     * Blocks above the plane where reflecting starts. below: how far the point lies below the eye; distance: from the eye;
     * lodStart: where the first LODs are drawn. The same as {@link #GLSL}.
     */
    static float at(float below, float distance, float lodStart) {
        float pull = PULL + PULL_PER_BLOCK * distance;
        if (distance + pull + BASE < lodStart) {
            return BASE;
        }
        return BASE + pull * Math.max(below, 0f) / Math.max(distance, 1f);
    }

    /** p: the point as the depth buffer has it, relative to the camera (closer than the LOD itself by the pull). */
    static final String GLSL = """
            float torrente_mirrorFloor(vec3 p, float lodStart) {
                float dist = length(p);
                float pull = %s + %s * dist;
                if (dist + pull + %s < lodStart) {
                    return %s;
                }
                return %s + pull * max(-p.y, 0.0) / max(dist, 1.0);
            }
            """.formatted(PULL, PULL_PER_BLOCK, BASE, BASE, BASE);
}
