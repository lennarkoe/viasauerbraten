package dev.viasauerbraten.map;

/**
 * Exact convex solid of a deformed octree leaf, as the engine builds it for collision
 * ({@code octa.cpp genclipplanes}): the tight bounding box of the 8 corner vertices intersected with the
 * clip planes of every non axis-flat face (one plane for planar faces, two triangle planes for bent
 * faces, split along the diagonal {@code faceconvexity} picks).
 *
 * <p>Coordinates are cube-local eighths ({@code 0..8} per axis). A point is inside when it is inside
 * the (closed) bounding box and on the inner side of every plane.
 */
final class CubeShape {
    /** Corner vertices (cubecoords order of {@code GENCUBEVERTS}). */
    final int[][] v = new int[8][3];
    final double minX, minY, minZ, maxX, maxY, maxZ;
    /** Planes as {nx, ny, nz, d}: outside when nx*x+ny*y+nz*z+d > 0. */
    final double[][] planes;
    final boolean degenerate;

    /** fv[6][4]: cubecoords indices of each face's vertices (octa.cpp). */
    private static final int[][] FV = {
            {2, 1, 6, 5}, {3, 4, 7, 0}, {4, 5, 6, 7}, {1, 2, 3, 0}, {6, 1, 0, 7}, {5, 4, 3, 2}};
    /** cubecoords bit pattern: (x, y, z) in {0,1} per vertex (GENCUBEVERTS). */
    private static final int[][] CC = {
            {1, 1, 0}, {0, 1, 0}, {0, 1, 1}, {1, 1, 1}, {1, 0, 1}, {0, 0, 1}, {0, 0, 0}, {1, 0, 0}};

    private static final double EPS = 1e-9;

    CubeShape(Cube c) {
        for (int i = 0; i < 8; i++) {
            int x = CC[i][0], y = CC[i][1], z = CC[i][2];
            // gencubevert: (edge x at (y,z))[x], (edge y at (z,x))[y], (edge z at (x,y))[z]
            v[i][0] = c.edge(0, y, z, x);
            v[i][1] = c.edge(1, z, x, y);
            v[i][2] = c.edge(2, x, y, z);
        }
        int[] mn = {8, 8, 8}, mx = {0, 0, 0};
        for (int[] p : v)
            for (int d = 0; d < 3; d++) {
                mn[d] = Math.min(mn[d], p[d]);
                mx[d] = Math.max(mx[d], p[d]);
            }
        minX = mn[0]; minY = mn[1]; minZ = mn[2];
        maxX = mx[0]; maxY = mx[1]; maxZ = mx[2];
        degenerate = mx[0] <= mn[0] || mx[1] <= mn[1] || mx[2] <= mn[2];
        double[][] tmp = new double[12][];
        int np = 0;
        for (int o = 0; o < 6; o++) {
            if (flatAxisFace(c, o)) continue;
            int[][] f = new int[4][];
            for (int k = 0; k < 4; k++) f[k] = v[FV[o][k]];
            int convex = convexity(f);
            int order = convex < 0 ? 1 : 0;
            int[] v0 = f[order], v1 = f[order + 1], v2 = f[order + 2], v3 = f[(order + 3) & 3];
            double[] p1 = plane(v0, v1, v2), p2 = plane(v0, v2, v3);
            if (convex == 0) {
                // planar: one plane is enough (use the non degenerate triangle)
                if (p1 != null) tmp[np++] = p1;
                else if (p2 != null) tmp[np++] = p2;
            } else {
                if (p1 != null) tmp[np++] = p1;
                if (p2 != null) tmp[np++] = p2;
            }
        }
        planes = java.util.Arrays.copyOf(tmp, np);
    }

    /** flataxisface(): all four edge nibbles of that face side are equal. */
    private static boolean flatAxisFace(Cube c, int orient) {
        int d = orient >> 1, coord = orient & 1;
        int first = c.edge(d, 0, 0, coord);
        return c.edge(d, 1, 0, coord) == first && c.edge(d, 0, 1, coord) == first && c.edge(d, 1, 1, coord) == first;
    }

    /** faceconvexity(ivec v[4]): sign of (v0 - v3) . ((v1 - v0) x (v2 - v0)). */
    private static int convexity(int[][] f) {
        int[] e1 = sub(f[1], f[0]), e2 = sub(f[2], f[0]);
        int[] n = cross(e1, e2);
        int[] e3 = sub(f[0], f[3]);
        return Integer.signum(e3[0] * n[0] + e3[1] * n[1] + e3[2] * n[2]);
    }

    private static int[] sub(int[] a, int[] b) { return new int[]{a[0] - b[0], a[1] - b[1], a[2] - b[2]}; }

    private static int[] cross(int[] a, int[] b) {
        return new int[]{a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0]};
    }

    /** plane::toplane(a, b, c): normal (b-a)x(c-a), normalised; null when degenerate. */
    private static double[] plane(int[] a, int[] b, int[] c) {
        int[] n = cross(sub(b, a), sub(c, a));
        double len = Math.sqrt((double) n[0] * n[0] + (double) n[1] * n[1] + (double) n[2] * n[2]);
        if (len == 0) return null;
        double nx = n[0] / len, ny = n[1] / len, nz = n[2] / len;
        return new double[]{nx, ny, nz, -(nx * a[0] + ny * a[1] + nz * a[2])};
    }

    boolean contains(double x, double y, double z) {
        if (degenerate) return false;
        if (x < minX - EPS || x > maxX + EPS || y < minY - EPS || y > maxY + EPS || z < minZ - EPS || z > maxZ + EPS)
            return false;
        for (double[] p : planes) if (p[0] * x + p[1] * y + p[2] * z + p[3] > EPS) return false;
        return true;
    }

    /**
     * Solid z interval of the vertical line through (x, y) (eighths): writes {lo, hi} into {@code out}
     * and returns false when the line misses the solid.
     */
    boolean zInterval(double x, double y, double[] out) {
        if (degenerate) return false;
        if (x < minX - EPS || x > maxX + EPS || y < minY - EPS || y > maxY + EPS) return false;
        double lo = minZ, hi = maxZ;
        for (double[] p : planes) {
            double rest = p[0] * x + p[1] * y + p[3];
            if (Math.abs(p[2]) < 1e-12) {
                if (rest > EPS) return false;
                continue;
            }
            double t = -rest / p[2];
            if (p[2] > 0) hi = Math.min(hi, t);
            else lo = Math.max(lo, t);
        }
        if (hi < lo - EPS) return false;
        out[0] = lo;
        out[1] = hi;
        return true;
    }
}
