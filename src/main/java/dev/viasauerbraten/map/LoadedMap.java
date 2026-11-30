package dev.viasauerbraten.map;

import dev.viasauerbraten.Coords;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.coordinate.Vec;
import net.minestom.server.instance.block.Block;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;

/**
 * A map ready for use: parsed OGZ, texture slots, voxel grid, MC block grid, typed entities and the
 * N_MAPCRC value. Creating one calls {@link Coords#setWorldSize(int)} with the map's world size.
 */
public final class LoadedMap {
    private static final Logger LOG = LoggerFactory.getLogger(LoadedMap.class);

    private final String name;
    private final SauerMap map;
    private final TextureSlots slots;
    private final VoxelGrid voxels;
    private final BlockGrid blocks;
    private final MapEntities entities;
    private final BlockMapper mapper;
    private final Map<String, String> cfgAliases = new java.util.HashMap<>();
    private List<Ladders.Ladder> ladders = List.of();
    private List<MapModels.Placed> standIns = List.of();

    private LoadedMap(String name, SauerMap map, TextureSlots slots, VoxelGrid voxels, BlockGrid blocks,
                      MapEntities entities, BlockMapper mapper) {
        this.name = name;
        this.map = map;
        this.slots = slots;
        this.voxels = voxels;
        this.blocks = blocks;
        this.entities = entities;
        this.mapper = mapper;
    }

    static LoadedMap create(String name, byte[] ogz, String cfg, Function<String, Optional<String>> exec,
                            TextureColors colors, String svnBaseForColors) throws IOException {
        long t0 = System.nanoTime();
        SauerMap map = OgzLoader.load(new ByteArrayInputStream(ogz));
        Coords.setWorldSize(map.worldSize());
        TextureSlots slots = TextureSlots.build(map, cfg, exec);
        Voxelizer vox = Voxelizer.prepare(map, slots);
        VoxelGrid voxels = vox.grid;
        if (svnBaseForColors != null) {
            Set<String> used = new LinkedHashSet<>();
            for (short v : vox.vslots()) if (v >= 0) used.add(slots.textureOf(v));
            used.removeIf(t -> colors.color(t).isPresent());
            if (!used.isEmpty()) {
                LOG.info("fetching {} texture colours for {}", used.size(), name);
                colors.resolveMissing(used, svnBaseForColors);
            }
        }
        BlockMapper mapper = new BlockMapper(colors);
        Map<Integer, ShapeTemplates.MatClass> classes = new java.util.HashMap<>();
        vox.fit(vs -> vs < 0 ? ShapeTemplates.MatClass.STONE
                : classes.computeIfAbsent(vs, v -> mapper.matClassFor(slots.textureOf(v))));
        MapEntities ents = new MapEntities(map);
        BlockGrid blocks = buildBlocks(voxels, slots, mapper, ents);
        List<String> modelNames = MapModels.names(cfg);
        PlayerSpace space = new PlayerSpace(vox.occ);
        List<Ladders.Ladder> ladders = Ladders.place(blocks, vox.occ, voxels, slots, mapper, ents, modelNames, space);
        List<MapModels.Placed> standIns = MapModels.place(blocks, ents, modelNames, space);
        LOG.info("map {} loaded in {} ms ({} mapmodel stand-in blocks, {} ladders): {}", name, (System.nanoTime() - t0) / 1_000_000,
                standIns.size(), ladders.size(), map.summary());
        for (Ladders.Ladder l : ladders) LOG.debug("ladder {}", l);
        LoadedMap lm = new LoadedMap(name, map, slots, voxels, blocks, ents, mapper);
        lm.ladders = List.copyOf(ladders);
        lm.standIns = List.copyOf(standIns);
        if (cfg != null) for (List<String> cmd : TextureSlots.parse(cfg))
            if (cmd.size() >= 3 && cmd.get(0).equals("alias")) lm.cfgAliases.put(cmd.get(1), cmd.get(2));
        return lm;
    }

    /** Loads a map from raw bytes without any network access (classpath package cfgs only). */
    public static LoadedMap fromBytes(String name, byte[] ogz, String cfg) throws IOException {
        MapRepository local = new MapRepository(java.nio.file.Path.of("maps"), MapRepository.DEFAULT_SVN, false);
        return create(name, ogz, cfg, local::execText, new TextureColors(null), null);
    }

    private static BlockGrid buildBlocks(VoxelGrid g, TextureSlots slots, BlockMapper mapper, MapEntities ents) {
        int n = g.size();
        BlockGrid out = new BlockGrid(n, n, n);
        Block water = mapper.special("water", Block.WATER), lava = mapper.special("lava", Block.LAVA),
                glass = mapper.special("glass", Block.GLASS), clip = mapper.special("clip", Block.BARRIER),
                sky = mapper.special("sky", Block.BARRIER), fallback = mapper.fallback();
        Map<Integer, Block> perVslot = new java.util.HashMap<>();
        for (int cz = 0; cz < n; cz++)
            for (int cy = 0; cy < n; cy++)
                for (int cx = 0; cx < n; cx++) {
                    byte k = g.kind[g.idx(cx, cy, cz)];
                    if (k == VoxelGrid.AIR) continue;
                    Block b = switch (k) {
                        case VoxelGrid.WATER -> water;
                        case VoxelGrid.LAVA -> lava;
                        case VoxelGrid.GLASS -> glass;
                        case VoxelGrid.CLIP -> clip;
                        case VoxelGrid.SKY -> sky;
                        default -> {
                            int vs = g.vslot[g.idx(cx, cy, cz)];
                            Block full = vs < 0 ? hiddenFill(g, cx, cy, cz, slots, mapper, perVslot, fallback)
                                    : perVslot.computeIfAbsent(vs, v -> mapper.blockFor(slots.textureOf(v)));
                            int idx = g.idx(cx, cy, cz);
                            boolean wl = (g.flags[idx] & VoxelGrid.WATERLOGGED) != 0;
                            if (k == VoxelGrid.SLAB_BOTTOM || k == VoxelGrid.SLAB_TOP) {
                                Block slab = mapper.variant(full, ShapeTemplates.Family.SLAB, ShapeTemplates.MatClass.STONE)
                                        .withProperty("type", k == VoxelGrid.SLAB_TOP ? "top" : "bottom");
                                yield wl ? slab.withProperty("waterlogged", "true") : slab;
                            }
                            if (k == VoxelGrid.SHAPED) {
                                ShapeTemplates.Template t = ShapeTemplates.get().all.get(g.shape[idx]);
                                ShapeTemplates.MatClass cls = ShapeTemplates.MatClass.values()[g.matClass[idx]];
                                yield ShapeTemplates.materialise(t, mapper.variant(full, t.family, cls), wl);
                            }
                            if (k == VoxelGrid.GLASS_PANE) {
                                ShapeTemplates.Template t = ShapeTemplates.get().all.get(g.shape[idx]);
                                yield ShapeTemplates.materialise(t, mapper.special("glass_pane", Block.GLASS_PANE), wl);
                            }
                            yield full;
                        }
                    };
                    out.set(g.mcX(cx, cy, cz), g.mcY(cx, cy, cz), g.mcZ(cx, cy, cz), b);
                }
        // LIGHT entities -> invisible light blocks (in addition to the full-bright dimension)
        Block light = mapper.special("light", Block.LIGHT.withProperty("level", "15"));
        for (MapEntities.Ent e : ents.lights()) {
            Vec p = e.mcPos();
            int x = (int) Math.floor(p.x()), y = (int) Math.floor(p.y()), z = (int) Math.floor(p.z());
            if (out.inside(x, y, z) && out.get(x, y, z).air()) out.set(x, y, z, light);
        }
        return out;
    }

    /** Interior (never visible) cells: reuse the texture of the cell above/below if known. */
    private static Block hiddenFill(VoxelGrid g, int cx, int cy, int cz, TextureSlots slots, BlockMapper mapper,
                                    Map<Integer, Block> perVslot, Block fallback) {
        for (int d = 1; d <= 3; d++) {
            for (int dz : new int[]{d, -d}) {
                int z = cz + dz;
                if (!g.inside(cx, cy, z)) continue;
                int vs = g.vslot[g.idx(cx, cy, z)];
                if (vs >= 0) return perVslot.computeIfAbsent(vs, v -> mapper.blockFor(slots.textureOf(v)));
            }
        }
        return fallback;
    }

    // ------------------------------------------------------------------ API

    public String name() { return name; }

    public SauerMap sauer() { return map; }

    public TextureSlots textureSlots() { return slots; }

    public VoxelGrid voxels() { return voxels; }

    public BlockGrid blocks() { return blocks; }

    public MapEntities entities() { return entities; }

    public BlockMapper blockMapper() { return mapper; }

    /** Ladder columns placed for the map's ladders (thin stepped geometry, ladder textures, ladder mapmodels). */
    List<Ladders.Ladder> ladders() { return ladders; }

    /** Blocks placed as mapmodel stand-ins. */
    List<MapModels.Placed> standIns() { return standIns; }

    public int worldSize() { return map.worldSize(); }

    /** Value the Sauerbraten client sends in N_MAPCRC (crc32 of the uncompressed map data it read). */
    public int crc() { return map.crc(); }

    /** Value of an {@code alias} defined in the map cfg (e.g. "base_1" -> "Bridge"). */
    public Optional<String> cfgAlias(String name) { return Optional.ofNullable(cfgAliases.get(name)); }

    /** Capture base display name as the client computes it (cfg alias base_<tag>, "" if undefined). */
    public String baseName(MapEntities.Ent base) { return cfgAlias("base_" + base.attr2()).orElse(""); }

    /** True when the sauer point is inside MAT_DEATH (exact octree lookup). */
    public boolean isDeathAtSauer(double sx, double sy, double sz) { return map.isDeathAt(sx, sy, sz); }

    /** True when the MC point is inside MAT_DEATH (exact octree lookup through Coords). */
    public boolean isDeathAtMc(double x, double y, double z) {
        double[] s = Coords.toSauer(x, y, z);
        return map.isDeathAt(s[0], s[1], s[2]);
    }

    /** MAT_* material at a sauer point (e.g. for the N_POS gameclip flag: (mat & Mat.CLIP) == Mat.GAMECLIP). */
    public int materialAtSauer(double sx, double sy, double sz) { return map.materialAt(sx, sy, sz); }

    /** Axis-aligned MC block boxes ([min, max) in block coords) covered by death material. */
    public List<int[]> deathBlocksMc() {
        List<int[]> out = new ArrayList<>();
        VoxelGrid g = voxels;
        int n = g.size();
        for (int i = g.death.nextSetBit(0); i >= 0; i = g.death.nextSetBit(i + 1)) {
            int cx = i % n, cy = (i / n) % n, cz = i / (n * n);
            out.add(new int[]{g.mcX(cx, cy, cz), g.mcY(cx, cy, cz), g.mcZ(cx, cy, cz)});
        }
        return out;
    }

    /** A default spawn: first FFA playerstart (feet position, MC), or the map centre top. */
    public Pos defaultSpawn() {
        List<MapEntities.Ent> ps = entities.playerStarts(0);
        if (!ps.isEmpty()) return spawnAt(ps.getFirst());
        int c = blocks.sizeX() / 2;
        return new Pos(c + 0.5, blocks.topY(c, c) + 1, c + 0.5);
    }

    /**
     * Safe MC feet position for a spawn-like entity: starting at the entity origin, moves up out of
     * solid blocks and down onto the floor below (like sauer's dropenttofloor); honours partial blocks
     * (slabs, closed trapdoors, stairs) by standing on their collision top.
     */
    public Pos spawnAt(MapEntities.Ent e) {
        Vec p = e.mcPos();
        int x = (int) Math.floor(p.x()), z = (int) Math.floor(p.z());
        int y = Math.clamp((int) Math.floor(p.y()), 0, blocks.sizeY() - 2);
        while (y < blocks.sizeY() - 2 && (collisionTop(x, y, z) > 0.5 || blocksPlayer(x, y + 1, z))) y++;
        if (collisionTop(x, y, z) == 0) while (y > 0 && collisionTop(x, y - 1, z) == 0) y--;
        double fy = y + collisionTop(x, y, z);
        if (collisionTop(x, y, z) == 0 && y > 0 && collisionTop(x, y - 1, z) > 1) fy = y - 1 + collisionTop(x, y - 1, z);
        return new Pos(p.x(), fy, p.z(), (float) Coords.toMcYaw(e.attr1()), 0f);
    }

    /** True if the MC block at (x,y,z) is collidable for players (any collision shape, barrier, glass). */
    public boolean blocksPlayer(int x, int y, int z) {
        if (!blocks.inside(x, y, z)) return y < 0;
        return collisionTop(blocks.get(x, y, z)) > 0;
    }

    /** Height (0..1.5) of the collision shape top of the block at (x,y,z); 0 = passable. */
    double collisionTop(int x, int y, int z) {
        if (!blocks.inside(x, y, z)) return y < 0 ? 1 : 0;
        return collisionTop(blocks.get(x, y, z));
    }

    private static final Map<Block, Double> TOPS = new java.util.concurrent.ConcurrentHashMap<>();

    static double collisionTop(Block b) {
        if (b.air() || b.compare(Block.WATER) || b.compare(Block.LAVA) || b.compare(Block.LIGHT)) return 0;
        return TOPS.computeIfAbsent(b, bb -> {
            if (bb.compare(Block.BARRIER)) return 1.0;
            var shape = bb.collisionShape();
            double top = shape.relativeEnd().y(), bottom = shape.relativeStart().y();
            if (top <= bottom || shape.relativeEnd().x() <= shape.relativeStart().x()) return 0.0;
            return top;
        });
    }

    /** Texture -> block decisions for all visible textures (for reports). */
    public Map<String, BlockMapper.Decision> textureDecisions() {
        Map<String, BlockMapper.Decision> m = new TreeMap<>();
        for (short v : voxels.vslot) if (v >= 0) {
            String t = slots.textureOf(v);
            m.computeIfAbsent(t, mapper::decide);
        }
        return m;
    }
}
