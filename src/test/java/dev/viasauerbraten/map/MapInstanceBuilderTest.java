package dev.viasauerbraten.map;

import net.minestom.server.Auth;
import net.minestom.server.MinecraftServer;
import net.minestom.server.instance.block.Block;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class MapInstanceBuilderTest {

    @Test
    void buildsInstanceMatchingGrid() throws Exception {
        MinecraftServer.init(new Auth.Offline());
        LoadedMap map = new MapRepository(Path.of("build/tmpcache-offline"), MapRepository.DEFAULT_SVN, false).load("venice");
        long t = System.nanoTime();
        MapInstanceBuilder.Built built = MapInstanceBuilder.build(map);
        System.out.println("build ms " + (System.nanoTime() - t) / 1_000_000 + " spawn " + built.spawn());
        BlockGrid g = map.blocks();
        int checked = 0, mismatches = 0;
        for (int y = 0; y < g.sizeY(); y += 3)
            for (int z = 0; z < g.sizeZ(); z += 5)
                for (int x = 0; x < g.sizeX(); x += 7) {
                    Block expected = g.get(x, y, z);
                    Block actual = built.instance().getBlock(x, y, z);
                    checked++;
                    if (!expected.compare(actual, Block.Comparator.STATE)) mismatches++;
                }
        System.out.println("checked " + checked + " mismatches " + mismatches);
        assertEquals(0, mismatches);
        // spawn has 2 blocks of headroom
        var s = built.spawn();
        assertTrue(built.instance().getBlock(s.add(0, 0.6, 0)).air() || !built.instance().getBlock(s.add(0, 0.6, 0)).solid());
        assertFalse(built.instance().getBlock(s.add(0, 1.5, 0)).solid());
    }
}
