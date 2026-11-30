package dev.viasauerbraten.map;

import net.minestom.server.instance.block.Block;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Venice: ladders (thin stepped sauer geometry -> Minecraft ladder columns) and mapmodel stand-ins
 * (decorative only, never collidable where a sauer player fits).
 */
class LadderAndDecorationTest {
    static LoadedMap map;
    static BlockGrid g;
    static PlayerSpace space;

    @BeforeAll
    static void load() throws Exception {
        map = new MapRepository(Path.of("build/tmpcache-offline"), MapRepository.DEFAULT_SVN, false).load("venice");
        g = map.blocks();
        space = new PlayerSpace(Occupancy.build(map.sauer()));
    }

    @AfterAll
    static void release() {
        map = null;
        g = null;
        space = null;
    }

    static boolean collides(int x, int y, int z) {
        return g.inside(x, y, z) ? LoadedMap.collisionTop(g.get(x, y, z)) > 0 : y < 0;
    }

    // ------------------------------------------------------------------ cell classification

    @Test
    void rungAndRailMasks() {
        long[] rung = new long[8];
        rung[3] = 0xFFL << 32;          // a bar along x at y = 4, layer 3
        rung[7] = 0xFFL << 40;          // next rung at y = 5, layer 7
        assertTrue(Ladders.isRung(rung));
        long[] slab = new long[8];
        for (int z = 0; z < 4; z++) slab[z] = -1L;
        assertFalse(Ladders.isRung(slab), "a slab is not a rung");
        long[] plate = new long[8];
        plate[0] = -1L;                 // full 8x8 layer: a floor plate, not a bar
        assertFalse(Ladders.isRung(plate));
        long[] rail = new long[8];
        for (int z = 0; z < 8; z++) rail[z] = 1L << (4 * 8 + 7) | 1L << (5 * 8 + 7);
        assertTrue(Ladders.isRail(rail));
        assertFalse(Ladders.isRung(rail));
        assertFalse(Ladders.isRail(Occupancy.FULL));
    }

    // ------------------------------------------------------------------ ladders

    @Test
    void churchLadderIsAContinuousClimbableColumn() {
        Ladders.Ladder church = map.ladders().stream().filter(l -> l.x() == 10 && l.z() == 45).findFirst()
                .orElseThrow(() -> new AssertionError("no ladder in the church (MC 10, 73..80, 45): " + map.ladders()));
        assertEquals("north", church.facing());
        assertTrue(church.yBottom() <= 73, "starts on the gallery floor (y 73): " + church);
        assertTrue(church.yTop() >= 80, "reaches the upper floor (feet 80.5): " + church);
        // the old thin rungs/rails (dark oak fences at x 9..11, y 73..76) are gone
        for (int y = 73; y <= 81; y++)
            for (int x = 9; x <= 11; x++)
                for (int z = 44; z <= 46; z++)
                    assertFalse(g.get(x, y, z).key().value().endsWith("_fence"), "leftover rung/rail at " + x + "," + y + "," + z);
    }

    @Test
    void everyLadderIsClimbableWithAnExitAtTheTop() {
        assertFalse(map.ladders().isEmpty());
        for (Ladders.Ladder l : map.ladders()) {
            assertTrue(l.yTop() - l.yBottom() >= 2, "too short: " + l);
            for (int y = l.yBottom(); y <= l.yTop(); y++) {
                Block b = g.get(l.x(), y, l.z());
                assertTrue(b.compare(Block.LADDER), "gap in ladder " + l + " at y " + y + ": " + b.state());
                assertEquals(l.facing(), b.getProperty("facing"), "facing at y " + y);
                boolean water = map.voxels().kind(l.x(), l.z(), y) == VoxelGrid.WATER;
                if (water) assertEquals("true", b.getProperty("waterlogged"), "ladder in water must be waterlogged " + l);
            }
            // reachable from the floor: something to stand on at most one block below the bottom ladder
            assertTrue(collides(l.x(), l.yBottom() - 1, l.z()) || collides(l.x(), l.yBottom() - 2, l.z())
                    || g.get(l.x(), l.yBottom() - 1, l.z()).compare(Block.WATER), "bottom floats: " + l);
            // headroom above the top ladder
            assertFalse(collides(l.x(), l.yTop() + 1, l.z()), "no headroom above " + l);
            // an exit at the top: a side (not the back) with a floor at the top level and room above it
            int[] back = Ladders.BACK.get(l.facing());
            boolean exit = false;
            List<String> sides = new ArrayList<>();
            for (int[] d : new int[][]{{0, 1}, {0, -1}, {1, 0}, {-1, 0}}) {
                if (d[0] == back[0] && d[1] == back[1]) continue;
                int nx = l.x() + d[0], nz = l.z() + d[1], y = l.yTop();
                double t = LoadedMap.collisionTop(g.get(nx, y, nz));
                double feet = t > 0 && t <= 0.6 ? y + t : t == 0 && LoadedMap.collisionTop(g.get(nx, y - 1, nz)) >= 0.9 ? y : Double.NaN;
                sides.add(nx + "," + y + "," + nz + "=" + g.get(nx, y, nz).key().value());
                if (Double.isNaN(feet)) continue;
                if (!collides(nx, y + 1, nz) && (feet + 1.875 <= y + 2 || !collides(nx, y + 2, nz))) exit = true;
            }
            assertTrue(exit, "no exit at the top of " + l + " sides " + sides);
        }
    }

    // ------------------------------------------------------------------ stand-ins

    @Test
    void standInsNeverCollideInPlayerSpace() {
        assertFalse(map.standIns().isEmpty());
        List<String> bad = new ArrayList<>();
        for (MapModels.Placed p : map.standIns())
            // tree trunks are solid in sauer as well and are placed on purpose (user request)
            if (MapModels.collides(p.block()) && !p.block().compare(net.minestom.server.instance.block.Block.OAK_LOG)
                    && space.mcClear(p.x(), p.y(), p.z()))
                bad.add(p.model() + " #" + p.entity() + " " + p.block().state() + " at " + p.x() + "," + p.y() + "," + p.z());
        assertTrue(bad.isEmpty(), "collidable stand-ins in walkable space: " + bad);
    }

    @Test
    void lampPassageIsOpen() {
        // makke/strahler (spotlight) #159 at MC 9.5 65 89.5, right behind the archway at z 88
        assertTrue(space.mcClear(9, 65, 89), "the passage is sauer player space");
        for (MapModels.Placed p : map.standIns())
            if (p.x() >= 8 && p.x() <= 10 && p.y() >= 64 && p.y() <= 66 && p.z() >= 88 && p.z() <= 90)
                assertFalse(MapModels.collides(p.block()), "stand-in blocks the passage: " + p);
        assertFalse(collides(9, 64, 89));
        assertFalse(collides(9, 65, 89));
        for (MapModels.Placed p : map.standIns())
            if (p.entity() == 159) assertFalse(MapModels.collides(p.block()), "spotlight stand-in collides: " + p);
    }

    @Test
    void playerSpaceExcludesSolidAndTightCells() {
        // deep below the map floor / inside the church wall
        assertFalse(space.mcClear(10, 30, 45));
        // open street at the lamp passage, the gallery in front of the church ladder
        assertTrue(space.mcClear(10, 73, 44));
    }
}
