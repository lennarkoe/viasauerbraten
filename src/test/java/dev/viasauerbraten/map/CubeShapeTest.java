package dev.viasauerbraten.map;

import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class CubeShapeTest {

    /** Edge byte with start s and end e (0..8). */
    private static byte e(int s, int end) { return (byte) ((end << 4) | s); }

    private static Cube cube(byte... edges) { return new Cube(null, edges, new short[6], 0, 0); }

    private static byte[] solidEdges() {
        byte[] b = new byte[12];
        java.util.Arrays.fill(b, (byte) 0x80);
        return b;
    }

    @Test
    void fullAndHalfHeight() {
        byte[] b = solidEdges();
        // z edges (d=2, index 8..11) end at 4 -> bottom half
        for (int i = 8; i < 12; i++) b[i] = e(0, 4);
        Cube c = cube(b);
        assertTrue(c.containsLocal(4, 4, 3.9));
        assertFalse(c.containsLocal(4, 4, 4.1));
        double[] iv = new double[2];
        assertTrue(c.shape().zInterval(2, 2, iv));
        assertEquals(0, iv[0], 1e-9);
        assertEquals(4, iv[1], 1e-9);
    }

    @Test
    void rampAlongX() {
        byte[] b = solidEdges();
        // top z edges: at x=0 height 0, at x=8 height 8 (edge (r = x, c = y))
        b[8] = e(0, 0);   // x0 y0  (empty edge -> 0)
        b[9] = e(0, 8);   // x1 y0
        b[10] = e(0, 0);  // x0 y1
        b[11] = e(0, 8);  // x1 y1
        Cube c = cube(b);
        assertTrue(c.containsLocal(6, 4, 5));
        assertFalse(c.containsLocal(2, 4, 5));
        double[] iv = new double[2];
        assertTrue(c.shape().zInterval(6, 4, iv));
        assertEquals(6, iv[1], 1e-9);
    }

    @Test
    void cornerCut() {
        // only one top corner lowered: the face is bent -> two planes; check a few points vs convex hull
        byte[] b = solidEdges();
        b[11] = e(0, 0); // z edge at x1,y1 -> corner (8,8) has height 0
        Cube c = cube(b);
        assertTrue(c.containsLocal(1, 1, 7.5));
        assertFalse(c.containsLocal(7.5, 7.5, 4));
        assertTrue(c.containsLocal(7.5, 0.5, 7.5));
    }

    /** Old per-axis bilinear test (the previous approximation), for comparison. */
    static boolean oldContains(Cube cu, double lx, double ly, double lz) {
        double[] p = {lx, ly, lz};
        for (int d = 0; d < 3; d++) {
            double r = p[Cube.R[d]] / 8.0, c = p[Cube.C[d]] / 8.0;
            int e00 = cu.edges[(d << 2)] & 0xFF, e10 = cu.edges[(d << 2) + 1] & 0xFF,
                    e01 = cu.edges[(d << 2) + 2] & 0xFF, e11 = cu.edges[(d << 2) + 3] & 0xFF;
            double s = bilerp(e00 & 0xF, e10 & 0xF, e01 & 0xF, e11 & 0xF, r, c);
            double e = bilerp(e00 >> 4, e10 >> 4, e01 >> 4, e11 >> 4, r, c);
            if (e - s < 1e-6 || p[d] < s || p[d] >= e) return false;
        }
        return true;
    }

    private static double bilerp(double v00, double v10, double v01, double v11, double r, double c) {
        double a = v00 + (v10 - v00) * r;
        double b = v01 + (v11 - v01) * r;
        return a + (b - a) * c;
    }

    @Test
    void agreesWithOldOnSingleAxisRamps() {
        Random rnd = new Random(1);
        byte[] b = solidEdges();
        b[8] = e(0, 2); b[9] = e(0, 6); b[10] = e(0, 2); b[11] = e(0, 6);
        Cube c = cube(b);
        int diff = 0;
        for (int i = 0; i < 20000; i++) {
            double x = rnd.nextDouble() * 8, y = rnd.nextDouble() * 8, z = rnd.nextDouble() * 8;
            if (c.containsLocal(x, y, z) != oldContains(c, x, y, z)) diff++;
        }
        assertTrue(diff < 20, "diff " + diff);
    }
}
