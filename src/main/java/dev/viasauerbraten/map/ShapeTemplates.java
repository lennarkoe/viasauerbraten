package dev.viasauerbraten.map;

import net.minestom.server.collision.BoundingBox;
import net.minestom.server.collision.Shape;
import net.minestom.server.coordinate.Vec;
import net.minestom.server.instance.block.Block;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Candidate Minecraft block shapes a cell can be represented with, as 512-unit masks in the
 * {@link Occupancy} layout (sauer orientation: x = MC x, y = MC z, z = MC y).
 *
 * <p>The masks are sampled from the vanilla outline shapes Minestom ships (so stair / trapdoor / pane
 * orientations are exactly what the client renders): units covered for more than 3/4 are "full",
 * units covered between 1/4 and 3/4 are "half" (e.g. the 1.5 unit trapdoor plate, the 1 unit pane).
 * Every template is defined on a generic block of its family (stone stairs, oak trapdoor, ...) and
 * re-materialised later with {@link #materialise}.
 */
final class ShapeTemplates {
    /** Families of shapes; {@link MatClass} decides which ones a texture may use. */
    enum Family { AIR, FULL, SLAB, STAIRS, TRAPDOOR, PANE, FENCE, WALL }

    /** Texture material classes for thin shapes. */
    enum MatClass { STONE, WOOD, METAL, GLASS }

    static final class Template {
        final int id;
        final Family family;
        final Block block;      // generic block state (waterlogged=false)
        final long[] full = new long[8], half = new long[8];
        final int fullCount, halfCount;
        /** Bit per side (0 = -x, 1 = +x, 2 = -y, 3 = +y, 4 = -z, 5 = +z): the template covers that whole face. */
        final int faceCover;
        /** For thin plates: the cell side (0..5, same numbering) the plate hugs, -1 otherwise. */
        final int plateSide;

        Template(int id, Family family, Block block, double[] cov) {
            this.id = id;
            this.family = family;
            this.block = block;
            int fc = 0, hc = 0;
            for (int z = 0; z < 8; z++)
                for (int y = 0; y < 8; y++)
                    for (int x = 0; x < 8; x++) {
                        double c = cov[(z * 8 + y) * 8 + x];
                        long bit = 1L << (y * 8 + x);
                        if (c > 0.74) { full[z] |= bit; fc++; }
                        else if (c > 0.24) { half[z] |= bit; hc++; }
                    }
            fullCount = fc;
            halfCount = hc;
            int f = 0;
            for (int side = 0; side < 6; side++) if (coversFace(side)) f |= 1 << side;
            faceCover = f;
            int ps = -1;
            if (family == Family.TRAPDOOR) {
                for (int side = 0; side < 6; side++) if (touchesFace(side)) ps = side;
            }
            plateSide = ps;
        }

        private boolean coversFace(int side) {
            for (int a = 0; a < 8; a++) for (int b = 0; b < 8; b++) if (!unit(side, a, b, true)) return false;
            return true;
        }

        private boolean touchesFace(int side) {
            int n = 0;
            for (int a = 0; a < 8; a++) for (int b = 0; b < 8; b++) if (unit(side, a, b, false)) n++;
            return n == 64;
        }

        /** Unit on the face layer of {@code side} at face coords (a, b): full (or full-or-half). */
        private boolean unit(int side, int a, int b, boolean fullOnly) {
            int d = side >> 1, l = (side & 1) != 0 ? 7 : 0;
            int x, y, z;
            switch (d) {
                case 0 -> { x = l; y = a; z = b; }
                case 1 -> { x = a; y = l; z = b; }
                default -> { x = a; y = b; z = l; }
            }
            long bit = 1L << (y * 8 + x);
            return (full[z] & bit) != 0 || (!fullOnly && (half[z] & bit) != 0);
        }

        @Override public String toString() { return family + " " + block.state(); }
    }

    private static volatile ShapeTemplates instance;

    final List<Template> all;
    final Template air, fullBlock, slabBottom, slabTop;

    static ShapeTemplates get() {
        ShapeTemplates s = instance;
        if (s == null) {
            synchronized (ShapeTemplates.class) {
                s = instance;
                if (s == null) instance = s = new ShapeTemplates();
            }
        }
        return s;
    }

    private ShapeTemplates() {
        List<Template> l = new ArrayList<>();
        l.add(new Template(0, Family.AIR, Block.AIR, new double[512]));
        l.add(new Template(1, Family.FULL, Block.STONE, sample(Block.STONE)));
        l.add(new Template(2, Family.SLAB, Block.SMOOTH_STONE_SLAB.withProperty("type", "bottom"),
                sample(Block.SMOOTH_STONE_SLAB.withProperty("type", "bottom"))));
        l.add(new Template(3, Family.SLAB, Block.SMOOTH_STONE_SLAB.withProperty("type", "top"),
                sample(Block.SMOOTH_STONE_SLAB.withProperty("type", "top"))));
        for (String facing : new String[]{"north", "east", "south", "west"})
            for (String half : new String[]{"bottom", "top"})
                for (String shape : new String[]{"straight", "inner_left", "inner_right", "outer_left", "outer_right"}) {
                    // inner_right/outer_right duplicate other facings' left variants: keep them anyway
                    Block b = Block.STONE_STAIRS.withProperties(Map.of("facing", facing, "half", half, "shape", shape, "waterlogged", "false"));
                    l.add(new Template(l.size(), Family.STAIRS, b, sample(b)));
                }
        for (String facing : new String[]{"north", "east", "south", "west"}) {
            Block b = Block.OAK_TRAPDOOR.withProperties(Map.of("facing", facing, "open", "true", "half", "bottom", "waterlogged", "false"));
            l.add(new Template(l.size(), Family.TRAPDOOR, b, sample(b)));
        }
        for (String half : new String[]{"bottom", "top"}) {
            Block b = Block.OAK_TRAPDOOR.withProperties(Map.of("facing", "north", "open", "false", "half", half, "waterlogged", "false"));
            l.add(new Template(l.size(), Family.TRAPDOOR, b, sample(b)));
        }
        for (int m = 0; m < 16; m++) {
            Map<String, String> p = arms(m, "true", "false");
            Block pane = Block.GLASS_PANE.withProperties(p);
            l.add(new Template(l.size(), Family.PANE, pane, sample(pane)));
            Block fence = Block.OAK_FENCE.withProperties(p);
            l.add(new Template(l.size(), Family.FENCE, fence, sample(fence)));
        }
        for (int m = 0; m < 16; m++)
            for (String up : new String[]{"true", "false"}) {
                if (up.equals("false") && m == 0) continue;
                Map<String, String> p = new java.util.HashMap<>(arms(m, "tall", "none"));
                p.put("up", up);
                Block wall = Block.COBBLESTONE_WALL.withProperties(p);
                l.add(new Template(l.size(), Family.WALL, wall, sample(wall)));
            }
        all = Collections.unmodifiableList(l);
        air = l.get(0);
        fullBlock = l.get(1);
        slabBottom = l.get(2);
        slabTop = l.get(3);
    }

    /** Open trapdoor whose plate hugs cell side {@code side} (0..3), or closed trapdoor for 4 (bottom) / 5 (top). */
    Template trapdoor(int side) {
        for (Template t : all) if (t.family == Family.TRAPDOOR && t.plateSide == side) return t;
        throw new IllegalStateException("no trapdoor for side " + side);
    }

    /**
     * Pane / fence / wall with arms (bit 1 = north (-y), 2 = east (+x), 4 = south (+y), 8 = west (-x)); walls
     * additionally take {@code post} (the "up" property).
     */
    Template cross(Family f, int armMask, boolean post) {
        for (Template t : all) {
            if (t.family != f) continue;
            if (arms(t.block) != armMask) continue;
            if (f == Family.WALL && Boolean.parseBoolean(t.block.getProperty("up")) != (post || armMask == 0)) continue;
            return t;
        }
        throw new IllegalStateException("no " + f + " template for arms " + armMask);
    }

    static int arms(Block b) {
        int m = 0;
        String[] dirs = {"north", "east", "south", "west"};
        for (int i = 0; i < 4; i++) {
            String v = b.getProperty(dirs[i]);
            if (v != null && !v.equals("false") && !v.equals("none")) m |= 1 << i;
        }
        return m;
    }

    private static Map<String, String> arms(int m, String on, String off) {
        return Map.of("north", (m & 1) != 0 ? on : off, "east", (m & 2) != 0 ? on : off,
                "south", (m & 4) != 0 ? on : off, "west", (m & 8) != 0 ? on : off, "waterlogged", "false");
    }

    private static final BoundingBox PROBE = new BoundingBox(new Vec(-1e-4, -1e-4, -1e-4), new Vec(1e-4, 1e-4, 1e-4));

    /** Fractional coverage of each unit (sauer orientation) by the block's outline shape (4^3 subsamples). */
    static double[] sample(Block b) {
        Shape s = b.outlineShape();
        double[] cov = new double[512];
        for (int z = 0; z < 8; z++)
            for (int y = 0; y < 8; y++)
                for (int x = 0; x < 8; x++) {
                    int in = 0;
                    for (int k = 0; k < 64; k++) {
                        double sx = (x + ((k & 3) + 0.5) / 4) / 8, sy = (y + (((k >> 2) & 3) + 0.5) / 4) / 8,
                                sz = (z + (((k >> 4) & 3) + 0.5) / 4) / 8;
                        // sauer (x, y, z) -> MC (x, z, y)
                        if (s.intersectBox(new Vec(sx, sz, sy), PROBE)) in++;
                    }
                    cov[(z * 8 + y) * 8 + x] = in / 64.0;
                }
        return cov;
    }

    /** Re-materialises a generic template block as {@code target} (keeps the shape properties). */
    static Block materialise(Template t, Block target, boolean waterlogged) {
        Block b = target;
        for (Map.Entry<String, String> e : t.block.properties().entrySet()) {
            if (b.getProperty(e.getKey()) == null) continue;
            b = b.withProperty(e.getKey(), e.getValue());
        }
        if (b.getProperty("waterlogged") != null) b = b.withProperty("waterlogged", waterlogged ? "true" : "false");
        return b;
    }
}
