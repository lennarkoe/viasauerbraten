package dev.viasauerbraten.map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Network test: resolves $DOWNLOAD_MAP through MapRepository (SVN download + texture colour fetch)
 * into $MAP_CACHE (default build/map-cache). Also used once to generate maps/texcolors.properties.
 */
class MapDownloadTest {
    @Test
    @EnabledIfEnvironmentVariable(named = "DOWNLOAD_MAP", matches = ".+")
    void downloadAndLoad() throws Exception {
        String cache = System.getenv().getOrDefault("MAP_CACHE", "build/map-cache");
        MapRepository repo = new MapRepository(Path.of(cache), MapRepository.DEFAULT_SVN, true);
        LoadedMap m = repo.load(System.getenv("DOWNLOAD_MAP"));
        System.out.println(m.sauer().summary());
        System.out.println("slots " + m.textureSlots().slotCount() + " non-air " + m.blocks().nonAirCount());
        m.textureDecisions().forEach((k, v) -> System.out.println("DEC " + k + " -> " + v.block() + " (" + v.reason() + ")"));
        assertFalse(m.sauer().octreeFailed());
    }
}
