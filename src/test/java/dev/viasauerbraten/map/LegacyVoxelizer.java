package dev.viasauerbraten.map;

import java.util.HashMap;
import java.util.Map;

/**
 * Converts the octree to a {@link VoxelGrid} at 8 sauer units per cell.
 *
 * <p>Every cell is sampled on a 4x4x4 lattice (sample points at offsets 1,3,5,7 sauer units). The
 * classification is tuned to keep passages open while preserving floors and walls:
 * <ul>
 *   <li>a horizontal sample layer is "solid" when at least half of its 16 samples are solid;</li>
 *   <li>{@code hb}/{@code ht} = solid layers contiguous from the bottom / top. {@code hb+ht >= 4} ->
 *       full block, {@code hb >= 2} -> bottom slab, {@code ht >= 2} -> top slab (so a 16 unit high
 *       door that is offset by a few units still leaves 2 blocks of clearance);</li>
 *   <li>thin floors/beams in the middle of a cell (>= 2 solid layers, not touching the cell borders)
 *       become a bottom slab so bridges and balconies keep a walkable deck;</li>
 *   <li>vertical walls: a full vertical sample plane along x or y (all 16 samples solid) makes the cell
 *       full even if the wall is thin (2-4 units) — horizontal clearance in MC only needs 0.6 blocks;</li>
 *   <li>noclip geometry is treated as empty (players walk through it in sauer).</li>
 * </ul>
 * Materials (only counted in non-solid samples): water/lava >= 32 samples, glass >= 16, clip >= 32,
 * death >= 32 (flag only).
 */
/** The previous (pre exact-geometry) voxelizer, kept in tests only for before/after metrics. Kinds: VoxelGrid AIR/FULL/SLAB_BOTTOM/SLAB_TOP/WATER/LAVA/GLASS/CLIP. */
final class LegacyVoxelizer {
    private static final int S = 8; // sauer units per cell (Coords.SCALE)
    /** Cells per region edge; sampling masks are only kept for one region at a time. */
    private static final int R = 32;

    private final SauerMap map;
    private final byte[] kind;
    private final java.util.BitSet death = new java.util.BitSet(), gameclip = new java.util.BitSet();
    private final int n;
    // current region
    private int rx0, ry0, rz0;
    private final long[] mask = new long[R * R * R];
    // sparse material sample counts per region cell: [water, lava, glass, clip, death, gameclip]
    private final Map<Integer, int[]> mats = new HashMap<>();

    private LegacyVoxelizer(SauerMap map) {
        this.map = map;
        this.n = map.worldSize() / S;
        this.kind = new byte[n * n * n];
    }

    

    /** Voxelizes; {@code slots} (optional) is used to recognise sky-textured faces. */
    static byte[] voxelize(SauerMap map) {
        LegacyVoxelizer v = new LegacyVoxelizer(map);
        
        for (int rz = 0; rz < v.n; rz += R)
            for (int ry = 0; ry < v.n; ry += R)
                for (int rx = 0; rx < v.n; rx += R) {
                    v.rx0 = rx;
                    v.ry0 = ry;
                    v.rz0 = rz;
                    java.util.Arrays.fill(v.mask, 0L);
                    v.mats.clear();
                    v.visit(map.root(), 0, 0, 0, map.worldSize() >> 1);
                    v.classifyRegion();
                }
        return v.kind;
    }

    // ---------------------------------------------------------------- pass 1: sampling

    private boolean overlapsRegion(int ox, int oy, int oz, int size) {
        int lo = S * R;
        return ox < (rx0 * S) + lo && ox + size > rx0 * S
                && oy < (ry0 * S) + lo && oy + size > ry0 * S
                && oz < (rz0 * S) + lo && oz + size > rz0 * S;
    }

    private void visit(Cube[] cs, int ox, int oy, int oz, int size) {
        for (int i = 0; i < 8; i++) {
            int x = ox + ((i & 1) != 0 ? size : 0), y = oy + ((i & 2) != 0 ? size : 0), z = oz + ((i & 4) != 0 ? size : 0);
            if (!overlapsRegion(x, y, z, size)) continue;
            Cube c = cs[i];
            if (c.children != null) visit(c.children, x, y, z, size >> 1);
            else leaf(c, x, y, z, size);
        }
    }

    private static int bit(int lx, int ly, int lz) { return (lz << 4) | (ly << 2) | lx; }

    /** Region-local index of a cell, or -1 when outside the current region / world. */
    private int ridx(int bx, int by, int bz) {
        int x = bx - rx0, y = by - ry0, z = bz - rz0;
        if (x < 0 || y < 0 || z < 0 || x >= R || y >= R || z >= R || bx >= n || by >= n || bz >= n) return -1;
        return (z * R + y) * R + x;
    }

    private void leaf(Cube c, int ox, int oy, int oz, int size) {
        boolean noclip = Mat.clip(c.material) == Mat.NOCLIP;
        boolean empty = c.isEmpty() || noclip;
        boolean solid = !empty && c.edges == Cube.EDGES_SOLID;
        int mat = c.material;
        boolean hasMat = materialKinds(mat) != 0;
        if (empty && !hasMat) return;
        if (size >= S) {
            int bx0 = Math.max(ox / S, rx0), by0 = Math.max(oy / S, ry0), bz0 = Math.max(oz / S, rz0);
            int bx1 = Math.min((ox + size) / S, rx0 + R), by1 = Math.min((oy + size) / S, ry0 + R), bz1 = Math.min((oz + size) / S, rz0 + R);
            double k = 8.0 / size;
            for (int bz = bz0; bz < bz1; bz++)
                for (int by = by0; by < by1; by++)
                    for (int bx = bx0; bx < bx1; bx++) {
                        int idx = ridx(bx, by, bz);
                        if (idx < 0) continue;
                        if (solid) { mask[idx] = -1L; continue; }
                        long m = 0;
                        if (!empty) {
                            for (int lz = 0; lz < 4; lz++)
                                for (int ly = 0; ly < 4; ly++)
                                    for (int lx = 0; lx < 4; lx++) {
                                        double px = bx * S + 2 * lx + 1 - ox, py = by * S + 2 * ly + 1 - oy, pz = bz * S + 2 * lz + 1 - oz;
                                        if (CubeShapeTest.oldContains(c, px * k, py * k, pz * k)) m |= 1L << bit(lx, ly, lz);
                                    }
                            mask[idx] |= m;
                        }
                        if (hasMat) addMat(idx, mat, 64 - Long.bitCount(m));
                    }
        } else {
            int idx = ridx(ox / S, oy / S, oz / S);
            if (idx < 0) return;
            double k = 8.0 / size;
            long m = 0;
            int free = 0;
            for (int pz = firstOdd(oz); pz < oz + size; pz += 2)
                for (int py = firstOdd(oy); py < oy + size; py += 2)
                    for (int px = firstOdd(ox); px < ox + size; px += 2) {
                        boolean in = solid || (!empty && CubeShapeTest.oldContains(c, (px - ox) * k, (py - oy) * k, (pz - oz) * k));
                        if (in) m |= 1L << bit((px % S) >> 1, (py % S) >> 1, (pz % S) >> 1);
                        else free++;
                    }
            mask[idx] |= m;
            if (hasMat && free > 0) addMat(idx, mat, free);
        }
    }

    private static int firstOdd(int o) { return (o & 1) != 0 ? o : o + 1; }

    private static int materialKinds(int mat) {
        int k = 0;
        int vol = Mat.volume(mat), clip = Mat.clip(mat);
        if (vol == Mat.WATER) k |= 1;
        if (vol == Mat.LAVA) k |= 2;
        if (vol == Mat.GLASS) k |= 4;
        if (clip == Mat.MAT_CLIP) k |= 8;
        if (Mat.isDeath(mat)) k |= 16;
        if (clip == Mat.GAMECLIP) k |= 32;
        return k;
    }

    private void addMat(int idx, int mat, int samples) {
        int k = materialKinds(mat);
        if (k == 0 || samples <= 0) return;
        int[] a = mats.computeIfAbsent(idx, x -> new int[6]);
        for (int i = 0; i < 6; i++) if ((k & (1 << i)) != 0) a[i] += samples;
    }

    // ---------------------------------------------------------------- pass 2: classification

    private int gidx(int ridx) {
        int x = ridx % R, y = (ridx / R) % R, z = ridx / (R * R);
        return ((rz0 + z) * n + ry0 + y) * n + rx0 + x;
    }

    private void classifyRegion() {
        for (int r = 0; r < mask.length; r++) {
            long m = mask[r];
            if (m == 0) continue;
            int x = r % R, y = (r / R) % R, z = r / (R * R);
            if (rx0 + x >= n || ry0 + y >= n || rz0 + z >= n) continue;
            kind[gidx(r)] = classifyMask(m);
        }
        for (Map.Entry<Integer, int[]> e : mats.entrySet()) {
            int idx = gidx(e.getKey());
            int[] a = e.getValue();
            if (a[4] >= 32) death.set(idx);
            if (a[3] > 0 || a[5] > 0) gameclip.set(idx);
            if (kind[idx] == VoxelGrid.FULL) continue;
            boolean slab = kind[idx] == VoxelGrid.SLAB_BOTTOM || kind[idx] == VoxelGrid.SLAB_TOP;
            if (a[1] >= 32 && !slab) kind[idx] = VoxelGrid.LAVA;
            else if (a[0] >= 32 && !slab) kind[idx] = VoxelGrid.WATER;
            else if (a[2] >= 16) kind[idx] = VoxelGrid.GLASS;
            else if (a[3] >= 32 && !slab) kind[idx] = VoxelGrid.CLIP;
        }
    }

    static byte classifyMask(long m) {
        if (m == -1L) return VoxelGrid.FULL;
        boolean[] layer = new boolean[4];
        int solidLayers = 0;
        for (int lz = 0; lz < 4; lz++) {
            int cnt = Long.bitCount((m >>> (lz * 16)) & 0xFFFFL);
            layer[lz] = cnt >= 8;
            if (layer[lz]) solidLayers++;
        }
        int hb = 0;
        while (hb < 4 && layer[hb]) hb++;
        int ht = 0;
        while (ht < 4 && layer[3 - ht]) ht++;
        if (hb + ht >= 4 || hb == 4) return VoxelGrid.FULL;
        if (wallPlane(m)) return VoxelGrid.FULL;
        if (hb >= 2 && ht >= 2) return VoxelGrid.FULL;
        if (hb >= 2) return VoxelGrid.SLAB_BOTTOM;
        if (ht >= 2) return VoxelGrid.SLAB_TOP;
        if (solidLayers >= 2) {
            // thin floor / beam in the middle -> keep a walkable deck
            return (layer[0] || layer[1]) ? VoxelGrid.SLAB_BOTTOM : VoxelGrid.SLAB_TOP;
        }
        return VoxelGrid.AIR;
    }

    /** True if a full vertical plane of samples (constant lx or ly) is solid. */
    private static boolean wallPlane(long m) {
        for (int l = 0; l < 4; l++) {
            boolean fx = true, fy = true;
            for (int a = 0; a < 4 && (fx || fy); a++)
                for (int lz = 0; lz < 4; lz++) {
                    if ((m & (1L << bit(l, a, lz))) == 0) fx = false;
                    if ((m & (1L << bit(a, l, lz))) == 0) fy = false;
                }
            if (fx || fy) return true;
        }
        return false;
    }

}
