package dev.viasauerbraten.map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/** Parses every *.ogz in $OGZ_DIR (e.g. downloaded base maps) and checks the stream is consumed exactly. */
class OtherMapsTest {
    @Test
    @EnabledIfEnvironmentVariable(named = "OGZ_DIR", matches = ".+")
    void parseAll() throws Exception {
        List<Path> files;
        try (Stream<Path> s = Files.list(Path.of(System.getenv("OGZ_DIR")))) {
            files = s.filter(p -> p.toString().endsWith(".ogz")).sorted().toList();
        }
        for (Path f : files) {
            SauerMap m = OgzLoader.load(f);
            System.out.println(f.getFileName() + ": " + m.summary() + " ents=" + new MapEntities(m).countByType());
            assertFalse(m.octreeFailed(), f.toString());
            assertEquals(m.totalBytes(), m.consumedBytes(), f.toString());
            if (m.worldSize() <= 2048) {
                long t = System.nanoTime();
                VoxelGrid g = Voxelizer.voxelize(m);
                System.out.println("  voxelized " + g.size() + "^3 in " + (System.nanoTime() - t) / 1_000_000 + " ms");
            }
        }
    }
}
