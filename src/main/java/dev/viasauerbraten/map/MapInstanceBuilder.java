package dev.viasauerbraten.map;

import net.minestom.server.MinecraftServer;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.instance.InstanceContainer;
import net.minestom.server.instance.LightingChunk;
import net.minestom.server.instance.WorldBorder;
import net.minestom.server.instance.block.Block;
import net.minestom.server.instance.generator.GenerationUnit;
import net.minestom.server.registry.RegistryKey;
import net.minestom.server.world.DimensionType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * Builds a Minestom {@link InstanceContainer} for a {@link LoadedMap}.
 *
 * <ul>
 *   <li>blocks are written by a chunk {@code Generator} straight into the section palettes (no
 *       per-block instance updates); all chunks covering the map are generated eagerly;</li>
 *   <li>a custom full-bright dimension ({@code viasauerbraten:sauer}: ambient light 1.0, min y 0) plus
 *       {@link LightingChunk}s for real sky/block light, and LIGHT entities as {@code light} blocks;</li>
 *   <li>world border around the map footprint.</li>
 * </ul>
 * Must be called after {@code MinecraftServer.init()}.
 */
public final class MapInstanceBuilder {
    private static final Logger LOG = LoggerFactory.getLogger(MapInstanceBuilder.class);
    private static final java.util.Map<Integer, RegistryKey<DimensionType>> DIMENSIONS = new java.util.HashMap<>();

    private MapInstanceBuilder() {}

    /** Result: the instance and a ready spawn position (feet, MC). */
    public record Built(InstanceContainer instance, Pos spawn, LoadedMap map) {}

    /**
     * The full-bright dimension used for map instances with at least {@code height} blocks
     * (min y 0; registered on first use, one per height bucket: "viasauerbraten:sauer_<h>").
     */
    public static synchronized RegistryKey<DimensionType> dimension(int height) {
        int h = Math.max(256, ((height + 63) / 64) * 64);
        return DIMENSIONS.computeIfAbsent(h, hh -> {
            DimensionType type = DimensionType.builder()
                    .ambientLight(1.0f)
                    .skylight(true)
                    .ceiling(false)
                    .minY(0)
                    .height(hh)
                    .logicalHeight(hh)
                    .build();
            return MinecraftServer.getDimensionTypeRegistry().register("viasauerbraten:sauer_" + hh, type);
        });
    }

    /** Builds the instance and blocks until all map chunks are generated. */
    public static Built build(LoadedMap map) {
        BlockGrid grid = map.blocks();
        InstanceContainer instance = MinecraftServer.getInstanceManager().createInstanceContainer(dimension(grid.sizeY()));
        instance.setChunkSupplier(LightingChunk::new);
        instance.setGenerator(unit -> generate(unit, grid));
        instance.setTime(6000);
        double size = Math.max(grid.sizeX(), grid.sizeZ());
        instance.setWorldBorder(new WorldBorder(size, grid.sizeX() / 2.0, grid.sizeZ() / 2.0, 0, 0));

        long t0 = System.nanoTime();
        List<CompletableFuture<?>> futures = new ArrayList<>();
        for (int cx = 0; cx <= (grid.sizeX() - 1) >> 4; cx++)
            for (int cz = 0; cz <= (grid.sizeZ() - 1) >> 4; cz++)
                futures.add(instance.loadChunk(cx, cz));
        CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new)).join();
        LOG.info("built instance for {} ({} chunks) in {} ms", map.name(), futures.size(), (System.nanoTime() - t0) / 1_000_000);
        return new Built(instance, map.defaultSpawn(), map);
    }

    private static void generate(GenerationUnit unit, BlockGrid grid) {
        var start = unit.absoluteStart();
        var end = unit.absoluteEnd();
        int x0 = Math.max(0, start.blockX()), x1 = Math.min(grid.sizeX(), end.blockX());
        int z0 = Math.max(0, start.blockZ()), z1 = Math.min(grid.sizeZ(), end.blockZ());
        int y0 = Math.max(0, start.blockY()), y1 = Math.min(grid.sizeY(), end.blockY());
        if (x0 >= x1 || z0 >= z1 || y0 >= y1) return;
        var mod = unit.modifier();
        for (int y = y0; y < y1; y++)
            for (int z = z0; z < z1; z++)
                for (int x = x0; x < x1; x++) {
                    if (grid.paletteId(x, y, z) == 0) continue;
                    Block b = grid.get(x, y, z);
                    mod.setBlock(x, y, z, b);
                }
    }
}
