package dev.viasauerbraten.map;

import net.minestom.server.coordinate.Vec;
import net.minestom.server.instance.block.Block;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Sauerbraten has no ladder physics: map ladders are thin stepped geometry (rungs ≤ 4 units apart that
 * the player walks up as stairs), geometry with a ladder texture, or ladder mapmodels. Minecraft needs
 * real {@code ladder} blocks. This pass finds such structures and replaces them by a continuous
 * column of ladders from the floor to the landing it leads to, attached to the wall behind
 * (backing added where the back is open and not player space), waterlogged in water, and removes
 * the thin rung / rail geometry around the column that would block climbing.
 *
 * <p>Coordinates: MC block (x, y, z) == sauer cell (x, z, y).
 */
final class Ladders {
    private Ladders() {}

    /** A placed ladder column (MC coordinates, inclusive y range). */
    record Ladder(int x, int z, int yBottom, int yTop, String facing, String source) {
        int backX() { return x + BACK.get(facing)[0]; }

        int backZ() { return z + BACK.get(facing)[1]; }
    }

    /** facing -> offset (dx, dz) of the supporting block behind the ladder. */
    static final Map<String, int[]> BACK = Map.of("north", new int[]{0, 1}, "south", new int[]{0, -1},
            "west", new int[]{1, 0}, "east", new int[]{-1, 0});
    private static final int[][] DIRS = {{0, 1}, {0, -1}, {1, 0}, {-1, 0}};
    private static final int MAX_EXTEND_UP = 12, MAX_EXTEND_DOWN = 3;

    static boolean isLadderName(String s) {
        String n = s.toLowerCase(Locale.ROOT);
        return n.contains("ladder") || n.contains("leiter");
    }

    static String facingForBack(int dx, int dz) {
        if (dz > 0) return "north";
        if (dz < 0) return "south";
        if (dx > 0) return "west";
        return "east";
    }

    // ------------------------------------------------------------------ cell classification

    /** Thin horizontal bar(s): every solid layer run ≤ 2 units thick, footprint a bar (≤ 3 units thin, ≥ 5 long). */
    static boolean isRung(long[] m) {
        if (m == null || m == Occupancy.FULL || Occupancy.count(m) > 128) return false;
        int run = 0;
        long foot = 0;
        for (int z = 0; z < 8; z++) {
            if (m[z] != 0) {
                if (++run > 2) return false;
                foot |= m[z];
            } else run = 0;
        }
        if (foot == 0) return false;
        int[] e = extent(foot);
        int ex = e[1] - e[0] + 1, ey = e[3] - e[2] + 1;
        return Math.min(ex, ey) <= 3 && Math.max(ex, ey) >= 5;
    }

    /**
     * Thin vertical (possibly leaning) post, e.g. a ladder rail or its end sticking out above a floor:
     * one run of ≥ 3 layers with ≤ 4 units each, ≤ 4x4 overall.
     */
    static boolean isRail(long[] m) {
        if (m == null || m == Occupancy.FULL || Occupancy.count(m) > 32) return false;
        long foot = 0;
        int first = -1, last = -1;
        for (int z = 0; z < 8; z++) {
            if (m[z] == 0) continue;
            if (Long.bitCount(m[z]) > 4 || last >= 0 && last != z - 1) return false;
            if (first < 0) first = z;
            last = z;
            foot |= m[z];
        }
        if (first < 0 || last - first < 2) return false;
        int[] e = extent(foot);
        return e[1] - e[0] < 4 && e[3] - e[2] < 4;
    }

    /** {minX, maxX, minY, maxY} of a 64-bit layer mask (bit = y*8+x). */
    static int[] extent(long foot) {
        int x0 = 8, x1 = -1, y0 = 8, y1 = -1;
        for (int b = 0; b < 64; b++)
            if ((foot >>> b & 1L) != 0) {
                int x = b & 7, y = b >> 3;
                x0 = Math.min(x0, x); x1 = Math.max(x1, x);
                y0 = Math.min(y0, y); y1 = Math.max(y1, y);
            }
        return new int[]{x0, x1, y0, y1};
    }

    // ------------------------------------------------------------------ placement

    static List<Ladder> place(BlockGrid out, Occupancy occ, VoxelGrid vox, TextureSlots slots, BlockMapper mapper,
                              MapEntities ents, List<String> modelNames, PlayerSpace space) {
        Ctx c = new Ctx(out, occ, space, mapper);
        List<Ladder> res = new ArrayList<>();
        int n = occ.n;

        // 1. thin stepped geometry: vertical chains of rung cells
        Set<Integer> rungs = new HashSet<>();
        for (int i = 0; i < occ.solid.length; i++) if (isRung(occ.solid[i])) rungs.add(i);
        Set<Integer> seen = new HashSet<>();
        for (int start : rungs) {
            if (!seen.add(start)) continue;
            List<int[]> group = new ArrayList<>();
            ArrayDeque<Integer> q = new ArrayDeque<>(List.of(start));
            while (!q.isEmpty()) {
                int i = q.poll();
                int cx = i % n, cy = (i / n) % n, cz = i / (n * n);
                group.add(new int[]{cx, cy, cz});
                for (int dz = -1; dz <= 1; dz++)
                    for (int dy = -1; dy <= 1; dy++)
                        for (int dx = -1; dx <= 1; dx++) {
                            if (!occ.inside(cx + dx, cy + dy, cz + dz)) continue;
                            int j = occ.idx(cx + dx, cy + dy, cz + dz);
                            if (rungs.contains(j) && seen.add(j)) q.add(j);
                        }
            }
            Ladder l = fromRungGroup(c, group, vox, slots);
            if (l != null) res.add(l);
        }

        // 2. geometry with a ladder texture: ladders in front of the textured faces
        Map<String, TreeSet<Integer>> faces = new HashMap<>();
        Map<Integer, Boolean> ladderTex = new HashMap<>();
        for (int cz = 0; cz < n; cz++)
            for (int cy = 0; cy < n; cy++)
                for (int cx = 0; cx < n; cx++) {
                    int idx = vox.idx(cx, cy, cz);
                    int vs = vox.vslot[idx];
                    if (vs < 0 || vox.kind[idx] == VoxelGrid.AIR) continue;
                    if (!ladderTex.computeIfAbsent(vs, v -> isLadderName(slots.textureOf(v)))) continue;
                    if (isRung(occ.solid[idx])) continue; // handled as geometry
                    for (int[] d : DIRS) {
                        int nx = cx + d[0], nz = cy + d[1];
                        if (!out.inside(nx, cz, nz) || c.collidable(nx, cz, nz)) continue;
                        faces.computeIfAbsent(nx + "," + nz + "," + (-d[0]) + "," + (-d[1]), k -> new TreeSet<>()).add(cz);
                    }
                }
        for (var e : faces.entrySet()) {
            String[] p = e.getKey().split(",");
            int x = Integer.parseInt(p[0]), z = Integer.parseInt(p[1]), bx = Integer.parseInt(p[2]), bz = Integer.parseInt(p[3]);
            Integer runStart = null, prev = null;
            for (int y : e.getValue()) {
                if (prev == null || y != prev + 1) {
                    if (runStart != null && prev - runStart >= 1) addIfFree(res, build(c, x, z, runStart, prev, bx, bz, "texture"));
                    runStart = y;
                }
                prev = y;
            }
            if (runStart != null && prev - runStart >= 1) addIfFree(res, build(c, x, z, runStart, prev, bx, bz, "texture"));
        }

        // 3. ladder mapmodels
        for (MapEntities.Ent e : ents.mapmodels()) {
            int mi = e.mapmodelIndex();
            if (mi < 0 || mi >= modelNames.size() || !isLadderName(modelNames.get(mi))) continue;
            Vec p = e.mcPos();
            int x = (int) Math.floor(p.x()), z = (int) Math.floor(p.z()), y = (int) Math.floor(p.y() + 0.01);
            if (!out.inside(x, y, z)) continue;
            // the model faces its yaw; the wall is behind it. Prefer that side, else any solid side.
            double yaw = Math.toRadians(e.attr1());
            int fx = (int) Math.round(-Math.sin(yaw)), fz = (int) Math.round(Math.cos(yaw));
            int[] back = null;
            List<int[]> order = new ArrayList<>();
            order.add(new int[]{-fx, -fz});
            for (int[] d : DIRS) order.add(d);
            for (int[] d : order) {
                if (d[0] != 0 && d[1] != 0 || d[0] == 0 && d[1] == 0) continue;
                if (c.collidable(x + d[0], y + 1, z + d[1])) { back = d; break; }
            }
            if (back == null) continue;
            addIfFree(res, build(c, x, z, y, y + 2, back[0], back[1], "mapmodel #" + e.index()));
        }
        return res;
    }

    private static void addIfFree(List<Ladder> res, Ladder l) {
        if (l != null) res.add(l);
    }

    private static Ladder fromRungGroup(Ctx c, List<int[]> group, VoxelGrid vox, TextureSlots slots) {
        int minX = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, minY = Integer.MAX_VALUE, maxY = Integer.MIN_VALUE,
                minZ = Integer.MAX_VALUE, maxZ = Integer.MIN_VALUE;
        Map<Long, Integer> perColumn = new HashMap<>();
        for (int[] g : group) {
            minX = Math.min(minX, g[0]); maxX = Math.max(maxX, g[0]);
            minY = Math.min(minY, g[1]); maxY = Math.max(maxY, g[1]);
            minZ = Math.min(minZ, g[2]); maxZ = Math.max(maxZ, g[2]);
            perColumn.merge(((long) g[0] << 32) | g[1], 1, Integer::sum);
        }
        // a ladder: at least 3 cells (24 units) tall, at most 2 cells wide (a lean of one cell)
        if (maxZ - minZ < 2 || maxX - minX > 1 || maxY - minY > 1) return null;
        long col = perColumn.entrySet().stream().max(Map.Entry.comparingByValue()).orElseThrow().getKey();
        int cx = (int) (col >> 32), cy = (int) col;
        if (perColumn.get(col) < 3) return null;
        // thin axis and the side the rungs lean against
        long foot = 0;
        int colMin = Integer.MAX_VALUE, colMax = Integer.MIN_VALUE;
        for (int[] g : group) {
            if (g[0] != cx || g[1] != cy) continue;
            colMin = Math.min(colMin, g[2]);
            colMax = Math.max(colMax, g[2]);
            long[] m = c.occ.solid[c.occ.idx(g[0], g[1], g[2])];
            for (int z = 0; z < 8; z++) foot |= m[z];
        }
        int[] e = extent(foot);
        boolean thinIsX = e[1] - e[0] < e[3] - e[2];
        // absolute rung position (units along the thin axis) per height: a leaning ladder rests on the wall its
        // top is closer to; a straight one is attached on the side its rungs sit on
        double[] lo = centroid(c, group, thinIsX, minZ), hi = centroid(c, group, thinIsX, maxZ);
        double cellOrigin = (thinIsX ? cx : cy) * 8.0;
        int sign;
        if (Math.abs(hi[0] - lo[0]) >= 1.0) sign = hi[0] > lo[0] ? 1 : -1;
        else {
            double local = (lo[0] + hi[0]) / 2 - cellOrigin;
            if (local > 4.0) sign = 1;
            else if (local < 3.0) sign = -1;
            else {
                int pos = 0, neg = 0;
                for (int y = colMin; y <= colMax; y++) {
                    if (thinIsX) { if (c.collidable(cx + 1, y, cy)) pos++; if (c.collidable(cx - 1, y, cy)) neg++; }
                    else { if (c.collidable(cx, y, cy + 1)) pos++; if (c.collidable(cx, y, cy - 1)) neg++; }
                }
                sign = pos >= neg ? 1 : -1;
            }
        }
        int bx = thinIsX ? sign : 0, bz = thinIsX ? 0 : sign;
        // rung texture -> backing material
        int vs = vox.vslot(cx, cy, colMin);
        c.backing = vs >= 0 ? c.mapper.blockFor(slots.textureOf(vs)) : Block.SPRUCE_PLANKS;
        if (LoadedMap.collisionTop(c.backing) < 1) c.backing = Block.SPRUCE_PLANKS;
        return build(c, cx, cy, colMin, Math.max(colMax, maxZ), bx, bz, "geometry");
    }

    /** {mean position along the thin axis (absolute units), unit count} of the rung units in cell layer cz. */
    private static double[] centroid(Ctx c, List<int[]> group, boolean thinIsX, int cz) {
        double sum = 0;
        int cnt = 0;
        for (int[] g : group) {
            if (g[2] != cz) continue;
            long[] m = c.occ.solid[c.occ.idx(g[0], g[1], g[2])];
            for (int z = 0; z < 8; z++)
                for (int b = 0; b < 64; b++)
                    if ((m[z] >>> b & 1L) != 0) { sum += thinIsX ? g[0] * 8 + (b & 7) + 0.5 : g[1] * 8 + (b >> 3) + 0.5; cnt++; }
        }
        return new double[]{cnt == 0 ? 0 : sum / cnt, cnt};
    }

    /**
     * Places a ladder column at MC (x, z) from yb (extended down to the floor) up to the landing above yt,
     * attached to the side (bx, bz).
     */
    private static Ladder build(Ctx c, int x, int z, int yb, int yt, int bx, int bz, String source) {
        BlockGrid g = c.out;
        if (!g.inside(x, yb, z) || !g.inside(x, yt, z)) return null;
        for (int y = yb; y <= yt; y++) if (!c.replaceable(x, y, z)) return null;
        for (int k = 0; k < MAX_EXTEND_DOWN && yb > 1 && !c.collidable(x, yb - 1, z) && !isLadder(g.get(x, yb - 1, z)); k++) yb--;
        // remove the thin rung / rail geometry around the column that would block climbing / the exit
        clearThin(c, x, z, yb - 1, yt + 2, yb, yt);
        int top = yt;
        for (int y = yt; y <= yt + MAX_EXTEND_UP && g.inside(x, y, z); y++) {
            if (!c.replaceable(x, y, z)) break;
            if (y > yb + 1 && exit(c, x, y, z, bx, bz)) { top = y; break; }
        }
        clearThin(c, x, z, yt + 3, top + 2, yb, top);
        String facing = facingForBack(bx, bz);
        for (int y = yb; y <= top; y++) {
            boolean wet = c.wet(x, y, z);
            g.set(x, y, z, Block.LADDER.withProperty("facing", facing).withProperty("waterlogged", Boolean.toString(wet)));
            // attach to the wall: fill the cell behind unless it is open player space (a one block deep
            // nook between ladder and wall is filled too)
            if (y < top && !c.collidable(x + bx, y, z + bz)
                    && (!c.space.mcClear(x + bx, y, z + bz) || c.collidable(x + 2 * bx, y, z + 2 * bz)))
                g.set(x + bx, y, z + bz, c.wet(x + bx, y, z + bz) && c.backing.getProperty("waterlogged") != null
                        ? c.backing.withProperty("waterlogged", "true") : c.backing);
        }
        return new Ladder(x, z, yb, top, facing, source);
    }

    /** Removes rung / rail cells in the 3x3 columns around (x, z) for y in [y0, y1] (except the ladder column itself). */
    private static void clearThin(Ctx c, int x, int z, int y0, int y1, int colFrom, int colTo) {
        BlockGrid g = c.out;
        for (int y = y0; y <= y1; y++)
            for (int dx = -1; dx <= 1; dx++)
                for (int dz = -1; dz <= 1; dz++) {
                    int px = x + dx, pz = z + dz;
                    if (dx == 0 && dz == 0 && y >= colFrom && y <= colTo) continue;
                    if (!g.inside(px, y, pz) || !c.occ.inside(px, pz, y)) continue;
                    long[] m = c.occ.solid[c.occ.idx(px, pz, y)];
                    if (!(isRung(m) || isRail(m)) || !c.collidable(px, y, pz)) continue;
                    g.set(px, y, pz, c.wet(px, y, pz) ? Block.WATER : Block.AIR);
                }
    }

    /** A player at the top of the column can step off at level y onto a side that isn't the back. */
    static boolean exit(Ctx c, int x, int y, int z, int bx, int bz) {
        for (int[] d : DIRS) {
            if (d[0] == bx && d[1] == bz) continue;
            int nx = x + d[0], nz = z + d[1];
            if (!c.out.inside(nx, y, nz)) continue;
            double t = LoadedMap.collisionTop(c.out.get(nx, y, nz));
            double feet;
            if (t > 0 && t <= 0.6) feet = y + t;
            else if (t == 0 && LoadedMap.collisionTop(c.out.get(nx, y - 1, nz)) >= 0.9) feet = y;
            else continue;
            boolean room = true;
            for (int yy = y + 1; yy <= (int) Math.floor(feet + 1.875 - 1e-9); yy++) if (c.collidable(nx, yy, nz)) room = false;
            if (room) return true;
        }
        return false;
    }

    static boolean isLadder(Block b) { return b.compare(Block.LADDER); }

    static final class Ctx {
        final BlockGrid out;
        final Occupancy occ;
        final PlayerSpace space;
        final BlockMapper mapper;
        Block backing = Block.SPRUCE_PLANKS;

        Ctx(BlockGrid out, Occupancy occ, PlayerSpace space, BlockMapper mapper) {
            this.out = out;
            this.occ = occ;
            this.space = space;
            this.mapper = mapper;
        }

        boolean collidable(int x, int y, int z) {
            if (!out.inside(x, y, z)) return true;
            return LoadedMap.collisionTop(out.get(x, y, z)) > 0;
        }

        /** Column cell may become a ladder: passable in MC, or (nearly) empty / thin in sauer. */
        boolean replaceable(int x, int y, int z) {
            if (!out.inside(x, y, z)) return false;
            Block b = out.get(x, y, z);
            if (!collidable(x, y, z) || isLadder(b)) return true;
            long[] m = occ.solid[occ.idx(x, z, y)];
            return Occupancy.count(m) <= 128;
        }

        boolean wet(int x, int y, int z) {
            Block b = out.get(x, y, z);
            if (b.compare(Block.WATER) || "true".equals(b.getProperty("waterlogged"))) return true;
            return Occupancy.count(occ.water[occ.idx(x, z, y)]) >= 256;
        }
    }
}
