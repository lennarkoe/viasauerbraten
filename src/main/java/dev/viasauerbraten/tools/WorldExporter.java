package dev.viasauerbraten.tools;

import dev.viasauerbraten.map.BlockGrid;
import dev.viasauerbraten.map.LoadedMap;
import dev.viasauerbraten.map.MapRepository;
import net.kyori.adventure.nbt.BinaryTagIO;
import net.kyori.adventure.nbt.CompoundBinaryTag;
import net.kyori.adventure.nbt.ListBinaryTag;
import net.minestom.server.MinecraftServer;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.instance.InstanceContainer;
import net.minestom.server.instance.anvil.AnvilLoader;
import net.minestom.server.instance.block.Block;
import net.minestom.server.world.DimensionType;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Exports a Sauerbraten map as a Minecraft singleplayer world (Anvil region files + level.dat,
 * void superflat so nothing generates around it).
 *
 * Usage: ./gradlew exportWorld -Pmap=venice -Pout=export/venice
 * Then copy the output folder into .minecraft/saves/.
 */
public final class WorldExporter {
    /** The map is placed at y = Y_OFFSET .. Y_OFFSET+height in the overworld. */
    private static final int Y_OFFSET = 0;

    public static void main(String[] args) throws Exception {
        String mapName = args.length > 0 ? args[0] : "venice";
        Path out = Path.of(args.length > 1 ? args[1] : "export/" + mapName).toAbsolutePath();
        if (Files.exists(out.resolve("region"))) throw new IllegalStateException(out + " already contains a world – delete it first");
        Files.createDirectories(out);

        MinecraftServer.init();
        LoadedMap map = new MapRepository().load(mapName);
        BlockGrid grid = map.blocks();

        InstanceContainer instance = new InstanceContainer(UUID.randomUUID(), DimensionType.OVERWORLD, new AnvilLoader(out));
        instance.setGenerator(unit -> {
            var s = unit.absoluteStart();
            var e = unit.absoluteEnd();
            int x0 = Math.max(0, s.blockX()), x1 = Math.min(grid.sizeX(), e.blockX());
            int z0 = Math.max(0, s.blockZ()), z1 = Math.min(grid.sizeZ(), e.blockZ());
            int y0 = Math.max(0, s.blockY() - Y_OFFSET), y1 = Math.min(grid.sizeY(), e.blockY() - Y_OFFSET);
            if (x0 >= x1 || z0 >= z1 || y0 >= y1) return;
            for (int y = y0; y < y1; y++)
                for (int z = z0; z < z1; z++)
                    for (int x = x0; x < x1; x++) {
                        if (grid.paletteId(x, y, z) == 0) continue;
                        Block b = grid.get(x, y, z);
                        if (b.compare(Block.BARRIER)) continue; // invisible clip walls/ceiling: leave out of the export
                        unit.modifier().setBlock(x, y + Y_OFFSET, z, b);
                    }
        });
        List<CompletableFuture<?>> loads = new ArrayList<>();
        for (int cx = -1; cx <= (grid.sizeX() - 1) >> 4; cx++)
            for (int cz = -1; cz <= (grid.sizeZ() - 1) >> 4; cz++)
                loads.add(instance.loadChunk(cx, cz));
        CompletableFuture.allOf(loads.toArray(CompletableFuture[]::new)).join();
        instance.saveChunksToStorage().join();

        Pos spawn = map.defaultSpawn();
        writeLevelDat(out.resolve("level.dat"), "Sauerbraten " + mapName, spawn);
        System.out.println("exported " + mapName + " (" + loads.size() + " chunks) to " + out);
        System.out.println("spawn: " + spawn);
        MinecraftServer.stopCleanly();
        System.exit(0);
    }

    private static void writeLevelDat(Path file, String name, Pos spawn) throws Exception {
        CompoundBinaryTag flat = CompoundBinaryTag.builder()
                .putString("biome", "minecraft:the_void")
                .put("layers", ListBinaryTag.empty())
                .putBoolean("features", false)
                .putBoolean("lakes", false)
                .put("structure_overrides", ListBinaryTag.empty())
                .build();
        CompoundBinaryTag overworld = CompoundBinaryTag.builder()
                .putString("type", "minecraft:overworld")
                .put("generator", CompoundBinaryTag.builder().putString("type", "minecraft:flat").put("settings", flat).build())
                .build();
        CompoundBinaryTag data = CompoundBinaryTag.builder()
                .putInt("DataVersion", MinecraftServer.DATA_VERSION)
                .putString("LevelName", name)
                .putInt("GameType", 1)            // creative
                .putBoolean("allowCommands", true)
                .putBoolean("hardcore", false)
                .putBoolean("initialized", true)
                .putInt("version", 19133)
                .putLong("Time", 6000).putLong("DayTime", 6000)
                .putInt("SpawnX", spawn.blockX()).putInt("SpawnY", spawn.blockY() + Y_OFFSET).putInt("SpawnZ", spawn.blockZ())
                .put("GameRules", CompoundBinaryTag.builder()
                        .putString("doDaylightCycle", "false").putString("doWeatherCycle", "false")
                        .putString("doMobSpawning", "false").build())
                .put("WorldGenSettings", CompoundBinaryTag.builder()
                        .putLong("seed", 0).putBoolean("generate_features", false).putBoolean("bonus_chest", false)
                        .put("dimensions", CompoundBinaryTag.builder().put("minecraft:overworld", overworld).build())
                        .build())
                .put("Version", CompoundBinaryTag.builder()
                        .putInt("Id", MinecraftServer.DATA_VERSION)
                        .putString("Name", MinecraftServer.VERSION_NAME)
                        .putString("Series", "main").putBoolean("Snapshot", false).build())
                .build();
        BinaryTagIO.writer().write(CompoundBinaryTag.builder().put("Data", data).build(), file, BinaryTagIO.Compression.GZIP);
    }
}
