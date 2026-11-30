package dev.viasauerbraten.map;

import net.minestom.server.coordinate.Vec;
import net.minestom.server.instance.block.Block;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Simple vanilla stand-ins for the obvious mapmodels (lamps, plants, trees, benches, chairs, barrels,
 * crates, pots). Model names come from the map cfg ({@code mmodel "name"}) or, when the cfg defines
 * none, from the default list ({@code maps/default_map_models.txt}). Stand-ins are only placed into
 * air (never replace map geometry) and are decorative only: nothing collidable inside the space a sauer
 * player can occupy ({@link PlayerSpace}); unknown models are skipped; ladder models become real ladders
 * ({@link Ladders}).
 */
final class MapModels {
    private MapModels() {}

    static List<String> names(String cfg) {
        List<String> l = new ArrayList<>();
        if (cfg != null)
            for (List<String> cmd : TextureSlots.parse(cfg)) {
                if (cmd.isEmpty()) continue;
                if (cmd.getFirst().equals("mapmodelreset")) l.clear();
                else if (cmd.getFirst().equals("mmodel") && cmd.size() >= 2) l.add(cmd.get(1));
                else if (cmd.getFirst().equals("mapmodel") && cmd.size() >= 5) l.add(cmd.get(4));
            }
        if (!l.isEmpty()) return l;
        try (InputStream in = MapModels.class.getClassLoader().getResourceAsStream("maps/default_map_models.txt")) {
            if (in == null) return l;
            for (String line : new String(in.readAllBytes(), StandardCharsets.UTF_8).split("\n")) {
                String t = line.trim();
                if (!t.isEmpty() && !t.startsWith("#")) l.add(t);
            }
        } catch (IOException ignored) {
            // no stand-ins
        }
        return l;
    }

    /** One block placed for a mapmodel stand-in (MC coordinates). */
    record Placed(int entity, String model, int x, int y, int z, Block block) {}

    /**
     * Places the stand-ins and returns every block placed. Stand-ins are decorative only: a block with a
     * collision shape is never put into a cell where a sauer player fits ({@link PlayerSpace}); lamps there
     * become torches / wall torches / light blocks, plants become ferns, furniture is skipped.
     */
    static List<Placed> place(BlockGrid out, MapEntities ents, List<String> names, PlayerSpace space) {
        List<Placed> placed = new ArrayList<>();
        for (MapEntities.Ent e : ents.mapmodels()) {
            int idx = e.mapmodelIndex();
            if (idx < 0 || idx >= names.size()) continue;
            String n = names.get(idx).toLowerCase(Locale.ROOT);
            if (Ladders.isLadderName(n)) continue; // real ladders, see Ladders
            Vec p = e.mcPos();
            int x = (int) Math.floor(p.x()), z = (int) Math.floor(p.z());
            int y = (int) Math.floor(p.y() + 0.01);
            // base: first air at or just above the entity origin
            for (int k = 0; k < 2 && out.inside(x, y, z) && !air(out, x, y, z); k++) y++;
            if (!air(out, x, y, z)) continue;
            new Stand(out, space, e.index(), names.get(idx), placed).stand(x, y, z, n, e.attr1());
        }
        return placed;
    }

    private static boolean air(BlockGrid g, int x, int y, int z) {
        if (!g.inside(x, y, z)) return false;
        Block b = g.get(x, y, z);
        return b.air() || b.compare(Block.LIGHT);
    }

    static boolean collides(Block b) { return LoadedMap.collisionTop(b) > 0; }

    private record Stand(BlockGrid g, PlayerSpace space, int entity, String model, List<Placed> out) {
        boolean free(int x, int y, int z) { return air(g, x, y, z); }

        /** Player space: no collidable decoration allowed there. */
        boolean walk(int x, int y, int z) { return space != null && space.mcClear(x, y, z); }

        boolean solid(int x, int y, int z) { return g.inside(x, y, z) && LoadedMap.collisionTop(g.get(x, y, z)) >= 1; }

        /** Places b if the cell is air and b is either non-colliding or outside player space. */
        boolean put(int x, int y, int z, Block b) {
            if (!free(x, y, z)) return false;
            if (collides(b) && walk(x, y, z)) return false;
            g.set(x, y, z, b);
            out.add(new Placed(entity, model, x, y, z, b));
            return true;
        }

        /** Like {@link #put} but also inside walkable space (for things that collide in sauer as well). */
        boolean putSolid(int x, int y, int z, Block b) {
            if (!free(x, y, z)) return false;
            g.set(x, y, z, b);
            out.add(new Placed(entity, model, x, y, z, b));
            return true;
        }

        /** Non-colliding light: wall torch on an adjacent wall, torch on the floor, else a light block. */
        boolean softLight(int x, int y, int z) {
            String[][] walls = {{"0", "1", "north"}, {"0", "-1", "south"}, {"1", "0", "west"}, {"-1", "0", "east"}};
            for (String[] w : walls)
                if (solid(x + Integer.parseInt(w[0]), y, z + Integer.parseInt(w[1])))
                    return put(x, y, z, Block.WALL_TORCH.withProperty("facing", w[2]));
            if (solid(x, y - 1, z)) return put(x, y, z, Block.TORCH);
            return put(x, y, z, Block.LIGHT.withProperty("level", "15"));
        }

        boolean stand(int x, int y, int z, String n, int yaw) {
            if (n.contains("lantern") || n.contains("lamp") || n.contains("strahler") || n.contains("candle") || n.contains("torch")
                    || n.contains("firebowl") || n.contains("chandelier") || n.contains("bulb")) {
                boolean post = n.contains("streetlamp") || n.contains("groundlamp");
                if (post) {
                    int h = 0;
                    while (h < 3 && free(x, y + h, z)) h++;
                    if (h >= 2 && !walk(x, y, z) && !walk(x, y + h - 1, z)) {
                        for (int k = 0; k < h - 1; k++) put(x, y + k, z, Block.DARK_OAK_FENCE);
                        return put(x, y + h - 1, z, Block.LANTERN);
                    }
                    return softLight(x, y, z);
                }
                if (walk(x, y, z)) return softLight(x, y, z);
                boolean hanging = solid(x, y + 1, z) && free(x, y - 1, z);
                return put(x, y, z, Block.LANTERN.withProperty("hanging", hanging ? "true" : "false"));
            }
            if (n.contains("tree")) {
                int h = 0;
                while (h < 6 && free(x, y + h, z)) h++;
                Block leaves = Block.OAK_LEAVES.withProperty("persistent", "true");
                if (h < 4) {
                    if (!put(x, y, z, leaves)) put(x, y, z, Block.FERN);
                    return true;
                }
                int trunk = Math.min(4, h - 2);
                // trees are solid in sauer too (mapmodel collision): the trunk is always placed, also in
                // walkable space; only the crown avoids blocking cells
                for (int k = 0; k < trunk; k++) putSolid(x, y + k, z, Block.OAK_LOG);
                for (int dy = trunk - 1; dy <= trunk + 1; dy++)
                    for (int dx = -1; dx <= 1; dx++)
                        for (int dz = -1; dz <= 1; dz++) {
                            if (dy == trunk + 1 && (dx != 0 || dz != 0)) continue;
                            put(x + dx, y + dy, z + dz, leaves);
                        }
                return true;
            }
            if (n.contains("bush") || n.contains("leafs") || n.contains("ivy")) {
                return put(x, y, z, Block.AZALEA_LEAVES.withProperty("persistent", "true")) || put(x, y, z, Block.FERN);
            }
            if (n.contains("plant") || n.contains("grass") || n.contains("reed") || n.contains("weeds") || n.contains("mushroom")) {
                boolean mush = n.contains("mushroom");
                return put(x, y, z, mush ? Block.POTTED_RED_MUSHROOM : Block.POTTED_FERN)
                        || put(x, y, z, mush ? Block.RED_MUSHROOM : Block.FERN);
            }
            if (n.contains("vase") || n.contains("pot")) return put(x, y, z, Block.DECORATED_POT);
            if (n.contains("barrel") || n.contains("cask") || n.contains("drum")) return put(x, y, z, Block.BARREL.withProperty("facing", "up"));
            if (n.contains("crate") || n.contains("box") || n.contains("caixa") || n.contains("palette") || n.contains("chest"))
                return put(x, y, z, n.contains("chest") ? Block.CHEST : Block.BARREL.withProperty("facing", "north"));
            if (n.contains("bench")) return put(x, y, z, Block.SPRUCE_SLAB.withProperty("type", "bottom"));
            if (n.contains("chair")) return put(x, y, z, Block.SPRUCE_STAIRS.withProperty("facing", backFacing(yaw)));
            if (n.contains("table")) {
                if (!put(x, y, z, Block.SPRUCE_FENCE)) return false;
                put(x, y + 1, z, Block.SPRUCE_PRESSURE_PLATE);
                return true;
            }
            return false;
        }
    }

    /** Stairs facing (the backrest side) for a seat looking along the sauer yaw. */
    static String backFacing(int yaw) {
        int q = Math.floorMod(Math.round(yaw / 90f), 4);
        // sauer yaw 0 looks +y (MC south), 90 looks -x (west), 180 north, 270 east -> back is the opposite side
        return switch (q) {
            case 0 -> "north";
            case 1 -> "east";
            case 2 -> "south";
            default -> "west";
        };
    }
}
