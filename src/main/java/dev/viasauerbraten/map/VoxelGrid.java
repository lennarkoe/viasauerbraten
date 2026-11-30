package dev.viasauerbraten.map;

import dev.viasauerbraten.Coords;

import java.util.BitSet;

/**
 * Result of {@link Voxelizer}: one cell per {@link Coords#SCALE}-sized sauer cube, indexed in SAUER
 * orientation ({@code cx = sx/8, cy = sy/8, cz = sz/8}). Use {@link #mcX}/{@link #mcY}/{@link #mcZ}
 * (which go through {@link Coords}) to place cells in Minecraft.
 */
public final class VoxelGrid {
    public static final byte AIR = 0, FULL = 1, SLAB_BOTTOM = 2, SLAB_TOP = 3, WATER = 4, LAVA = 5, GLASS = 6,
            CLIP = 7, SKY = 8,
            /** solid shape given by {@link #shape} (a {@link ShapeTemplates} template id). */
            SHAPED = 9,
            /** glass material as a glass pane ({@link #shape} = pane template). */
            GLASS_PANE = 10;
    /** {@link #flags} bit: the (non full) block is waterlogged. */
    public static final byte WATERLOGGED = 1;

    final int n;          // cells per axis
    final int worldSize;
    final byte[] kind;
    /** vslot of the dominant visible face for FULL/SLAB cells (-1 = unknown / hidden). */
    final short[] vslot;
    /** template id per cell (see {@link ShapeTemplates}); -1 = none. */
    final short[] shape;
    final byte[] flags;
    /** {@link ShapeTemplates.MatClass} ordinal used for the thin shape of a cell. */
    final byte[] matClass;
    /** cells with MAT_DEATH covering at least half the cell. */
    final BitSet death;
    /** cells that had any clip / gameclip material (for debugging & gameplay). */
    final BitSet gameclip;

    VoxelGrid(int worldSize) {
        this.worldSize = worldSize;
        this.n = (int) Math.ceil(worldSize / Coords.SCALE);
        long total = (long) n * n * n;
        if (total > Integer.MAX_VALUE) throw new IllegalArgumentException("world too large: " + worldSize);
        kind = new byte[(int) total];
        vslot = new short[(int) total];
        java.util.Arrays.fill(vslot, (short) -1);
        shape = new short[(int) total];
        java.util.Arrays.fill(shape, (short) -1);
        flags = new byte[(int) total];
        matClass = new byte[(int) total];
        death = new BitSet();
        gameclip = new BitSet();
    }

    public int size() { return n; }

    public int worldSize() { return worldSize; }

    int idx(int cx, int cy, int cz) { return (cz * n + cy) * n + cx; }

    public boolean inside(int cx, int cy, int cz) {
        return cx >= 0 && cy >= 0 && cz >= 0 && cx < n && cy < n && cz < n;
    }

    public byte kind(int cx, int cy, int cz) { return inside(cx, cy, cz) ? kind[idx(cx, cy, cz)] : FULL; }

    public int vslot(int cx, int cy, int cz) { return vslot[idx(cx, cy, cz)]; }

    public boolean isDeath(int cx, int cy, int cz) { return inside(cx, cy, cz) && death.get(idx(cx, cy, cz)); }

    public boolean isGameclip(int cx, int cy, int cz) { return inside(cx, cy, cz) && gameclip.get(idx(cx, cy, cz)); }

    public static boolean blocksMovement(byte k) {
        return k == FULL || k == SLAB_BOTTOM || k == SLAB_TOP || k == GLASS || k == CLIP || k == SKY || k == SHAPED
                || k == GLASS_PANE;
    }

    public int shape(int cx, int cy, int cz) { return inside(cx, cy, cz) ? shape[idx(cx, cy, cz)] : -1; }

    public boolean waterlogged(int cx, int cy, int cz) { return inside(cx, cy, cz) && (flags[idx(cx, cy, cz)] & WATERLOGGED) != 0; }

    // ---------------------------------------------------------------- cell <-> MC (via Coords)

    /** Center of a cell in sauer units. */
    public double sauerCenter(int c) { return c * Coords.SCALE + Coords.SCALE / 2; }

    public int mcX(int cx, int cy, int cz) { return (int) Math.floor(Coords.toMc(sauerCenter(cx), sauerCenter(cy), sauerCenter(cz)).x()); }

    public int mcY(int cx, int cy, int cz) { return (int) Math.floor(Coords.toMc(sauerCenter(cx), sauerCenter(cy), sauerCenter(cz)).y()); }

    public int mcZ(int cx, int cy, int cz) { return (int) Math.floor(Coords.toMc(sauerCenter(cx), sauerCenter(cy), sauerCenter(cz)).z()); }
}
