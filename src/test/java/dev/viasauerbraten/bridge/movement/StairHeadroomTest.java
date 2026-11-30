package dev.viasauerbraten.bridge.movement;

import dev.viasauerbraten.map.BlockGrid;
import dev.viasauerbraten.map.LoadedMap;
import dev.viasauerbraten.map.MapRepository;
import net.minestom.server.MinecraftServer;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.instance.block.Block;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StairHeadroomTest {
    static LoadedMap map;

    @BeforeAll
    static void load() throws Exception {
        if (MinecraftServer.process() == null) MinecraftServer.init();
        map = new MapRepository(Path.of("build/tmpcache-offline"), MapRepository.DEFAULT_SVN, false).load("venice");
    }

    @AfterAll
    static void release() { map = null; } // the test JVM heap is shared with the map tests

    @Test
    void stairsInVenice() {
        BlockGrid g = map.blocks();
        int steps = 0, lowForUs = 0, shrinkOk = 0, tooLowEvenForSauer = 0;
        for (int y = 1; y < g.sizeY() - 1; y++)
            for (int z = 0; z < g.sizeZ(); z++)
                for (int x = 0; x < g.sizeX(); x++) {
                    Block b = g.get(x, y, z);
                    if (!b.key().value().endsWith("_stairs") || !"bottom".equals(b.getProperty("half"))) continue;
                    steps++;
                    double top = y + 1;
                    double clear = StairHeadroom.ceilingAbove(g, x, z, top) - top;
                    if (clear >= StairHeadroom.FULL_HEIGHT || clear < StairHeadroom.SAUER_HEIGHT) continue;
                    lowForUs++;
                    double h = StairHeadroom.desiredHeight(g, new Pos(x + 0.5, top, z + 0.5), StairHeadroom.FULL_HEIGHT);
                    assertTrue(h >= StairHeadroom.SAUER_HEIGHT - 1e-9 && h <= StairHeadroom.FULL_HEIGHT + 1e-9);
                    if (h <= clear) shrinkOk++;
                    if (clear < StairHeadroom.SAUER_HEIGHT + StairHeadroom.MARGIN) tooLowEvenForSauer++;
                }
        System.out.printf("stairs %d, headroom < 2.6: %d, player shrinks to fit: %d, too low even for sauer height: %d%n",
                steps, lowForUs, shrinkOk, tooLowEvenForSauer);
        assertTrue(shrinkOk >= lowForUs - tooLowEvenForSauer, "walkable low stairs must shrink the player enough");
    }

    @Test
    void openSkyStaysFullHeight() {
        BlockGrid g = map.blocks();
        // highest open column: standing on top of the map
        int x = g.sizeX() / 2, z = g.sizeZ() / 2, y = g.sizeY() - 1;
        while (y > 0 && g.get(x, y - 1, z).air()) y--;
        assertEquals(StairHeadroom.FULL_HEIGHT, StairHeadroom.desiredHeight(g, new Pos(x + 0.5, y, z + 0.5), StairHeadroom.SAUER_HEIGHT), 1e-9);
    }

    @Test
    void churchLadderShrinksToSauerSize() {
        BlockGrid g = map.blocks();
        assertTrue(g.get(10, 75, 45).compare(Block.LADDER), "church ladder column at 10,73..80,45");
        // standing at the foot of the ladder and halfway up
        assertEquals(StairHeadroom.SAUER_HEIGHT, StairHeadroom.desiredHeight(g, new Pos(10.5, 73, 44.5), StairHeadroom.FULL_HEIGHT), 1e-9);
        assertEquals(StairHeadroom.SAUER_HEIGHT, StairHeadroom.desiredHeight(g, new Pos(10.5, 77, 44.6), StairHeadroom.FULL_HEIGHT), 1e-9);
    }
}
