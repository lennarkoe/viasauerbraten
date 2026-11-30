package dev.viasauerbraten.map;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ShapeTemplatesTest {
    static boolean full(ShapeTemplates.Template t, int x, int y, int z) { return (t.full[z] >>> (y * 8 + x) & 1) != 0; }

    static ShapeTemplates.Template find(String state) {
        net.minestom.server.instance.block.Block want = net.minestom.server.instance.block.Block.fromState(state);
        for (ShapeTemplates.Template t : ShapeTemplates.get().all) if (t.block.compare(want, net.minestom.server.instance.block.Block.Comparator.STATE)) return t;
        throw new AssertionError("no template " + state);
    }

    @Test
    void orientation() {
        ShapeTemplates st = ShapeTemplates.get();
        System.out.println("templates: " + st.all.size());
        assertEquals(512, st.fullBlock.fullCount);
        assertEquals(256, st.slabBottom.fullCount);
        assertTrue(full(st.slabBottom, 3, 3, 0));
        assertFalse(full(st.slabBottom, 3, 3, 7));
        // stairs facing north (MC -z = sauer -y): the high part is at small sauer y
        ShapeTemplates.Template s = find("minecraft:stone_stairs[facing=north,half=bottom,shape=straight,waterlogged=false]");
        assertTrue(full(s, 4, 1, 6));
        assertFalse(full(s, 4, 6, 6));
        assertEquals(384, s.fullCount);
        // open trapdoor facing north: plate on the south (+z MC = +y sauer) side
        ShapeTemplates.Template td = find("minecraft:oak_trapdoor[facing=north,half=bottom,open=true,powered=false,waterlogged=false]");
        assertEquals(3, td.plateSide);
        assertTrue(full(td, 4, 7, 4));
        assertEquals(64, td.fullCount);
        assertEquals(64, td.halfCount);
        ShapeTemplates.Template tb = find("minecraft:oak_trapdoor[facing=north,half=top,open=false,powered=false,waterlogged=false]");
        assertEquals(5, tb.plateSide);
    }
}
