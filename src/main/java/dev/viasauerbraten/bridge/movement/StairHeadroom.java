package dev.viasauerbraten.bridge.movement;

import dev.viasauerbraten.map.BlockGrid;
import net.minestom.server.collision.Shape;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.instance.block.Block;

/**
 * The MC player is 2.6 blocks tall (so it can't slip through window openings), but a sauer player is only
 * 15 units = 1.875 blocks tall and fits through stairwells with little headroom. While the player is on or right
 * next to steps (stairs, bottom slabs, closed trapdoors) the height is reduced to the measured headroom over those
 * steps (never below the sauer height); away from steps it grows back to 2.6 as soon as there is room.
 * Shrinking only near steps keeps windows closed: jumping through an opening never shrinks the player.
 */
final class StairHeadroom {
    private StairHeadroom() {}

    static final double FULL_HEIGHT = 1.8 * PhysicsProfile.PLAYER_SCALE;   // 2.6
    static final double SAUER_HEIGHT = 15.0 / 8.0;                       // 1.875
    static final double MARGIN = 0.08;
    /** Half the player width at full scale (0.6 * 1.444 / 2), used to probe the columns the body covers. */
    private static final double HALF_WIDTH = 0.3 * PhysicsProfile.PLAYER_SCALE;

    /** Desired player height in blocks for the feet position {@code p}. */
    static double desiredHeight(BlockGrid g, Pos p, double currentHeight) {
        int fx = (int) Math.floor(p.x()), fy = (int) Math.floor(p.y()), fz = (int) Math.floor(p.z());
        // ladders (Ladders.java turns sauer rung ladders into MC ladders): sauer-sized while near one, so the player
        // fits next to the ladder in 1-block shafts and through the hatch / low exit at the top
        if (nearLadder(g, fx, fy, fz)) return SAUER_HEIGHT;
        boolean nearSteps = false;
        double minClear = Double.MAX_VALUE;
        for (int dy = -1; dy <= 1; dy++)
            for (int dz = -1; dz <= 1; dz++)
                for (int dx = -1; dx <= 1; dx++) {
                    int x = fx + dx, y = fy + dy, z = fz + dz;
                    Block b = g.get(x, y, z);
                    if (!isStep(b)) continue;
                    double top = y + top(b);
                    double clear = ceilingAbove(g, x, z, top) - top;
                    // only steps a sauer player can actually stand on (roof edges / decorative stairs under
                    // other geometry have less room and must not shrink the player)
                    if (clear < SAUER_HEIGHT) continue;
                    nearSteps = true;
                    minClear = Math.min(minClear, clear);
                }
        double here = Double.MAX_VALUE;
        for (int sx = -1; sx <= 1; sx += 2)
            for (int sz = -1; sz <= 1; sz += 2) {
                int cx = (int) Math.floor(p.x() + sx * HALF_WIDTH), cz = (int) Math.floor(p.z() + sz * HALF_WIDTH);
                here = Math.min(here, ceilingAbove(g, cx, cz, p.y()) - p.y());
            }
        if (nearSteps) {
            double h = Math.min(FULL_HEIGHT, Math.min(minClear, here) - MARGIN);
            return Math.clamp(h, SAUER_HEIGHT, FULL_HEIGHT);
        }
        // away from steps: only grow back (never shrink), as far as the room above allows
        return Math.clamp(Math.max(currentHeight, Math.min(FULL_HEIGHT, here - MARGIN)), SAUER_HEIGHT, FULL_HEIGHT);
    }

    static boolean nearLadder(BlockGrid g, int fx, int fy, int fz) {
        for (int dy = -1; dy <= 3; dy++)
            for (int dz = -1; dz <= 1; dz++)
                for (int dx = -1; dx <= 1; dx++)
                    if (g.get(fx + dx, fy + dy, fz + dz).compare(Block.LADDER)) return true;
        return false;
    }

    static boolean isStep(Block b) {
        if (b.air()) return false;
        String k = b.key().value();
        if (k.endsWith("_stairs")) return true;
        if (k.endsWith("_slab")) return "bottom".equals(b.getProperty("type"));
        if (k.endsWith("_trapdoor")) return "false".equals(b.getProperty("open"));
        return false;
    }

    private static double top(Block b) {
        Shape s = b.registry().collisionShape();
        return s.relativeEnd().y();
    }

    /** Y of the lowest collision surface above {@code fromY} in column (x, z), searching 4 blocks up. */
    static double ceilingAbove(BlockGrid g, int x, int z, double fromY) {
        int y0 = (int) Math.floor(fromY);
        for (int y = y0; y <= y0 + 4; y++) {
            if (!g.inside(x, y, z)) return y >= g.sizeY() ? Double.MAX_VALUE : y;
            Block b = g.get(x, y, z);
            if (b.air() || b.compare(Block.WATER) || b.compare(Block.LIGHT)) continue;
            Shape s = b.registry().collisionShape();
            double start = s.relativeStart().y(), end = s.relativeEnd().y();
            if (end <= start) continue; // no collision
            double bottom = y + start;
            if (bottom > fromY + 1e-3) return bottom;
            if (y + end > fromY + 1e-3 && y > y0) return bottom; // a block reaching into our space from above
        }
        return Double.MAX_VALUE;
    }
}
