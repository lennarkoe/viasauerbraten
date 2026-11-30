package dev.viasauerbraten.map;

import dev.viasauerbraten.map.ShapeTemplates.Family;
import dev.viasauerbraten.map.ShapeTemplates.MatClass;
import dev.viasauerbraten.map.ShapeTemplates.Template;

import java.util.function.IntFunction;

/**
 * Converts the octree to a {@link VoxelGrid} (one cell per 8x8x8 sauer units).
 *
 * <ol>
 *   <li>{@link Occupancy}: exact 1-unit solid / water / glass masks of every cell, from the engine's
 *       collision solids ({@link CubeShape});</li>
 *   <li>textures: per cell the vslot of the dominant exposed face (top for floors / caps, otherwise the
 *       most exposed side), found from the exact occupancy; cells whose exposed faces are all sky become SKY;</li>
 *   <li>shape choice per partially solid cell ({@link #choose}), in this order:
 *     <ul>
 *       <li>open / stepped treads are filled down and fitted with slabs / stairs (walkable);</li>
 *       <li>a complete 4-unit wall half (the other half mostly empty) -> full block, like plain 4-unit
 *           house walls (no vanilla vertical half block; one face stays exact);</li>
 *       <li>thin structures ({@link #thin}): <= 3 unit plates at a side -> open trapdoors (dense) or nothing
 *           when they are only relief on a neighbouring wall; centred planes, posts, railings and their corners
 *           -> walls (stone), fences (wood), iron bars (metal) or glass panes (glass) with arms where the
 *           solid reaches the neighbour; thin floors / decks -> slabs (stone) or closed trapdoors
 *           (wood / metal); 4x4 posts -> wall / fence posts;</li>
 *       <li>everything else: the {@link ShapeTemplates} template (full, slabs, all stairs) with the lowest
 *           weighted unit error (missing solid {@link #W_MISS}, extra solid {@link #W_FALSE}); stairs only
 *           for cells that are neither vertical extrusions nor horizontal layers;</li>
 *     </ul>
 *     then free standing posts are connected to adjacent posts like placed vanilla blocks;</li>
 *   <li>materials: water / lava fill the non solid part of a cell when they cover at least half of its
 *       free volume (closest surface height), cells below such water are filled too, waterloggable shapes
 *       in or next to water are waterlogged; glass material becomes glass blocks or panes; clip -> CLIP.</li>
 * </ol>
 */
public final class Voxelizer {
    private static final int S = 8;
    /** Cost of a sauer solid unit the MC shape leaves empty. */
    static final double W_MISS = 1.0;
    /** Cost of an MC solid unit where sauer is empty. */
    static final double W_FALSE = 0.8;

    private final SauerMap map;
    private final TextureSlots slots;
    final Occupancy occ;
    final VoxelGrid grid;
    private final int n;
    private final ShapeTemplates tpl = ShapeTemplates.get();

    private Voxelizer(SauerMap map, TextureSlots slots) {
        this.map = map;
        this.slots = slots;
        this.occ = Occupancy.build(map);
        this.grid = new VoxelGrid(map.worldSize());
        this.n = grid.n;
    }

    public static VoxelGrid voxelize(SauerMap map) {
        return voxelize(map, null);
    }

    /** Voxelizes; {@code slots} (optional) is used to recognise sky-textured faces. */
    public static VoxelGrid voxelize(SauerMap map, TextureSlots slots) {
        Voxelizer v = prepare(map, slots);
        v.fit(vs -> MatClass.STONE);
        return v.grid;
    }

    /** Stages 1 + 2 (occupancy and textures); call {@link #fit} afterwards. */
    static Voxelizer prepare(SauerMap map, TextureSlots slots) {
        Voxelizer v = new Voxelizer(map, slots);
        v.assignTextures();
        return v;
    }

    // ================================================================ textures

    private static final int[][] DIRS = {{-1, 0, 0}, {1, 0, 0}, {0, -1, 0}, {0, 1, 0}, {0, 0, -1}, {0, 0, 1}};
    private static final long COL0 = 0x0101010101010101L, COL7 = COL0 << 7;

    /** Mask N with N[u] = solid at u + DIRS[side] (neighbour cell for the boundary layer). */
    long[] shifted(long[] m, int cx, int cy, int cz, int side) {
        long[] nb = occ.solidAt(cx + DIRS[side][0], cy + DIRS[side][1], cz + DIRS[side][2]);
        long[] r = new long[8];
        for (int z = 0; z < 8; z++) {
            long a = word(m, z);
            r[z] = switch (side) {
                case 0 -> ((a << 1) & ~COL0) | ((word(nb, z) & COL7) >>> 7);
                case 1 -> ((a >>> 1) & ~COL7) | ((word(nb, z) & COL0) << 7);
                case 2 -> (a << 8) | (word(nb, z) >>> 56);
                case 3 -> (a >>> 8) | (word(nb, z) << 56);
                case 4 -> z > 0 ? word(m, z - 1) : word(nb, 7);
                default -> z < 7 ? word(m, z + 1) : word(nb, 0);
            };
        }
        return r;
    }

    static long word(long[] m, int z) { return m == null ? 0L : m == Occupancy.FULL ? -1L : m[z]; }

    /** Number of solid units of the cell whose neighbour towards {@code side} is empty. */
    int exposure(long[] m, int cx, int cy, int cz, int side) {
        if (m == null) return 0;
        long[] s = shifted(m, cx, cy, cz, side);
        int c = 0;
        for (int z = 0; z < 8; z++) c += Long.bitCount(word(m, z) & ~s[z]);
        return c;
    }

    private boolean isSky(int vslot) {
        return slots != null ? slots.isSky(vslot) : vslot == TextureSlots.DEFAULT_SKY;
    }

    private java.util.BitSet sky = new java.util.BitSet();

    private void assignTextures() {
        int[] e = new int[6];
        Integer[] order = new Integer[6];
        for (int cz = 0; cz < n; cz++)
            for (int cy = 0; cy < n; cy++)
                for (int cx = 0; cx < n; cx++) {
                    int idx = grid.idx(cx, cy, cz);
                    long[] m = occ.solid[idx];
                    if (m == null) continue;
                    int any = 0;
                    for (int o = 0; o < 6; o++) any += e[o] = exposure(m, cx, cy, cz, o);
                    if (any == 0) continue;
                    for (int o = 0; o < 6; o++) order[o] = o;
                    // top first when a real part of it is visible, otherwise most exposed face first
                    final int[] ee = e;
                    java.util.Arrays.sort(order, (a, b) -> Integer.compare(score(ee, b), score(ee, a)));
                    int best = -1;
                    boolean allSky = true, anyTex = false;
                    for (int o : order) {
                        if (e[o] == 0) break;
                        int t = faceTexture(cx, cy, cz, o);
                        if (t < 0) continue;
                        anyTex = true;
                        if (isSky(t)) continue;
                        allSky = false;
                        best = t;
                        break;
                    }
                    if (best < 0 && anyTex && allSky) sky.set(idx);
                    if (best < 0) best = faceTexture(cx, cy, cz, Cube.O_TOP);
                    grid.vslot[idx] = (short) best;
                }
    }

    private static int score(int[] e, int o) {
        int side = Math.max(Math.max(e[0], e[1]), Math.max(e[2], e[3]));
        // floors / caps show their top; a wall cell with a small ledge on top keeps its wall texture
        if (o == Cube.O_TOP && e[o] >= 16 && 2 * e[o] >= side) return 100000 + e[o];
        if (o == Cube.O_BOTTOM) return e[o] / 4;
        return e[o];
    }

    /** Texture of face {@code o} of the solid geometry nearest to that side of the cell. */
    private int faceTexture(int cx, int cy, int cz, int o) {
        int dim = o >> 1;
        boolean positive = (o & 1) != 0;
        double[] base = {cx * S, cy * S, cz * S};
        double[][] uv = {{4, 4}, {2, 2}, {6, 6}, {2, 6}, {6, 2}, {1, 1}, {7, 7}, {1, 7}, {7, 1}};
        for (double d = 0.5; d < S; d += 1.0) {
            for (double[] p : uv) {
                double[] q = new double[3];
                int r = Cube.R[dim], c = Cube.C[dim];
                q[dim] = base[dim] + (positive ? S - d : d);
                q[r] = base[r] + p[0];
                q[c] = base[c] + p[1];
                SauerMap.Leaf l = map.leafAt(q[0], q[1], q[2]);
                if (l == null || l.cube().texture == null) continue;
                double kk = 8.0 / l.size();
                if (Mat.clip(l.cube().material) == Mat.NOCLIP) continue;
                if (l.cube().containsLocal((q[0] - l.ox()) * kk, (q[1] - l.oy()) * kk, (q[2] - l.oz()) * kk))
                    return l.cube().texture[o] & 0xFFFF;
            }
        }
        return -1;
    }

    /** vslots that carry a visible texture (after {@link #prepare}). */
    short[] vslots() { return grid.vslot; }

    // ================================================================ shape fitting

    static double cost(long[] m, Template t) {
        int miss = 0, falseFull = 0, halfSolid = 0, halfEmpty = 0;
        for (int z = 0; z < 8; z++) {
            long a = word(m, z), f = t.full[z], h = t.half[z];
            miss += Long.bitCount(a & ~f & ~h);
            falseFull += Long.bitCount(f & ~a);
            halfSolid += Long.bitCount(a & h);
            halfEmpty += Long.bitCount(h & ~a);
        }
        return W_MISS * miss + W_FALSE * falseFull + 0.5 * (W_MISS * halfSolid + W_FALSE * halfEmpty);
    }

    private static double prior(Template t) {
        return switch (t.family) {
            case AIR, FULL, SLAB -> 0;
            case STAIRS -> 6;
            case TRAPDOOR -> 3;
            case PANE, WALL -> 4;
            case FENCE -> 5;
        };
    }

    static boolean allowed(Family f, MatClass c) {
        return switch (f) {
            case AIR, FULL, SLAB, STAIRS -> true;
            case TRAPDOOR -> c != MatClass.GLASS;
            case FENCE -> c == MatClass.WOOD;
            case PANE -> c == MatClass.METAL || c == MatClass.GLASS;
            case WALL -> c == MatClass.STONE;
        };
    }

    /** True if the neighbour across {@code side} has its whole touching face solid. */
    private boolean neighbourFaceSolid(int cx, int cy, int cz, int side) {
        long[] nb = occ.solidAt(cx + DIRS[side][0], cy + DIRS[side][1], cz + DIRS[side][2]);
        if (nb == null) return false;
        if (nb == Occupancy.FULL) return true;
        int opp = side ^ 1;
        return layerFull(nb, opp);
    }

    /** All 64 units of the cell's boundary layer towards {@code side} are set. */
    static boolean layerFull(long[] m, int side) {
        if (m == null) return false;
        if (m == Occupancy.FULL) return true;
        switch (side) {
            case 4: return m[0] == -1L;
            case 5: return m[7] == -1L;
            default:
                long mask = switch (side) { case 0 -> COL0; case 1 -> COL7; case 2 -> 0xFFL; default -> 0xFFL << 56; };
                for (int z = 0; z < 8; z++) if ((m[z] & mask) != mask) return false;
                return true;
        }
    }

    /** Units that differ from the majority footprint over all 8 layers (0 for a vertical extrusion). */
    static int verticalMismatch(long[] m) {
        int mis = 0;
        for (int b = 0; b < 64; b++) {
            int c = 0;
            for (int z = 0; z < 8; z++) c += (int) (word(m, z) >>> b & 1L);
            mis += Math.min(c, 8 - c);
        }
        return mis;
    }

    /** Units that differ from the majority state of their layer (0 when every layer is full or empty). */
    static int layerMismatch(long[] m) {
        int mis = 0;
        for (int z = 0; z < 8; z++) {
            int c = Long.bitCount(word(m, z));
            mis += Math.min(c, 64 - c);
        }
        return mis;
    }

    /**
     * Thin structures (extent of at most {@link #THIN} units along an axis): horizontal plates become slabs /
     * closed trapdoors, vertical plates hugging a cell side open trapdoors, centred planes / posts / corners
     * panes, bars, fences or walls (by material class). Returns null when the cell is not thin.
     */
    Template thin(long[] m, int cx, int cy, int cz, MatClass cls) {
        long fp = 0;
        int zlo = 8, zhi = -1;
        for (int z = 0; z < 8; z++) {
            long w = word(m, z);
            fp |= w;
            if (w != 0) { zlo = Math.min(zlo, z); zhi = z; }
        }
        if (fp == 0) return tpl.air;
        int xlo = 8, xhi = -1, ylo = 8, yhi = -1;
        for (int i = 0; i < 8; i++) {
            if ((fp & (COL0 << i)) != 0) { xlo = Math.min(xlo, i); xhi = i; }
            if ((fp >>> (8 * i) & 0xFF) != 0) { ylo = Math.min(ylo, i); yhi = i; }
        }
        int tx = xhi - xlo + 1, ty = yhi - ylo + 1, tz = zhi - zlo + 1;
        boolean thinX = tx <= THIN, thinY = ty <= THIN, thinZ = tz <= THIN;
        if (tx <= 4 && ty <= 4 && tz >= 4 && !(thinX && thinY) && !continues(m, cx, cy, cz))
            return post(cls == MatClass.WOOD ? cls : MatClass.STONE); // chunky free standing post
        // half-thick wall band (4 units at a cell side, e.g. a house wall with an arch / window edge): like
        // plain half walls it becomes a full block when it covers more than half of its plane
        for (int a = 0; a < 2; a++) {
            int t = a == 0 ? tx : ty, lo = a == 0 ? xlo : ylo, hi = a == 0 ? xhi : yhi, other = a == 0 ? ty : tx;
            if (t != 4 || (lo != 0 && hi != 7) || other <= 4) continue;
            int pc = planeCoverage(m, a);
            if (pc > 32 && Occupancy.count(m) >= 3 * pc) return tpl.fullBlock; // band mostly solid through its 4 units
        }
        if (!thinX && !thinY && !thinZ) return crossShape(m, fp, cls, zlo, zhi);
        if (thinZ && !thinX && !thinY) {
            // horizontal plate (floor, deck, ceiling)
            double cov = Long.bitCount(fp) / 64.0;
            if (cov < 0.2) return tpl.air;
            int side = (zlo + zhi + 1) < 8 ? 4 : 5;
            if ((side == 4 ? zlo == 0 : zhi == 7) && neighbourFaceSolid(cx, cy, cz, side)) return tpl.air; // bump on a floor
            if (cls == MatClass.STONE || cls == MatClass.GLASS || tz > 2) return side == 4 ? tpl.slabBottom : tpl.slabTop;
            return tpl.trapdoor(side);
        }
        if (thinZ && tz <= 2) return tpl.air; // small beam / curb: detail below block resolution
        if (thinX && thinY) {
            if (tz < 3) return tpl.air;
            // 3x3 columns: wall posts (fence for wood); thinner poles: fences (wood) / bars
            if (Math.max(tx, ty) >= 3) return post(cls == MatClass.WOOD ? cls : cls == MatClass.GLASS ? cls : MatClass.STONE);
            return post(cls == MatClass.WOOD ? cls : MatClass.METAL);
        }
        int a = thinX ? 0 : 1;
        int lo = thinX ? xlo : ylo, hi = thinX ? xhi : yhi;
        // projection onto the plane: u along the other horizontal axis
        int cov = 0, covLo = 0, covHi = 0;
        for (int z = 0; z < 8; z++) {
            long w = word(m, z);
            for (int u = 0; u < 8; u++) {
                boolean any = a == 0 ? (w >>> (8 * u) & 0xFF) != 0 : (w & (COL0 << u)) != 0;
                if (!any) continue;
                cov++;
                if (u == 0) covLo++; else if (u == 7) covHi++;
            }
        }
        if (cov < 10) return tpl.air;
        double c = (lo + hi + 1) / 2.0;
        boolean dense = cov >= 40; // >= 60% of the plane: a wall; sparser: railing / balusters
        if ((c <= 2.5 || c >= 5.5) && dense) {
            int side = a * 2 + (c >= 5.5 ? 1 : 0);
            boolean touches = c >= 5.5 ? hi == 7 : lo == 0;
            if (touches && neighbourFaceSolid(cx, cy, cz, side)) return tpl.air; // relief on a wall
            if (cls == MatClass.GLASS) return tpl.cross(Family.PANE, a == 0 ? 5 : 10, false);
            return tpl.trapdoor(side);
        }
        if (c <= 2.5 || c >= 5.5) {
            boolean touches = c >= 5.5 ? hi == 7 : lo == 0;
            if (touches && neighbourFaceSolid(cx, cy, cz, a * 2 + (c >= 5.5 ? 1 : 0))) return tpl.air;
        }
        int arms = 0;
        if (covLo >= 2) arms |= a == 0 ? 1 : 8; // connects to the neighbour only when the solid reaches the cell edge
        if (covHi >= 2) arms |= a == 0 ? 4 : 2;
        return crossFamily(cls, arms, Integer.bitCount(arms) != 2 || arms == 0);
    }

    static final int THIN = 3;

    /** True if the solid touches a horizontal cell side where the neighbour's solid continues (>= 8 shared face units). */
    private boolean continues(long[] m, int cx, int cy, int cz) {
        for (int side = 0; side < 4; side++) {
            long[] nb = occ.solidAt(cx + DIRS[side][0], cy + DIRS[side][1], cz + DIRS[side][2]);
            if (nb == null) continue;
            long mine = switch (side) { case 0 -> COL0; case 1 -> COL7; case 2 -> 0xFFL; default -> 0xFFL << 56; };
            long theirs = switch (side) { case 0 -> COL7; case 1 -> COL0; case 2 -> 0xFFL << 56; default -> 0xFFL; };
            int shift = switch (side) { case 0 -> -7; case 1 -> 7; case 2 -> -56; default -> 56; };
            int shared = 0;
            for (int z = 0; z < 8; z++) {
                long a = word(m, z) & mine, b = word(nb, z) & theirs;
                long bAligned = shift > 0 ? b << shift : b >>> -shift;
                shared += Long.bitCount(a & bAligned);
            }
            if (shared >= 8) return true;
        }
        return false;
    }

    /** Units (of 64) of the projection of the solid onto the vertical plane perpendicular to axis a (0 = x, 1 = y). */
    static int planeCoverage(long[] m, int a) {
        int cov = 0;
        for (int z = 0; z < 8; z++) {
            long w = word(m, z);
            for (int u = 0; u < 8; u++)
                if (a == 0 ? (w >>> (8 * u) & 0xFF) != 0 : (w & (COL0 << u)) != 0) cov++;
        }
        return cov;
    }

    private Template post(MatClass cls) {
        return crossFamily(cls, 0, true);
    }

    private Template crossFamily(MatClass cls, int arms, boolean post) {
        Family f = switch (cls) {
            case WOOD -> Family.FENCE;
            case METAL, GLASS -> Family.PANE;
            case STONE -> Family.WALL;
        };
        if (f == Family.WALL && Integer.bitCount(arms) == 2 && (arms == 5 || arms == 10)) post = false;
        return tpl.cross(f, arms, post);
    }

    /** Centred thin cross / corner (all solid inside the central 4-unit cross). */
    private Template crossShape(long[] m, long fp, MatClass cls, int zlo, int zhi) {
        long centreX = 0, centreY = 0; // columns x in [2,6) / rows y in [2,6)
        for (int i = 2; i < 6; i++) {
            centreX |= COL0 << i;
            centreY |= 0xFFL << (8 * i);
        }
        if ((fp & ~(centreX | centreY)) != 0) return null;
        if (zhi - zlo + 1 < 4) return null;
        long north = centreX & 0xFFFFL, south = centreX & (0xFFFFL << 48);
        long west = centreY & (COL0 | COL0 << 1), east = centreY & (COL0 << 6 | COL0 << 7);
        int arms = 0;
        if (Long.bitCount(fp & north) >= 2) arms |= 1;
        if (Long.bitCount(fp & east) >= 2) arms |= 2;
        if (Long.bitCount(fp & south) >= 2) arms |= 4;
        if (Long.bitCount(fp & west) >= 2) arms |= 8;
        if (arms == 0) return null;
        return crossFamily(cls, arms, !(arms == 5 || arms == 10));
    }

    /** True if one vertical half of the cell (x < 4, x >= 4, y < 4 or y >= 4) is (almost) completely solid and the other mostly empty. */
    static boolean solidHalfWall(long[] m) {
        long xl = COL0 | COL0 << 1 | COL0 << 2 | COL0 << 3, xh = ~xl, yl = 0xFFFFFFFFL, yh = ~yl;
        int a = 0, b = 0, c = 0, d = 0;
        for (int z = 0; z < 8; z++) {
            long w = word(m, z);
            a += Long.bitCount(w & xl);
            b += Long.bitCount(w & xh);
            c += Long.bitCount(w & yl);
            d += Long.bitCount(w & yh);
        }
        // the other half must be mostly empty (a staircase also has a full back half, but a half full front)
        return a >= 244 && b <= 64 || b >= 244 && a <= 64 || c >= 244 && d <= 64 || d >= 244 && c <= 64;
    }

    /** Best template for a partially solid cell. */
    Template choose(long[] m, int cx, int cy, int cz, MatClass cls) {
        long[] steps = steppedSurface(m);
        if (steps != null) return fitVolume(steps, cx, cy, cz, cls, true);
        if (solidHalfWall(m)) return tpl.fullBlock; // contains a complete 4-unit wall: like plain half walls
        Template th = thin(m, cx, cy, cz, cls);
        if (th != null) return th;
        return fitVolume(m, cx, cy, cz, cls);
    }

    /**
     * Open stairs / thin stepped treads: every solid column is a thin (<= 3 units) tread at its top and
     * the tread heights differ by at least 3 units. Returns the occupancy filled down to the floor of
     * the cell (a solid staircase the stair / slab templates can fit), or null.
     */
    static long[] steppedSurface(long[] m) {
        if (m == null || m == Occupancy.FULL) return null;
        int cols = 0, tmin = 9, tmax = -1;
        long[] filled = new long[8];
        for (int b = 0; b < 64; b++) {
            int top = -1, cnt = 0;
            for (int z = 0; z < 8; z++)
                if ((m[z] >>> b & 1L) != 0) { top = z; cnt++; }
            if (top < 0) continue;
            int lowest = top;
            while (lowest > 0 && (m[lowest - 1] >>> b & 1L) != 0) lowest--;
            if (cnt > 3 || top - lowest + 1 != cnt) return null; // thick or several separate pieces
            cols++;
            tmin = Math.min(tmin, top);
            tmax = Math.max(tmax, top);
            for (int z = 0; z <= top; z++) filled[z] |= 1L << b;
        }
        if (cols < 24 || tmax - tmin < 3) return null;
        return filled;
    }

    /** Volume fit: lowest weighted unit error over all allowed templates. */
    Template fitVolume(long[] m, int cx, int cy, int cz, MatClass cls) {
        return fitVolume(m, cx, cy, cz, cls, false);
    }

    Template fitVolume(long[] m, int cx, int cy, int cz, MatClass cls, boolean walkable) {
        Template best = tpl.air;
        double bc = Double.MAX_VALUE;
        int solid = Occupancy.count(m);
        boolean attached = false;
        for (int side = 0; side < 6; side++)
            if (layerFull(m, side) && neighbourFaceSolid(cx, cy, cz, side)) attached = true;
        // vertical extrusions (walls, posts) and horizontal layers (floors) never become stairs
        boolean stairsOk = walkable || verticalMismatch(m) > 40 && layerMismatch(m) > 40;
        for (Template t : tpl.all) {
            if (!allowed(t.family, cls)) continue;
            if (walkable && t.family != Family.AIR && t.family != Family.FULL && t.family != Family.SLAB && t.family != Family.STAIRS) continue;
            if (t.family == Family.STAIRS && !stairsOk) continue;
            double c = cost(m, t) + prior(t);
            if (t.family == Family.TRAPDOOR && t.plateSide >= 0 && neighbourFaceSolid(cx, cy, cz, t.plateSide)) c += 80;
            if (t.family == Family.AIR && !attached && solid >= 40) c += 1000; // never lose a free standing thin feature
            if (c < bc) { bc = c; best = t; }
        }
        return best;
    }

    /** Stage 3 + 4. {@code classOf} maps a vslot (or -1) to the material class of its texture. */
    void fit(IntFunction<MatClass> classOf) {
        for (int idx = 0; idx < occ.solid.length; idx++) {
            long[] m = occ.solid[idx];
            if (m == null) continue;
            if (m == Occupancy.FULL) { grid.kind[idx] = VoxelGrid.FULL; continue; }
            int cx = idx % n, cy = (idx / n) % n, cz = idx / (n * n);
            MatClass cls = classOf.apply(grid.vslot[idx]);
            grid.matClass[idx] = (byte) cls.ordinal();
            Template t = choose(m, cx, cy, cz, cls);
            setTemplate(idx, t);
        }
        connectPosts();
        for (int i = sky.nextSetBit(0); i >= 0; i = sky.nextSetBit(i + 1))
            if (grid.kind[i] != VoxelGrid.AIR) grid.kind[i] = VoxelGrid.SKY;
        materials();
    }

    /** arm bit (1 N, 2 E, 4 S, 8 W) -> cell offset (sauer x, y). */
    private static final int[][] ARM_DIR = {{0, -1}, {1, 0}, {0, 1}, {-1, 0}};

    private Template crossTemplate(int idx) {
        if (grid.kind[idx] != VoxelGrid.SHAPED) return null;
        Template t = tpl.all.get(grid.shape[idx]);
        return t.family == Family.WALL || t.family == Family.FENCE || t.family == Family.PANE ? t : null;
    }

    /**
     * Free standing posts (no arms) join neighbouring posts / arms pointing at them, like vanilla fences,
     * walls and bars do when placed: a row of balusters becomes a balustrade, posts of a railing a railing.
     */
    private void connectPosts() {
        int[] add = new int[grid.kind.length];
        for (int idx = 0; idx < grid.kind.length; idx++) {
            Template t = crossTemplate(idx);
            if (t == null) continue;
            int arms = ShapeTemplates.arms(t.block);
            int cx = idx % n, cy = (idx / n) % n, cz = idx / (n * n);
            for (int d = 0; d < 4; d++) {
                int nx = cx + ARM_DIR[d][0], ny = cy + ARM_DIR[d][1];
                if (!grid.inside(nx, ny, cz)) continue;
                Template o = crossTemplate(grid.idx(nx, ny, cz));
                if (o == null || o.family != t.family) continue;
                int oa = ShapeTemplates.arms(o.block);
                boolean mine = arms == 0 || (arms & (1 << d)) != 0, theirs = oa == 0 || (oa & (1 << ((d + 2) & 3))) != 0;
                if (mine && theirs && (arms == 0 || oa == 0)) add[idx] |= 1 << d;
            }
        }
        for (int idx = 0; idx < add.length; idx++) {
            if (add[idx] == 0) continue;
            Template t = crossTemplate(idx);
            int arms = ShapeTemplates.arms(t.block) | add[idx];
            boolean straight = arms == 5 || arms == 10;
            grid.shape[idx] = (short) tpl.cross(t.family, arms, !straight).id;
        }
    }

    private void setTemplate(int idx, Template t) {
        switch (t.family) {
            case AIR -> grid.kind[idx] = VoxelGrid.AIR;
            case FULL -> grid.kind[idx] = VoxelGrid.FULL;
            case SLAB -> grid.kind[idx] = t == tpl.slabBottom ? VoxelGrid.SLAB_BOTTOM : VoxelGrid.SLAB_TOP;
            default -> {
                grid.kind[idx] = VoxelGrid.SHAPED;
                grid.shape[idx] = (short) t.id;
            }
        }
    }

    /** Template currently representing a cell (AIR for non solid kinds). */
    Template templateOf(int idx) {
        return switch (grid.kind[idx]) {
            case VoxelGrid.FULL, VoxelGrid.SKY -> tpl.fullBlock;
            case VoxelGrid.SLAB_BOTTOM -> tpl.slabBottom;
            case VoxelGrid.SLAB_TOP -> tpl.slabTop;
            case VoxelGrid.SHAPED -> tpl.all.get(grid.shape[idx]);
            default -> tpl.air;
        };
    }

    // ================================================================ materials

    private void materials() {
        // liquids, top down so that "water above" is known
        for (int cz = n - 1; cz >= 0; cz--)
            for (int cy = 0; cy < n; cy++)
                for (int cx = 0; cx < n; cx++) {
                    int idx = grid.idx(cx, cy, cz);
                    liquid(idx, cx, cy, cz, occ.water[idx], VoxelGrid.WATER);
                    liquid(idx, cx, cy, cz, occ.lava[idx], VoxelGrid.LAVA);
                }
        // waterloggable shapes touching water sideways / from above
        for (int cz = 0; cz < n; cz++)
            for (int cy = 0; cy < n; cy++)
                for (int cx = 0; cx < n; cx++) {
                    int idx = grid.idx(cx, cy, cz);
                    if (!waterloggable(idx) || (grid.flags[idx] & VoxelGrid.WATERLOGGED) != 0) continue;
                    if (occ.water[idx] == null) continue;
                    for (int side : new int[]{0, 1, 2, 3, 5}) {
                        int nx = cx + DIRS[side][0], ny = cy + DIRS[side][1], nz = cz + DIRS[side][2];
                        if (grid.inside(nx, ny, nz) && grid.kind[grid.idx(nx, ny, nz)] == VoxelGrid.WATER) {
                            grid.flags[idx] |= VoxelGrid.WATERLOGGED;
                            break;
                        }
                    }
                }
        for (int idx = 0; idx < grid.kind.length; idx++) {
            byte k = grid.kind[idx];
            if (occ.death[idx] >= 256) grid.death.set(idx);
            if (occ.clip[idx] > 0 || occ.gameclip.get(idx)) grid.gameclip.set(idx);
            if (k != VoxelGrid.AIR) continue;
            long[] g = occ.glass[idx];
            int gc = Occupancy.count(g);
            if (gc >= 128) glass(idx, g);
            else if (occ.clip[idx] >= 256) grid.kind[idx] = VoxelGrid.CLIP;
        }
    }

    boolean waterloggable(int idx) {
        byte k = grid.kind[idx];
        return k == VoxelGrid.SLAB_BOTTOM || k == VoxelGrid.SLAB_TOP || k == VoxelGrid.SHAPED || k == VoxelGrid.GLASS_PANE;
    }

    private void liquid(int idx, int cx, int cy, int cz, long[] w, byte kind) {
        if (w == null) return;
        byte k = grid.kind[idx];
        if (k == VoxelGrid.FULL || k == VoxelGrid.SKY || k == VoxelGrid.WATER || k == VoxelGrid.LAVA) return;
        int free = 512 - Occupancy.count(occ.solid[idx]);
        int wc = Occupancy.count(w);
        boolean above = cz + 1 < n && grid.kind[grid.idx(cx, cy, cz + 1)] == kind
                || cz + 1 < n && kind == VoxelGrid.WATER && (grid.flags[grid.idx(cx, cy, cz + 1)] & VoxelGrid.WATERLOGGED) != 0;
        boolean fill = free > 0 && (2 * wc >= free || above);
        if (!fill) return;
        if (k == VoxelGrid.AIR) grid.kind[idx] = kind;
        else if (kind == VoxelGrid.WATER && waterloggable(idx)) grid.flags[idx] |= VoxelGrid.WATERLOGGED;
    }

    private void glass(int idx, long[] g) {
        Template best = tpl.fullBlock;
        double bc = cost(g, best);
        for (Template t : tpl.all) {
            if (t.family != Family.PANE) continue;
            double c = cost(g, t) + prior(t);
            if (c < bc) { bc = c; best = t; }
        }
        if (best.family == Family.PANE) {
            grid.kind[idx] = VoxelGrid.GLASS_PANE;
            grid.shape[idx] = (short) best.id;
        } else grid.kind[idx] = VoxelGrid.GLASS;
    }
}
