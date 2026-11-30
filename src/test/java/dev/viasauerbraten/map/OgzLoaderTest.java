package dev.viasauerbraten.map;

import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.util.Map;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.*;

class OgzLoaderTest {

    @Test
    void parsesVeniceCompletely() throws Exception {
        SauerMap m;
        try (InputStream in = getClass().getResourceAsStream("/maps/venice.ogz")) {
            assertNotNull(in);
            m = OgzLoader.load(in);
        }
        System.out.println(m.summary());
        System.out.println("vars: " + m.vars());
        Map<String, Integer> counts = new TreeMap<>();
        for (SauerEntity e : m.entities()) counts.merge(MapEntities.Type.of(e.type()).name(), 1, Integer::sum);
        System.out.println("entities: " + counts);
        Map<String, Integer> mats = new TreeMap<>();
        m.materialLeafCounts().forEach((k, v) -> mats.merge(Mat.describe(k), v, Integer::sum));
        System.out.println("material leaves: " + mats);
        assertEquals(33, m.version());
        assertEquals(1024, m.worldSize());
        assertFalse(m.octreeFailed());
        assertEquals(m.totalBytes(), m.consumedBytes(), "whole stream consumed");
        assertEquals(m.fullCrc(), m.crc());
        // venice as shipped with Sauerbraten 2020 edition (SVN r6270) = what the live server runs
        assertEquals((int) 3943388138L, m.crc(), "crc must match the server's venice");
        assertTrue(m.entities().size() > 250);
    }
}
