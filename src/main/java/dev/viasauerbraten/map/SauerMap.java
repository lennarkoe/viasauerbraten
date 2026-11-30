package dev.viasauerbraten.map;

import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Fully parsed Sauerbraten OGZ map (see {@link OgzLoader}). All coordinates are sauer world units
 * (x, y horizontal, z up, 0..worldSize).
 */
public final class SauerMap {
    // header
    int version, headerSize, worldSize, numEnts, numPvs, lightmaps, blendmap, numVars, numVslots;
    /** v<=28 compat header map title (otherwise from the "maptitle" svar). */
    String compatTitle;
    Map<String, Object> vars = Map.of();
    String gameIdent = "fps";
    int entityExtraSize;
    byte[] gameExtras = new byte[0];
    int[] texMru = new int[0];
    List<SauerEntity> entities = List.of();
    List<VSlot> vslots = List.of();
    Cube[] root;
    boolean octreeFailed;
    // trailing sections (skipped data, recorded for validation)
    int[] lightmapTypes = new int[0];
    int numWaterPlanes;
    long pvsBytes;
    boolean blendmapOk = true;
    // stream validation
    long consumedBytes, totalBytes;
    int crc, fullCrc;
    // stats
    int leafCount, solidLeaves, emptyLeaves, deformedLeaves, lodCubes, innerNodes;
    Map<Integer, Integer> materialLeafCounts = Map.of();

    SauerMap() {}

    public int version() { return version; }
    public int headerSize() { return headerSize; }
    public int worldSize() { return worldSize; }
    public int numPvs() { return numPvs; }
    public int lightmaps() { return lightmaps; }
    public int blendmap() { return blendmap; }
    public int numVslots() { return numVslots; }
    /** Map variables saved in the map (name -> Integer / Float / String). */
    public Map<String, Object> vars() { return Collections.unmodifiableMap(vars); }
    public String gameIdent() { return gameIdent; }
    public int entityExtraSize() { return entityExtraSize; }
    public byte[] gameExtras() { return gameExtras.clone(); }
    public int[] texMru() { return texMru.clone(); }
    /** All entities, list index == entity index used by the protocol. */
    public List<SauerEntity> entities() { return entities; }
    public List<VSlot> vslots() { return vslots; }
    /** The 8 top-level octree children (each of size worldSize/2). */
    public Cube[] root() { return root; }
    public boolean octreeFailed() { return octreeFailed; }
    public int[] lightmapTypes() { return lightmapTypes.clone(); }
    public long consumedBytes() { return consumedBytes; }
    public long totalBytes() { return totalBytes; }
    /** CRC32 of the uncompressed bytes the Sauerbraten client consumes in load_world (= N_MAPCRC value). */
    public int crc() { return crc; }
    /** CRC32 of the whole uncompressed stream (equals {@link #crc()} when no trailing garbage exists). */
    public int fullCrc() { return fullCrc; }
    public int leafCount() { return leafCount; }
    public int solidLeaves() { return solidLeaves; }
    public int emptyLeaves() { return emptyLeaves; }
    public int deformedLeaves() { return deformedLeaves; }
    public int lodCubes() { return lodCubes; }
    public Map<Integer, Integer> materialLeafCounts() { return Collections.unmodifiableMap(materialLeafCounts); }

    public String title() {
        Object t = vars.get("maptitle");
        return t != null ? t.toString() : compatTitle != null ? compatTitle : "";
    }

    public int intVar(String name, int def) {
        return vars.get(name) instanceof Integer i ? i : def;
    }

    // ------------------------------------------------------------------ queries

    /** Leaf lookup result: the cube, its origin and size. */
    public record Leaf(Cube cube, int ox, int oy, int oz, int size) {}

    /** Finds the leaf containing integer-floored point (x,y,z), or null when outside the world. */
    public Leaf leafAt(double x, double y, double z) {
        int ix = (int) Math.floor(x), iy = (int) Math.floor(y), iz = (int) Math.floor(z);
        if (ix < 0 || iy < 0 || iz < 0 || ix >= worldSize || iy >= worldSize || iz >= worldSize) return null;
        int size = worldSize >> 1;
        Cube[] level = root;
        int ox = 0, oy = 0, oz = 0;
        while (true) {
            int i = ((ix >= ox + size) ? 1 : 0) | ((iy >= oy + size) ? 2 : 0) | ((iz >= oz + size) ? 4 : 0);
            if ((i & 1) != 0) ox += size;
            if ((i & 2) != 0) oy += size;
            if ((i & 4) != 0) oz += size;
            Cube c = level[i];
            if (c.children == null) return new Leaf(c, ox, oy, oz, size);
            level = c.children;
            size >>= 1;
        }
    }

    /** Material at a sauer point (MAT_* bits, see {@link Mat}); outside the world = AIR. */
    public int materialAt(double x, double y, double z) {
        Leaf l = leafAt(x, y, z);
        return l == null ? Mat.AIR : l.cube.material;
    }

    /** True when the point lies inside solid geometry (outside the world counts as solid). */
    public boolean isSolidAt(double x, double y, double z) {
        Leaf l = leafAt(x, y, z);
        if (l == null) return true;
        double k = 8.0 / l.size;
        return l.cube.containsLocal((x - l.ox) * k, (y - l.oy) * k, (z - l.oz) * k);
    }

    /** True when a point is inside a death material region (MAT_DEATH, includes old lava conversions). */
    public boolean isDeathAt(double x, double y, double z) {
        return Mat.isDeath(materialAt(x, y, z));
    }

    public String summary() {
        return String.format("OCTA v%d ws=%d ents=%d vslots=%d vars=%d lightmaps=%d pvs=%d blendmap=%d leaves=%d "
                        + "(solid %d, empty %d, deformed %d, lod %d) inner=%d bytes %d/%d crc=%08x full=%08x%s",
                version, worldSize, entities.size(), vslots.size(), vars.size(), lightmaps, numPvs, blendmap,
                leafCount, solidLeaves, emptyLeaves, deformedLeaves, lodCubes, innerNodes, consumedBytes, totalBytes,
                crc, fullCrc, octreeFailed ? " OCTREE-FAILED" : "");
    }
}
