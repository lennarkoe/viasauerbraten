package dev.viasauerbraten.map;

import net.minestom.server.instance.block.Block;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Final Minecraft block volume of a map, in MC coordinates {@code [0,sizeX) x [0,sizeY) x [0,sizeZ)}
 * (already converted through {@link dev.viasauerbraten.Coords}). Palette-compressed.
 */
public final class BlockGrid {
    private final int sx, sy, sz;
    private final short[] data;
    private final List<Block> palette = new ArrayList<>();
    private final Map<Block, Short> paletteIndex = new HashMap<>();

    BlockGrid(int sx, int sy, int sz) {
        this.sx = sx;
        this.sy = sy;
        this.sz = sz;
        this.data = new short[sx * sy * sz];
        id(Block.AIR);
    }

    public int sizeX() { return sx; }
    public int sizeY() { return sy; }
    public int sizeZ() { return sz; }

    private int idx(int x, int y, int z) { return (y * sz + z) * sx + x; }

    public boolean inside(int x, int y, int z) {
        return x >= 0 && y >= 0 && z >= 0 && x < sx && y < sy && z < sz;
    }

    short id(Block b) {
        Short s = paletteIndex.get(b);
        if (s != null) return s;
        if (palette.size() >= Short.MAX_VALUE) throw new IllegalStateException("palette overflow");
        short n = (short) palette.size();
        palette.add(b);
        paletteIndex.put(b, n);
        return n;
    }

    void set(int x, int y, int z, Block b) {
        if (inside(x, y, z)) data[idx(x, y, z)] = id(b);
    }

    public Block get(int x, int y, int z) {
        return inside(x, y, z) ? palette.get(data[idx(x, y, z)]) : Block.AIR;
    }

    /** Palette index at a position (0 = air). */
    public int paletteId(int x, int y, int z) { return inside(x, y, z) ? data[idx(x, y, z)] : 0; }

    public List<Block> palette() { return List.copyOf(palette); }

    /** Highest non-air y in a column, or -1. */
    public int topY(int x, int z) {
        for (int y = sy - 1; y >= 0; y--) if (data[idx(x, y, z)] != 0) return y;
        return -1;
    }

    /** Number of non-air blocks per block type. */
    public Map<Block, Integer> counts() {
        int[] c = new int[palette.size()];
        for (short s : data) c[s]++;
        Map<Block, Integer> m = new HashMap<>();
        for (int i = 1; i < c.length; i++) if (c[i] > 0) m.put(palette.get(i), c[i]);
        return m;
    }

    public long nonAirCount() {
        long n = 0;
        for (short s : data) if (s != 0) n++;
        return n;
    }
}
