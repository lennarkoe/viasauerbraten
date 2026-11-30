package dev.viasauerbraten.sauer;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.CRC32;
import java.util.zip.GZIPInputStream;

/**
 * Supplies what the real client derives from its local copy of the map after N_MAPCHANGE
 * (client.cpp sendmessages: N_MAPCRC, N_ITEMLIST, and the mode specific N_INITFLAGS / N_BASES /
 * N_INITTOKENS). All methods may return null when unknown.
 */
public interface MapDataProvider {

    /** An item entity: index in the map's entity list and its type (I_SHELLS..I_QUAD). */
    record MapItem(int index, int type) {}

    /**
     * A mode spot in sauer world coordinates: CTF flag (team 1/2, or -1 for hold spawns),
     * capture base (ammo type) or collect base (team 1/2).
     */
    record ModeSpot(int teamOrType, float x, float y, float z) {}

    /** crc32 of the decompressed .ogz contents (== server mapcrc), or null if the map is not known. */
    Integer mapCrc(String mapName);

    /** Items of the map, used when the server asks for them (N_MAPCHANGE hasItems). */
    default List<MapItem> items(String mapName) { return null; }

    /** Mode spots for ctf/protect/hold (flags), capture (bases) or collect (bases). */
    default List<ModeSpot> modeSpots(String mapName, int mode) { return null; }

    /** Default: computes the crc of classpath resource {@code maps/<name>.ogz}. */
    static MapDataProvider classpath() {
        Map<String, Integer> cache = new ConcurrentHashMap<>();
        return name -> {
            if (name == null || name.isEmpty()) return null;
            Integer c = cache.get(name);
            if (c != null) return c == Integer.MIN_VALUE ? null : c;
            Integer crc = null;
            try (InputStream in = MapDataProvider.class.getClassLoader().getResourceAsStream("maps/" + name + ".ogz")) {
                if (in != null) crc = ogzCrc(in);
            } catch (IOException ignored) {
            }
            cache.put(name, crc == null ? Integer.MIN_VALUE : crc);
            return crc;
        };
    }

    /** crc32 over the full gunzipped stream (what Sauerbraten's gzstream::getcrc() returns after reading to the end). */
    static int ogzCrc(InputStream ogz) throws IOException {
        CRC32 crc = new CRC32();
        try (GZIPInputStream in = new GZIPInputStream(ogz, 65536)) {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) crc.update(buf, 0, n);
        }
        return (int) crc.getValue();
    }
}
