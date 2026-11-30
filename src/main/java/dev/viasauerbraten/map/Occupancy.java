package dev.viasauerbraten.map;

import java.util.Arrays;

/**
 * Exact 1-unit occupancy of a map: for every 8x8x8-unit cell ({@link dev.viasauerbraten.Coords#SCALE})
 * a 512-bit mask (8 longs; long index = local z, bit = local y * 8 + local x, all in sauer orientation)
 * of solid geometry and of liquid / glass material.
 *
 * <p>Each unit is classified by its centre against the engine's collision solid ({@link CubeShape}).
 * Big empty / solid leaves are fast-pathed (shared {@link #FULL} masks), deformed leaves are scanned
 * per vertical unit column with an analytic z interval.
 */
final class Occupancy {
    static final int S = 8;
    /** Shared all-set mask (never mutate). */
    static final long[] FULL = filled();

    final int n;
    final int worldSize;
    /** solid geometry (noclip geometry counts as empty), per cell; null = no solid unit. */
    final long[][] solid;
    final long[][] water, lava, glass;
    /** Units (out of 512) of the cell with clip / death material in the non solid part. */
    final short[] clip, death;
    final java.util.BitSet gameclip = new java.util.BitSet();

    private Occupancy(int worldSize) {
        this.worldSize = worldSize;
        this.n = (worldSize + S - 1) / S;
        int total = n * n * n;
        solid = new long[total][];
        water = new long[total][];
        lava = new long[total][];
        glass = new long[total][];
        clip = new short[total];
        death = new short[total];
    }

    private static long[] filled() {
        long[] a = new long[8];
        Arrays.fill(a, -1L);
        return a;
    }

    int idx(int cx, int cy, int cz) { return (cz * n + cy) * n + cx; }

    boolean inside(int cx, int cy, int cz) { return cx >= 0 && cy >= 0 && cz >= 0 && cx < n && cy < n && cz < n; }

    static int count(long[] m) {
        if (m == null) return 0;
        if (m == FULL) return 512;
        int c = 0;
        for (long l : m) c += Long.bitCount(l);
        return c;
    }

    static boolean get(long[] m, int x, int y, int z) {
        return m != null && (m == FULL || (m[z] >>> (y * 8 + x) & 1L) != 0);
    }

    /** Solid mask of a cell; cells outside the world count as full. */
    long[] solidAt(int cx, int cy, int cz) { return inside(cx, cy, cz) ? solid[idx(cx, cy, cz)] : FULL; }

    // ------------------------------------------------------------------ build

    static Occupancy build(SauerMap map) {
        Occupancy o = new Occupancy(map.worldSize());
        int half = map.worldSize() >> 1;
        o.visit(map.root(), 0, 0, 0, half);
        o.normalize();
        return o;
    }

    private void visit(Cube[] cs, int ox, int oy, int oz, int size) {
        for (int i = 0; i < 8; i++) {
            int x = ox + ((i & 1) != 0 ? size : 0), y = oy + ((i & 2) != 0 ? size : 0), z = oz + ((i & 4) != 0 ? size : 0);
            Cube c = cs[i];
            if (c.children != null) visit(c.children, x, y, z, size >> 1);
            else leaf(c, x, y, z, size);
        }
    }

    private final double[] iv = new double[2];

    private void leaf(Cube c, int ox, int oy, int oz, int size) {
        int mat = c.material;
        boolean noclip = Mat.clip(mat) == Mat.NOCLIP;
        boolean empty = noclip || c.isEmpty();
        boolean full = !empty && c.isEntirelySolid();
        int vol = Mat.volume(mat);
        long[][] matArr = vol == Mat.WATER ? water : vol == Mat.LAVA ? lava : vol == Mat.GLASS ? glass : null;
        boolean isClip = Mat.clip(mat) == Mat.MAT_CLIP, isDeath = Mat.isDeath(mat), isGameclip = Mat.clip(mat) == Mat.GAMECLIP;
        boolean anyMat = matArr != null || isClip || isDeath || isGameclip;
        if (empty && !anyMat) return;
        if (full && !anyMat && size < S) {
            // solid small leaf
            fillBox(solid, ox, oy, oz, size, ox, oy, oz + size);
            return;
        }
        if (size >= S && (full || empty)) {
            int cx0 = ox / S, cy0 = oy / S, cz0 = oz / S, k = size / S;
            for (int cz = cz0; cz < cz0 + k; cz++)
                for (int cy = cy0; cy < cy0 + k; cy++)
                    for (int cx = cx0; cx < cx0 + k; cx++) {
                        if (!inside(cx, cy, cz)) continue;
                        int idx = idx(cx, cy, cz);
                        if (full) solid[idx] = FULL;
                        else {
                            if (matArr != null) matArr[idx] = FULL;
                            if (isClip) clip[idx] = 512;
                            if (isDeath) death[idx] = 512;
                            if (isGameclip) gameclip.set(idx);
                        }
                    }
            return;
        }
        // general case: per unit column
        CubeShape sh = (empty || full) ? null : c.shape();
        double k = 8.0 / size, inv = size / 8.0;
        for (int uy = oy; uy < oy + size; uy++)
            for (int ux = ox; ux < ox + size; ux++) {
                int zlo, zhi; // solid unit range [zlo, zhi)
                if (full) { zlo = oz; zhi = oz + size; }
                else if (empty) { zlo = zhi = oz; }
                else if (sh.zInterval((ux + 0.5 - ox) * k, (uy + 0.5 - oy) * k, iv)) {
                    double lo = oz + iv[0] * inv, hi = oz + iv[1] * inv;
                    zlo = (int) Math.ceil(lo - 0.5 - 1e-6);
                    zhi = (int) Math.floor(hi - 0.5 + 1e-6) + 1;
                    zlo = Math.max(zlo, oz);
                    zhi = Math.min(zhi, oz + size);
                    if (zhi < zlo) zhi = zlo;
                } else { zlo = zhi = oz; }
                if (zhi > zlo) column(solid, ux, uy, zlo, zhi);
                if (anyMat) {
                    if (matArr != null) {
                        if (zlo > oz) column(matArr, ux, uy, oz, zlo);
                        if (zhi < oz + size) column(matArr, ux, uy, Math.max(zhi, oz), oz + size);
                    }
                    int free = size - (zhi - zlo);
                    if (free > 0 && (isClip || isDeath || isGameclip)) {
                        int idx = idx(ux / S, uy / S, oz / S);
                        // columns of leaves >= 8 span several cells: spread over cells
                        if (size > S) {
                            for (int z = oz; z < oz + size; z += S) {
                                int cz = z / S;
                                int f = S - Math.max(0, Math.min(zhi, z + S) - Math.max(zlo, z));
                                int id = idx(ux / S, uy / S, cz);
                                if (isClip) clip[id] += (short) f;
                                if (isDeath) death[id] += (short) f;
                                if (isGameclip && f > 0) gameclip.set(id);
                            }
                        } else {
                            if (isClip) clip[idx] += (short) free;
                            if (isDeath) death[idx] += (short) free;
                            if (isGameclip) gameclip.set(idx);
                        }
                    }
                }
            }
    }

    private void fillBox(long[][] arr, int ox, int oy, int oz, int size, int x0, int y0, int zTop) {
        for (int uy = oy; uy < oy + size; uy++)
            for (int ux = ox; ux < ox + size; ux++) column(arr, ux, uy, oz, zTop);
    }

    /** Sets units [z0, z1) of world column (ux, uy). */
    private void column(long[][] arr, int ux, int uy, int z0, int z1) {
        int cx = ux >> 3, cy = uy >> 3;
        long bit = 1L << (((uy & 7) << 3) | (ux & 7));
        int z = z0;
        while (z < z1) {
            int cz = z >> 3;
            if (!inside(cx, cy, cz)) return;
            int idx = idx(cx, cy, cz);
            long[] m = arr[idx];
            int end = Math.min(z1, (cz + 1) << 3);
            if (m != FULL) {
                if (m == null) arr[idx] = m = new long[8];
                for (int u = z; u < end; u++) m[u & 7] |= bit;
            }
            z = end;
        }
    }

    /** Replaces all-set masks by {@link #FULL} and all-clear by null. */
    private void normalize() {
        for (long[][] arr : new long[][][]{solid, water, lava, glass})
            for (int i = 0; i < arr.length; i++) {
                long[] m = arr[i];
                if (m == null || m == FULL) continue;
                boolean all = true, none = true;
                for (long l : m) {
                    if (l != -1L) all = false;
                    if (l != 0L) none = false;
                }
                if (all) arr[i] = FULL;
                else if (none) arr[i] = null;
            }
        // material masks only count where there is no solid geometry
        for (long[][] arr : new long[][][]{water, lava, glass})
            for (int i = 0; i < arr.length; i++) {
                long[] m = arr[i], s = solid[i];
                if (m == null || s == null) continue;
                if (s == FULL) { arr[i] = null; continue; }
                long[] r = m == FULL ? FULL.clone() : m;
                boolean none = true;
                for (int z = 0; z < 8; z++) {
                    r[z] &= ~s[z];
                    if (r[z] != 0) none = false;
                }
                arr[i] = none ? null : r;
            }
    }
}
