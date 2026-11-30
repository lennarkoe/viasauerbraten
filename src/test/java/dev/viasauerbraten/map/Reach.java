package dev.viasauerbraten.map;

import net.minestom.server.coordinate.Pos;
import net.minestom.server.instance.block.Block;

import java.util.ArrayDeque;
import java.util.BitSet;

/** Test helper: walkability flood fill on a half-block grid. */
final class Reach {
    final LoadedMap map;
    final BlockGrid g;
    final int n, hy;
    final BitSet solid = new BitSet(), water = new BitSet(), visited = new BitSet();
    final int maxUp;
    /** Free half-blocks a standing player needs (4 = 1.8 blocks tall, 6 = 2.6 blocks). */
    final int clearHalf;

    Reach(LoadedMap map, int maxUpHalf) { this(map, map.blocks(), maxUpHalf, 4); }

    /**
     * Half-block walkability grid. A half block is solid when the block's collision shape covers more
     * than 10% of it (pessimistic: thin walls / bars / fences block their whole cell); water and
     * waterlogged blocks count as swimmable.
     */
    Reach(LoadedMap map, BlockGrid grid, int maxUpHalf, int clearHalf) {
        this.map = map;
        this.g = grid;
        this.n = g.sizeX();
        this.hy = g.sizeY() * 2;
        this.maxUp = maxUpHalf;
        this.clearHalf = clearHalf;
        java.util.Map<Block, int[]> cache = new java.util.HashMap<>();
        for (int y = 0; y < g.sizeY(); y++)
            for (int z = 0; z < n; z++)
                for (int x = 0; x < n; x++) {
                    Block b = g.get(x, y, z);
                    if (b.air() || b.compare(Block.LIGHT)) continue;
                    if (b.compare(Block.WATER) || b.compare(Block.LAVA) || "true".equals(b.getProperty("waterlogged"))) {
                        water.set(i(x, 2 * y, z));
                        water.set(i(x, 2 * y + 1, z));
                        if (b.compare(Block.WATER) || b.compare(Block.LAVA)) continue;
                    }
                    int[] h = cache.computeIfAbsent(b, Reach::halves);
                    if (h[0] != 0) solid.set(i(x, 2 * y, z));
                    if (h[1] != 0) solid.set(i(x, 2 * y + 1, z));
                }
    }

    /** {lower half solid, upper half solid} from the collision shape (4x4x4 samples per half). */
    static int[] halves(Block b) {
        if (b.compare(Block.BARRIER)) return new int[]{1, 1};
        var shape = b.collisionShape();
        var probe = new net.minestom.server.collision.BoundingBox(new net.minestom.server.coordinate.Vec(-1e-4, -1e-4, -1e-4),
                new net.minestom.server.coordinate.Vec(1e-4, 1e-4, 1e-4));
        int[] r = new int[2];
        for (int half = 0; half < 2; half++) {
            int in = 0;
            for (int k = 0; k < 64; k++) {
                double sx = ((k & 3) + 0.5) / 4, sz = (((k >> 2) & 3) + 0.5) / 4, sy = half * 0.5 + (((k >> 4) & 3) + 0.5) / 8;
                if (shape.intersectBox(new net.minestom.server.coordinate.Vec(sx, sy, sz), probe)) in++;
            }
            r[half] = in > 6 ? 1 : 0;
        }
        return r;
    }

    int i(int x, int h, int z) { return (h * n + z) * n + x; }

    boolean free(int x, int h, int z) {
        if (x < 0 || z < 0 || x >= n || z >= n || h < 0) return false;
        if (h >= hy) return true;
        return !solid.get(i(x, h, z));
    }

    boolean clear(int x, int h, int z) {
        for (int k = 0; k < clearHalf; k++) if (!free(x, h + k, z)) return false;
        return true;
    }

    boolean standable(int x, int h, int z) {
        if (!clear(x, h, z)) return false;
        if (h <= 0) return false;
        return !free(x, h - 1, z) || water.get(i(x, h - 1, z)) || water.get(i(x, h, z));
    }

    void flood(Pos start) {
        int x = (int) Math.floor(start.x()), z = (int) Math.floor(start.z()), h = (int) Math.floor(start.y() * 2);
        ArrayDeque<int[]> q = new ArrayDeque<>();
        if (!standable(x, h, z)) { System.out.println("start not standable " + start); }
        visited.set(i(x, h, z));
        q.add(new int[]{x, h, z});
        int[][] d = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
        while (!q.isEmpty()) {
            int[] c = q.poll();
            boolean inWater = water.get(i(c[0], c[1], c[2]));
            // swim up/down inside water
            if (inWater) for (int dh : new int[]{1, -1}) {
                int nh = c[1] + dh;
                if (standable(c[0], nh, c[2]) && !visited.get(i(c[0], nh, c[2]))) { visited.set(i(c[0], nh, c[2])); q.add(new int[]{c[0], nh, c[2]}); }
            }
            for (int[] dd : d) {
                int nx = c[0] + dd[0], nz = c[2] + dd[1];
                if (nx < 0 || nz < 0 || nx >= n || nz >= n) continue;
                int up = inWater ? Math.max(maxUp, 3) : maxUp;
                for (int nh = c[1] + up; nh >= Math.max(1, c[1] - 200); nh--) {
                    if (nh > c[1]) {
                        // need headroom above origin to jump
                        boolean ok = true;
                        for (int k = c[1]; k <= nh + clearHalf - 1; k++) if (!free(c[0], k, c[2])) { ok = false; break; }
                        if (!ok) continue;
                    } else {
                        // falling path in target column must be clear from origin feet level
                        if (!clear(nx, c[1], nz) && nh < c[1]) break;
                    }
                    if (standable(nx, nh, nz)) {
                        if (!visited.get(i(nx, nh, nz))) { visited.set(i(nx, nh, nz)); q.add(new int[]{nx, nh, nz}); }
                        break;
                    }
                    if (nh < c[1] && !free(nx, nh, nz)) break;
                }
            }
        }
    }

    boolean reachedNear(Pos p) {
        int x = (int) Math.floor(p.x()), z = (int) Math.floor(p.z()), h = (int) Math.floor(p.y() * 2);
        for (int dx = -1; dx <= 1; dx++)
            for (int dz = -1; dz <= 1; dz++)
                for (int dh = -2; dh <= 2; dh++) {
                    int xx = x + dx, zz = z + dz, hh = h + dh;
                    if (xx >= 0 && zz >= 0 && xx < n && zz < n && hh >= 0 && hh < hy && visited.get(i(xx, hh, zz))) return true;
                }
        return false;
    }

    int visitedCount() { return visited.cardinality(); }
}
