package dev.viasauerbraten.map;

import net.minestom.server.instance.block.Block;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.OptionalInt;

/**
 * Data-driven Sauerbraten texture -> vanilla block mapping (see {@code maps/blockmap.properties}).
 * Rules select a candidate set by keyword; the texture's average colour ({@link TextureColors})
 * picks the closest candidate.
 */
public final class BlockMapper {
    private static final Logger LOG = LoggerFactory.getLogger(BlockMapper.class);

    record Rule(String[] keywords, List<String> blocks) {}

    private final List<Rule> rules = new ArrayList<>();
    private final Map<String, String> exact = new HashMap<>();
    private final Map<String, Integer> palette = new LinkedHashMap<>();
    private List<String> generic = List.of();
    private final Map<String, String> special = new HashMap<>();
    private final TextureColors colors;
    private final Map<String, Decision> cache = new HashMap<>();

    /** Why a texture got its block (for reports/debugging). */
    public record Decision(String texture, String block, String reason) {}

    public BlockMapper(TextureColors colors) {
        this.colors = colors;
        try (InputStream in = BlockMapper.class.getClassLoader().getResourceAsStream("maps/blockmap.properties")) {
            if (in == null) throw new IllegalStateException("maps/blockmap.properties missing");
            parse(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    public BlockMapper(TextureColors colors, String blockmapText) {
        this.colors = colors;
        parse(blockmapText);
    }

    private void parse(String text) {
        for (String raw : text.split("\n")) {
            String line = raw.trim();
            if (line.isEmpty() || line.startsWith("#")) continue;
            int eq = line.indexOf('=');
            if (eq <= 0) continue;
            String key = line.substring(0, eq).trim(), val = line.substring(eq + 1).trim();
            if (key.startsWith("rule.")) {
                String[] kws = key.substring(5).toLowerCase(Locale.ROOT).split(",");
                rules.add(new Rule(kws, list(val)));
            } else if (key.startsWith("exact.")) {
                exact.put(TextureColors.normalize(key.substring(6)), val);
            } else if (key.startsWith("palette.")) {
                try {
                    palette.put(key.substring(8), Integer.parseInt(val, 16));
                } catch (NumberFormatException e) {
                    LOG.warn("bad palette colour {}", line);
                }
            } else if (key.equals("generic")) {
                generic = list(val);
            } else {
                special.put(key, val);
            }
        }
    }

    private static List<String> list(String v) {
        List<String> l = new ArrayList<>();
        for (String s : v.split(",")) if (!s.isBlank()) l.add(s.trim());
        return l;
    }

    public Block special(String key, Block def) {
        String v = special.get(key);
        Block b = v == null ? null : parseBlock(v);
        return b != null ? b : def;
    }

    public Block fallback() { return special("fallback", Block.SMOOTH_STONE); }

    /** Block name chosen for a texture path (e.g. "ik2k/ik_brick_6464c.jpg"). */
    public synchronized Decision decide(String texture) {
        String t = TextureColors.normalize(texture);
        Decision d = cache.get(t);
        if (d != null) return d;
        d = compute(t);
        cache.put(t, d);
        return d;
    }

    public Block blockFor(String texture) {
        Block b = parseBlock(decide(texture).block());
        return b != null ? b : fallback();
    }

    private Decision compute(String t) {
        if (t.isEmpty()) return new Decision(t, special.getOrDefault("fallback", "smooth_stone"), "unknown texture");
        if (exact.containsKey(t)) return new Decision(t, exact.get(t), "exact");
        String lower = t.toLowerCase(Locale.ROOT);
        String file = lower.substring(lower.lastIndexOf('/') + 1);
        OptionalInt col = colors.color(t);
        if (col.isPresent()) col = OptionalInt.of(brighten(col.getAsInt()));
        for (Rule r : rules) {
            for (String kw : r.keywords()) {
                if (!file.contains(kw)) continue;
                if (col.isEmpty() || r.blocks().size() == 1) return new Decision(t, r.blocks().getFirst(), "rule '" + kw + "'");
                return new Decision(t, nearest(col.getAsInt(), r.blocks()), "rule '" + kw + "' + colour " + hex(col.getAsInt()));
            }
        }
        if (col.isPresent()) return new Decision(t, nearest(col.getAsInt(), generic.isEmpty() ? new ArrayList<>(palette.keySet()) : generic),
                "colour " + hex(col.getAsInt()));
        return new Decision(t, special.getOrDefault("fallback", "smooth_stone"), "fallback");
    }

    /**
     * Sauerbraten renders textures with overbright lightmaps (x2), so raw texture averages look much
     * darker than in game; scale by {@code brightness} (blockmap.properties, default 1.8).
     */
    private int brighten(int rgb) {
        double f;
        try {
            f = Double.parseDouble(special.getOrDefault("brightness", "1.8"));
        } catch (NumberFormatException e) {
            f = 1.8;
        }
        int r = (int) Math.min(255, ((rgb >> 16) & 0xFF) * f), g = (int) Math.min(255, ((rgb >> 8) & 0xFF) * f),
                b = (int) Math.min(255, (rgb & 0xFF) * f);
        return r << 16 | g << 8 | b;
    }

    private static String hex(int c) { return String.format("#%06x", c); }

    private String nearest(int rgb, List<String> candidates) {
        String best = candidates.getFirst();
        double bd = Double.MAX_VALUE;
        for (String c : candidates) {
            Integer p = palette.get(c);
            if (p == null) continue;
            double d = distance(rgb, p);
            if (d < bd) { bd = d; best = c; }
        }
        return best;
    }

    /** "redmean" weighted RGB distance. */
    static double distance(int a, int b) {
        int r1 = (a >> 16) & 0xFF, g1 = (a >> 8) & 0xFF, b1 = a & 0xFF;
        int r2 = (b >> 16) & 0xFF, g2 = (b >> 8) & 0xFF, b2 = b & 0xFF;
        double rm = (r1 + r2) / 2.0;
        int dr = r1 - r2, dg = g1 - g2, db = b1 - b2;
        return (2 + rm / 256) * dr * dr + 4 * dg * dg + (2 + (255 - rm) / 256) * db * db;
    }

    /** Average colour of a palette block (for previews), or -1. */
    public int paletteColor(String block) {
        Integer c = palette.get(stripNs(block));
        return c == null ? -1 : c;
    }

    static String stripNs(String s) {
        String b = s.startsWith("minecraft:") ? s.substring(10) : s;
        int br = b.indexOf('[');
        return br >= 0 ? b.substring(0, br) : b;
    }

    /** Parses "name" or "name[prop=val,...]" (namespace optional). */
    public static Block parseBlock(String spec) {
        String s = spec.trim();
        if (!s.contains(":")) s = "minecraft:" + s;
        int br = s.indexOf('[');
        Block b = Block.fromKey(br >= 0 ? s.substring(0, br) : s);
        if (b == null) {
            LOG.warn("unknown block '{}'", spec);
            return null;
        }
        if (br >= 0 && s.endsWith("]")) {
            for (String kv : s.substring(br + 1, s.length() - 1).split(",")) {
                int eq = kv.indexOf('=');
                if (eq > 0) {
                    try {
                        b = b.withProperty(kv.substring(0, eq).trim(), kv.substring(eq + 1).trim());
                    } catch (IllegalArgumentException e) {
                        LOG.warn("bad block property {} for {}", kv, spec);
                    }
                }
            }
        }
        return b;
    }

    /** Slab variant of a full block (bottom/top), or a generic smooth stone slab. */
    public static Block slabOf(Block full, boolean top) {
        String name = full.key().value();
        List<String> candidates = new ArrayList<>();
        candidates.add(name + "_slab");
        if (name.endsWith("_planks")) candidates.add(name.substring(0, name.length() - 7) + "_slab");
        if (name.endsWith("bricks")) candidates.add(name.substring(0, name.length() - 1) + "_slab");
        if (name.endsWith("tiles")) candidates.add(name.substring(0, name.length() - 1) + "_slab");
        if (name.endsWith("_block")) candidates.add(name.substring(0, name.length() - 6) + "_slab");
        if (name.startsWith("polished_") || name.startsWith("smooth_") || name.startsWith("cut_")) candidates.add(name + "_slab");
        if (name.endsWith("_log")) candidates.add(name.replace("stripped_", "").replace("_log", "_slab"));
        if (name.contains("terracotta") || name.contains("concrete") || name.equals("calcite") || name.equals("diorite"))
            candidates.add("polished_diorite_slab");
        if (name.startsWith("iron") || name.contains("netherite")) candidates.add("smooth_stone_slab");
        if (name.contains("dirt") || name.contains("grass") || name.contains("moss") || name.contains("mud")) candidates.add("mud_brick_slab");
        if (name.contains("copper")) candidates.add("cut_copper_slab");
        if (name.contains("quartz")) candidates.add("quartz_slab");
        if (name.contains("sand")) candidates.add("smooth_sandstone_slab");
        candidates.add("smooth_stone_slab");
        for (String c : candidates) {
            Block b = Block.fromKey("minecraft:" + c);
            if (b != null) return b.withProperty("type", top ? "top" : "bottom");
        }
        return Block.SMOOTH_STONE_SLAB.withProperty("type", top ? "top" : "bottom");
    }

    // ------------------------------------------------------------------ shape families

    /** Material class of a full block (decides which thin shapes it may use). */
    public static ShapeTemplates.MatClass matClass(Block full) {
        String n = full.key().value();
        if (n.contains("glass")) return ShapeTemplates.MatClass.GLASS;
        if (n.contains("planks") || n.endsWith("_log") || n.endsWith("_wood") || n.contains("bamboo") || n.contains("stem")
                || n.contains("hyphae")) return ShapeTemplates.MatClass.WOOD;
        if (n.contains("iron") || n.contains("copper") || n.contains("gold") || n.contains("netherite"))
            return ShapeTemplates.MatClass.METAL;
        return ShapeTemplates.MatClass.STONE;
    }

    private static final String[] WOOD_KW = {"wood", "plank", "board", "crate", "timber", "log", "bark", "mad0", "parquet", "beam"};
    private static final String[] METAL_KW = {"metal", "met", "steel", "iron", "girder", "grill", "grate", "pipe", "panel", "tech",
            "plate", "vent", "sqrlig", "zdet", "jfgrid", "tmtl", "copper", "rust", "rail", "chrome", "alu"};

    /** Material class of a texture: texture name keywords first, then the class of its block. */
    public ShapeTemplates.MatClass matClassFor(String texture) {
        String t = TextureColors.normalize(texture).toLowerCase(Locale.ROOT);
        String file = t.substring(t.lastIndexOf('/') + 1);
        if (file.contains("glass") || file.contains("window")) return ShapeTemplates.MatClass.GLASS;
        for (String k : WOOD_KW) if (file.contains(k)) return ShapeTemplates.MatClass.WOOD;
        for (String k : METAL_KW) if (file.contains(k) || t.startsWith("tech1soc/")) return ShapeTemplates.MatClass.METAL;
        return matClass(blockFor(texture));
    }

    private static final Map<ShapeTemplates.Family, String[]> FAMILY_MEMBERS = Map.of(
            ShapeTemplates.Family.SLAB, new String[]{"smooth_stone_slab:smooth_stone", "stone_slab:stone", "cobblestone_slab:cobblestone",
                    "mossy_cobblestone_slab:mossy_cobblestone", "stone_brick_slab:stone_bricks", "mossy_stone_brick_slab:mossy_stone_bricks",
                    "andesite_slab:andesite", "polished_andesite_slab:polished_andesite", "diorite_slab:diorite",
                    "polished_diorite_slab:polished_diorite", "granite_slab:granite", "polished_granite_slab:polished_granite",
                    "tuff_slab:tuff", "tuff_brick_slab:tuff_bricks", "polished_tuff_slab:polished_tuff",
                    "cobbled_deepslate_slab:cobbled_deepslate", "polished_deepslate_slab:polished_deepslate",
                    "deepslate_brick_slab:deepslate_bricks", "deepslate_tile_slab:deepslate_tiles", "brick_slab:bricks",
                    "mud_brick_slab:mud_bricks", "sandstone_slab:sandstone", "smooth_sandstone_slab:smooth_sandstone",
                    "quartz_slab:quartz_block", "smooth_quartz_slab:smooth_quartz", "oak_slab:oak_planks", "spruce_slab:spruce_planks",
                    "birch_slab:birch_planks", "dark_oak_slab:dark_oak_planks", "jungle_slab:jungle_planks", "acacia_slab:acacia_planks",
                    "nether_brick_slab:nether_bricks",
                    "polished_blackstone_brick_slab:polished_blackstone_bricks", "prismarine_brick_slab:prismarine_bricks",
                    "cut_copper_slab:cut_copper", "cherry_slab:cherry_planks", "pale_oak_slab:pale_oak_planks"},
            ShapeTemplates.Family.STAIRS, new String[]{"stone_stairs:stone", "cobblestone_stairs:cobblestone",
                    "mossy_cobblestone_stairs:mossy_cobblestone", "stone_brick_stairs:stone_bricks",
                    "mossy_stone_brick_stairs:mossy_stone_bricks", "andesite_stairs:andesite", "polished_andesite_stairs:polished_andesite",
                    "diorite_stairs:diorite", "polished_diorite_stairs:polished_diorite", "granite_stairs:granite",
                    "polished_granite_stairs:polished_granite", "tuff_stairs:tuff", "tuff_brick_stairs:tuff_bricks",
                    "polished_tuff_stairs:polished_tuff", "cobbled_deepslate_stairs:cobbled_deepslate",
                    "polished_deepslate_stairs:polished_deepslate", "deepslate_brick_stairs:deepslate_bricks",
                    "deepslate_tile_stairs:deepslate_tiles", "brick_stairs:bricks", "mud_brick_stairs:mud_bricks",
                    "sandstone_stairs:sandstone", "smooth_sandstone_stairs:smooth_sandstone", "quartz_stairs:quartz_block",
                    "smooth_quartz_stairs:smooth_quartz", "oak_stairs:oak_planks", "spruce_stairs:spruce_planks",
                    "birch_stairs:birch_planks", "dark_oak_stairs:dark_oak_planks", "jungle_stairs:jungle_planks",
                    "acacia_stairs:acacia_planks", "nether_brick_stairs:nether_bricks",
                    "polished_blackstone_brick_stairs:polished_blackstone_bricks", "prismarine_brick_stairs:prismarine_bricks",
                    "cut_copper_stairs:cut_copper", "cherry_stairs:cherry_planks", "pale_oak_stairs:pale_oak_planks"},
            ShapeTemplates.Family.WALL, new String[]{"cobblestone_wall:cobblestone", "mossy_cobblestone_wall:mossy_cobblestone",
                    "stone_brick_wall:stone_bricks", "mossy_stone_brick_wall:mossy_stone_bricks", "andesite_wall:andesite",
                    "diorite_wall:diorite", "granite_wall:granite", "tuff_wall:tuff", "tuff_brick_wall:tuff_bricks",
                    "polished_tuff_wall:polished_tuff", "cobbled_deepslate_wall:cobbled_deepslate",
                    "polished_deepslate_wall:polished_deepslate", "deepslate_brick_wall:deepslate_bricks",
                    "deepslate_tile_wall:deepslate_tiles", "brick_wall:bricks", "mud_brick_wall:mud_bricks", "sandstone_wall:sandstone",
                    "nether_brick_wall:nether_bricks", "red_nether_brick_wall:red_nether_bricks",
                    "polished_blackstone_brick_wall:polished_blackstone_bricks"},
            ShapeTemplates.Family.FENCE, new String[]{"oak_fence:oak_planks", "spruce_fence:spruce_planks", "birch_fence:birch_planks",
                    "dark_oak_fence:dark_oak_planks", "jungle_fence:jungle_planks", "acacia_fence:acacia_planks",
                    "nether_brick_fence:nether_bricks"},
            ShapeTemplates.Family.TRAPDOOR, new String[]{"oak_trapdoor:oak_planks", "spruce_trapdoor:spruce_planks",
                    "birch_trapdoor:birch_planks", "dark_oak_trapdoor:dark_oak_planks", "jungle_trapdoor:jungle_planks",
                    "acacia_trapdoor:acacia_planks", "iron_trapdoor:iron_block", "copper_trapdoor:copper_block",
                    "exposed_copper_trapdoor:exposed_copper", "weathered_copper_trapdoor:weathered_copper",
                    "oxidized_copper_trapdoor:oxidized_copper"});

    private final Map<String, Block> variantCache = new HashMap<>();

    /**
     * Block of shape family {@code f} that best matches the full block {@code full} (same material by
     * name where vanilla has it, e.g. stone_bricks -> stone_brick_stairs, otherwise the closest colour).
     * Returned in its default state; apply the template's properties with {@link ShapeTemplates#materialise}.
     */
    public synchronized Block variant(Block full, ShapeTemplates.Family f, ShapeTemplates.MatClass cls) {
        String key = full.key().value() + "|" + f + "|" + cls;
        Block b = variantCache.get(key);
        if (b == null) {
            b = computeVariant(full, f, cls);
            variantCache.put(key, b);
        }
        return b;
    }

    private Block computeVariant(Block full, ShapeTemplates.Family f, ShapeTemplates.MatClass cls) {
        String name = full.key().value();
        switch (f) {
            case FULL: return full;
            case SLAB: {
                for (String base : bases(name)) {
                    Block b = Block.fromKey("minecraft:" + base + "_slab");
                    if (b != null) return b;
                }
                if (paletteColor(name) < 0) return slabOf(full, false);
                break;
            }
            case PANE: return cls == ShapeTemplates.MatClass.GLASS ? Block.GLASS_PANE : Block.IRON_BARS;
            default: break;
        }
        String suffix = switch (f) {
            case SLAB -> "_slab";
            case STAIRS -> "_stairs";
            case WALL -> "_wall";
            case FENCE -> "_fence";
            default -> "_trapdoor";
        };
        if (!(f == ShapeTemplates.Family.TRAPDOOR && cls == ShapeTemplates.MatClass.STONE)) {
            for (String base : bases(name)) {
                Block b = Block.fromKey("minecraft:" + base + suffix);
                if (b != null && (f != ShapeTemplates.Family.TRAPDOOR || isMetalName(base) == (cls == ShapeTemplates.MatClass.METAL)))
                    return b;
            }
        }
        if (f == ShapeTemplates.Family.TRAPDOOR && name.startsWith("iron")) return Block.IRON_TRAPDOOR;
        int col = paletteColor(name);
        String[] members = FAMILY_MEMBERS.get(f);
        if (f == ShapeTemplates.Family.TRAPDOOR && cls != ShapeTemplates.MatClass.STONE)
            members = java.util.Arrays.stream(members).filter(m -> isMetalName(m) == (cls == ShapeTemplates.MatClass.METAL)).toArray(String[]::new);
        String best = members[0].split(":")[0];
        if (col >= 0) {
            double bd = Double.MAX_VALUE;
            for (String m : members) {
                String[] p = m.split(":");
                Integer c = palette.get(p[1]);
                if (c == null) continue;
                double d = distance(col, c);
                if (d < bd) { bd = d; best = p[0]; }
            }
        }
        Block b = Block.fromKey("minecraft:" + best);
        return b != null ? b : Block.fromKey("minecraft:" + members[0].split(":")[0]);
    }

    private static boolean isMetalName(String n) { return n.contains("iron") || n.contains("copper"); }

    /** Name stems a variant may be derived from (e.g. "stone_bricks" -> "stone_brick"). */
    private static List<String> bases(String name) {
        List<String> l = new ArrayList<>();
        l.add(name);
        if (name.endsWith("_planks")) l.add(name.substring(0, name.length() - 7));
        if (name.endsWith("bricks") || name.endsWith("tiles")) l.add(name.substring(0, name.length() - 1));
        if (name.endsWith("_block")) l.add(name.substring(0, name.length() - 6));
        if (name.endsWith("_log") || name.endsWith("_wood")) l.add(name.replace("stripped_", "").replace("_log", "").replace("_wood", ""));
        if (name.equals("quartz_block")) l.add("quartz");
        if (name.equals("iron_block")) l.add("iron");
        return l;
    }
}
