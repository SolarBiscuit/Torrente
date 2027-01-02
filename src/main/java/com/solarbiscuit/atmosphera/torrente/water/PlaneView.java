package com.solarbiscuit.atmosphera.torrente.water;

import org.joml.Matrix4fc;

/**
 * 0.11.9 (T-21): whether a level square around the camera can be on the screen. It is clipped edge by edge against the
 * view (Sutherland-Hodgman, in clip space), so the answer is exact. The older test asked whether all four corners lie
 * outside one side of the view, which is never so for a camera that looks up: the corners behind it lie inside the view's
 * lower side when that is extended backwards. The far side is left out, since distant land is drawn beyond vanilla's.
 * No game classes, no allocation. Render thread.
 */
final class PlaneView {
    /** A square cut by five planes has at most nine corners; four numbers each. */
    private static float[] from = new float[10 * 4];
    private static float[] to = new float[10 * 4];

    private PlaneView() {
    }

    /** @param height the square's height relative to the camera; {@code reach}: half its side, in blocks */
    static boolean visible(Matrix4fc viewProjection, float height, float reach) {
        corner(viewProjection, 0, -reach, height, -reach);
        corner(viewProjection, 1, reach, height, -reach);
        corner(viewProjection, 2, reach, height, reach);
        corner(viewProjection, 3, -reach, height, reach);
        int n = 4;
        for (int side = 0; side < 5 && n > 0; side++) {
            n = clip(n, side);
        }
        return n > 0;
    }

    private static void corner(Matrix4fc m, int i, float x, float y, float z) {
        int at = i * 4;
        from[at] = m.m00() * x + m.m10() * y + m.m20() * z + m.m30();
        from[at + 1] = m.m01() * x + m.m11() * y + m.m21() * z + m.m31();
        from[at + 2] = m.m02() * x + m.m12() * y + m.m22() * z + m.m32();
        from[at + 3] = m.m03() * x + m.m13() * y + m.m23() * z + m.m33();
    }

    /** How far a corner lies inside one side of the view: left, right, bottom, top, near. */
    private static float inside(int i, int side) {
        int at = i * 4;
        float w = from[at + 3];
        return switch (side) {
            case 0 -> w + from[at];
            case 1 -> w - from[at];
            case 2 -> w + from[at + 1];
            case 3 -> w - from[at + 1];
            default -> w + from[at + 2];
        };
    }

    private static int clip(int n, int side) {
        int out = 0;
        float a = inside(n - 1, side);
        for (int i = 0, last = n - 1; i < n; last = i++) {
            float b = inside(i, side);
            if (a >= 0f != b >= 0f) {
                float t = a / (a - b);
                for (int c = 0; c < 4; c++) {
                    to[out * 4 + c] = from[last * 4 + c] + t * (from[i * 4 + c] - from[last * 4 + c]);
                }
                out++;
            }
            if (b >= 0f) {
                System.arraycopy(from, i * 4, to, out * 4, 4);
                out++;
            }
            a = b;
        }
        float[] swap = from;
        from = to;
        to = swap;
        return out;
    }
}
