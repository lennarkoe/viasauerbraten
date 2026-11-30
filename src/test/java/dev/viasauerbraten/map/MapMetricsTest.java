package dev.viasauerbraten.map;

import net.minestom.server.coordinate.Pos;
import net.minestom.server.instance.block.Block;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Quantitative before/after comparison of the conversion against the exact octree occupancy:
 * "before" = the previous sampling voxelizer ({@link LegacyVoxelizer}), "after" = the current
 * {@link LoadedMap#blocks()}.
 */
class MapMetricsTest {
    static LoadedMap map;
    static Occupancy occ;
    static BlockGrid before;

    /** Static fields outlive the class in the shared test JVM: release the map for the next test class. */
    @AfterAll
    static void release() {
        map = null;
        occ = null;
        before = null;
    }

    @BeforeAll
    static void load() throws Exception {
        map = new MapRepository(Path.of("build/tmpcache-offline"), MapRepository.DEFAULT_SVN, false).load("venice");
        occ = Occupancy.build(map.sauer());
        byte[] kinds = LegacyVoxelizer.voxelize(map.sauer());
        int n = occ.n;
        before = new BlockGrid(n, n, n);
        for (int cz = 0; cz < n; cz++)
            for (int cy = 0; cy < n; cy++)
                for (int cx = 0; cx < n; cx++) {
                    Block b = switch (kinds[(cz * n + cy) * n + cx]) {
                        case VoxelGrid.FULL -> Block.STONE;
                        case VoxelGrid.SLAB_BOTTOM -> Block.SMOOTH_STONE_SLAB.withProperty("type", "bottom");
                        case VoxelGrid.SLAB_TOP -> Block.SMOOTH_STONE_SLAB.withProperty("type", "top");
                        case VoxelGrid.WATER -> Block.WATER;
                        case VoxelGrid.LAVA -> Block.LAVA;
                        case VoxelGrid.GLASS -> Block.GLASS;
                        case VoxelGrid.CLIP -> Block.BARRIER;
                        default -> Block.AIR;
                    };
                    if (!b.air()) before.set(cx, cz, cy, b);
                }
    }

    /** Unit solid mask of a placed block: outline shape (barrier = full, liquids / light = empty). */
    static boolean[] unitMask(Block b) {
        if (b.air() || b.compare(Block.WATER) || b.compare(Block.LAVA) || b.compare(Block.LIGHT)) return null;
        if (b.compare(Block.BARRIER)) return FULL;
        return UnitRender.mask(b);
    }

    static final boolean[] FULL = filled();
    static final Map<String, Long> EXTRA_BY = new TreeMap<>(), MISS_BY = new TreeMap<>();

    static boolean allTrue(boolean[] b) {
        if (b == null) return false;
        for (boolean v : b) if (!v) return false;
        return true;
    }

    static boolean[] filled() {
        boolean[] a = new boolean[512];
        java.util.Arrays.fill(a, true);
        return a;
    }

    record Err(long solid, long miss, long extra, long mixedSolid, long mixedMiss, long mixedExtra, int cellsWrong, long extraRounding) {}

    static Err error(BlockGrid g) {
        long solid = 0, miss = 0, extra = 0, ms = 0, mm = 0, me = 0, round = 0;
        int wrong = 0;
        int n = occ.n;
        for (int cz = 0; cz < n; cz++)
            for (int cy = 0; cy < n; cy++)
                for (int cx = 0; cx < n; cx++) {
                    long[] m = occ.solid[occ.idx(cx, cy, cz)];
                    Block blk = g.get(cx, cz, cy);
                    boolean[] b = blk.compare(Block.BARRIER) ? null : unitMask(blk); // barriers are clip material, not geometry
                    if (blk.compare(Block.BARRIER) && m != null && m == Occupancy.FULL) b = FULL; // sky textured solid
                    if (m == null && b == null) continue;
                    boolean mixed = m != null && m != Occupancy.FULL;
                    int s = 0, mi = 0, ex = 0;
                    for (int z = 0; z < 8; z++)
                        for (int y = 0; y < 8; y++)
                            for (int x = 0; x < 8; x++) {
                                boolean a = Occupancy.get(m, x, y, z), c = b != null && b[(z * 8 + y) * 8 + x];
                                if (a) s++;
                                if (a && !c) mi++;
                                if (!a && c) ex++;
                            }
                    solid += s; miss += mi; extra += ex;
                    if (mixed) { ms += s; mm += mi; me += ex; }
                    if (mixed && s >= 256 && allTrue(b)) round += ex;
                    else if (mixed && g == map.blocks()) {
                        String fam = blk.key().value().replaceAll("^.*_(slab|stairs|wall|fence|trapdoor|bars|pane)$", "$1");
                        if (allTrue(b)) fam = "full";
                        EXTRA_BY.merge(fam.length() > 12 ? "other" : fam, (long) ex, Long::sum);
                        MISS_BY.merge(fam.length() > 12 && !fam.startsWith("full") ? "other" : fam, (long) mi, Long::sum);
                    }
                    if (mi + ex > 128) wrong++;
                }
        return new Err(solid, miss, extra, ms, mm, me, wrong, round);
    }

    static String fmt(Err e) {
        return String.format("missing %d + extra %d = %.2f%% of %d solid units (cells off by > 1/4: %d); mixed cells only: missing %d + extra %d = %.1f%% of %d; of the extra, %d units are cells at least half solid rounded up to full blocks (4-unit walls)",
                e.miss, e.extra, 100.0 * (e.miss + e.extra) / e.solid, e.solid, e.cellsWrong, e.mixedMiss, e.mixedExtra,
                100.0 * (e.mixedMiss + e.mixedExtra) / e.mixedSolid, e.mixedSolid, e.extraRounding);
    }

    /** Cells holding a free standing thin vertical structure (<= 3 units thick in x or y, >= 16 units). */
    static List<int[]> thinCells() {
        List<int[]> l = new ArrayList<>();
        int n = occ.n;
        for (int cz = 0; cz < n; cz++)
            for (int cy = 0; cy < n; cy++)
                for (int cx = 0; cx < n; cx++) {
                    long[] m = occ.solid[occ.idx(cx, cy, cz)];
                    if (m == null || m == Occupancy.FULL || Occupancy.count(m) < 16) continue;
                    long fp = 0;
                    int zlo = 8, zhi = -1;
                    for (int z = 0; z < 8; z++) { fp |= m[z]; if (m[z] != 0) { zlo = Math.min(zlo, z); zhi = z; } }
                    if (zhi - zlo + 1 < 4) continue;
                    int xlo = 8, xhi = -1, ylo = 8, yhi = -1;
                    for (int i = 0; i < 8; i++) {
                        if ((fp & (0x0101010101010101L << i)) != 0) { xlo = Math.min(xlo, i); xhi = i; }
                        if ((fp >>> (8 * i) & 0xFF) != 0) { ylo = Math.min(ylo, i); yhi = i; }
                    }
                    if (xhi - xlo + 1 <= 3 || yhi - ylo + 1 <= 3) l.add(new int[]{cx, cy, cz});
                }
        return l;
    }

    static int lost(BlockGrid g, List<int[]> cells) {
        int c = 0;
        for (int[] p : cells) {
            Block b = g.get(p[0], p[2], p[1]);
            if (b.air() || b.compare(Block.WATER) || b.compare(Block.LIGHT)) c++;
        }
        return c;
    }

    /** Cells where sauer water fills at least half of the free volume but MC has neither water nor a waterlogged block. */
    static int waterHoles(BlockGrid g) {
        int c = 0, n = occ.n;
        for (int i = 0; i < occ.water.length; i++) {
            long[] w = occ.water[i];
            if (w == null) continue;
            int free = 512 - Occupancy.count(occ.solid[i]);
            if (2 * Occupancy.count(w) < free) continue;
            int cx = i % n, cy = (i / n) % n, cz = i / (n * n);
            Block b = g.get(cx, cz, cy);
            if (b.compare(Block.WATER) || "true".equals(b.getProperty("waterlogged"))) continue;
            if (b.registry().collisionShape().isFaceFull(net.minestom.server.instance.block.BlockFace.TOP)
                    && b.registry().collisionShape().isFaceFull(net.minestom.server.instance.block.BlockFace.BOTTOM)) continue;
            c++;
        }
        return c;
    }

    static int waterlogged(BlockGrid g) {
        int c = 0;
        for (Map.Entry<Block, Integer> e : g.counts().entrySet()) if ("true".equals(e.getKey().getProperty("waterlogged"))) c += e.getValue();
        return c;
    }

    static int countFamily(BlockGrid g, String... suffixes) {
        int c = 0;
        for (Map.Entry<Block, Integer> e : g.counts().entrySet())
            for (String s : suffixes) if (e.getKey().key().value().endsWith(s)) { c += e.getValue(); break; }
        return c;
    }

    /** spawnAt() for an arbitrary grid (same algorithm as LoadedMap#spawnAt, half-block resolution). */
    static Pos spawn(Reach r, MapEntities.Ent e) {
        var p = e.mcPos();
        int x = (int) Math.floor(p.x()), z = (int) Math.floor(p.z());
        int h = Math.clamp((int) Math.floor(p.y() * 2), 1, r.hy - 2);
        while (h < r.hy - 2 && !r.free(x, h, z)) h++;
        while (h > 1 && r.free(x, h - 1, z) && !r.water.get(r.i(x, h - 1, z))) h--;
        return new Pos(p.x(), h / 2.0, p.z());
    }

    static String reach(BlockGrid g, int maxUpHalf, int clearHalf) {
        Reach r = new Reach(map, g, maxUpHalf, clearHalf);
        List<MapEntities.Ent> starts = map.entities().playerStarts();
        r.flood(spawn(r, starts.getFirst()));
        int reach = 0, total = 0;
        List<String> missing = new ArrayList<>();
        for (MapEntities.Ent e : map.entities().all()) {
            if (!(e.type() == MapEntities.Type.PLAYERSTART || e.type().isItem() || e.type() == MapEntities.Type.BASE)) continue;
            total++;
            if (r.reachedNear(spawn(r, e))) reach++;
            else missing.add(e.type() + "#" + e.index());
        }
        return String.format("%d/%d reachable (%d standing cells) missing %s", reach, total, r.visitedCount(), missing);
    }

    /** Highest solid unit (+1) of a unit column in the exact geometry, 0 when none. */
    static int truthTop(int ux, int uy) {
        int cx = ux >> 3, cy = uy >> 3, x = ux & 7, y = uy & 7;
        for (int cz = occ.n - 1; cz >= 0; cz--) {
            long[] m = occ.solid[occ.idx(cx, cy, cz)];
            if (m == null) continue;
            for (int z = 7; z >= 0; z--) if (Occupancy.get(m, x, y, z)) return cz * 8 + z + 1;
        }
        return 0;
    }

    static int mcTop(BlockGrid g, int ux, int uy) {
        int bx = ux >> 3, bz = uy >> 3, x = ux & 7, y = uy & 7;
        for (int by = g.sizeY() - 1; by >= 0; by--) {
            Block b = g.get(bx, by, bz);
            if (b.air() || b.compare(Block.BARRIER)) continue;
            boolean[] m = unitMask(b);
            if (m == null) continue;
            for (int z = 7; z >= 0; z--) if (m[(z * 8 + y) * 8 + x]) return by * 8 + z + 1;
        }
        return 0;
    }

    /** Top surface (walkable height field seen from above) error in sauer units over all unit columns. */
    static String topError(BlockGrid g) {
        int ws = occ.worldSize;
        long sum = 0, n = 0, le1 = 0, le4 = 0;
        for (int uy = 0; uy < ws; uy++)
            for (int ux = 0; ux < ws; ux++) {
                int d = Math.abs(truthTop(ux, uy) - mcTop(g, ux, uy));
                sum += d;
                n++;
                if (d <= 1) le1++;
                if (d <= 4) le4++;
            }
        return String.format("mean |dz| %.2f units, %.1f%% of columns within 1 unit, %.1f%% within 4 units (half a block)",
                (double) sum / n, 100.0 * le1 / n, 100.0 * le4 / n);
    }

    @Test
    void metrics() {
        BlockGrid after = map.blocks();
        System.out.println("METRIC occupancy error BEFORE: " + fmt(error(before)));
        System.out.println("METRIC occupancy error AFTER:  " + fmt(error(after)));
        System.out.println("METRIC AFTER extra units by MC block family (mixed cells, excluding half-solid->full rounding): " + EXTRA_BY);
        System.out.println("METRIC AFTER missing units by MC block family (mixed cells): " + MISS_BY);
        System.out.println("METRIC top surface BEFORE: " + topError(before));
        System.out.println("METRIC top surface AFTER:  " + topError(after));
        List<int[]> thin = thinCells();
        System.out.printf("METRIC thin vertical structures: %d cells; lost (air) BEFORE %d, AFTER %d%n", thin.size(), lost(before, thin), lost(after, thin));
        System.out.printf("METRIC thin blocks AFTER: trapdoors %d, panes/bars %d, fences %d, walls %d; stairs %d; slabs %d%n",
                countFamily(after, "_trapdoor"), countFamily(after, "_pane", "iron_bars"), countFamily(after, "_fence"),
                countFamily(after, "_wall"), countFamily(after, "_stairs"), countFamily(after, "_slab"));
        System.out.printf("METRIC waterlogged blocks BEFORE %d, AFTER %d; water holes (sauer water >= half the free volume, MC dry) BEFORE %d, AFTER %d%n",
                waterlogged(before), waterlogged(after), waterHoles(before), waterHoles(after));
        for (int clear : new int[]{4, 6})
            for (int up : new int[]{2, 3}) {
                System.out.printf("METRIC reach %s-tall player, step %.1f: BEFORE %s%n", clear == 4 ? "1.8" : "2.6", up / 2.0, reach(before, up, clear));
                System.out.printf("METRIC reach %s-tall player, step %.1f: AFTER  %s%n", clear == 4 ? "1.8" : "2.6", up / 2.0, reach(after, up, clear));
            }
        Err e = error(after), b = error(before);
        assertTrue(e.miss < b.miss, "the conversion must lose less geometry than before");
        assertTrue(lost(after, thin) < thin.size() / 5, "thin structures must be represented");
    }
}
