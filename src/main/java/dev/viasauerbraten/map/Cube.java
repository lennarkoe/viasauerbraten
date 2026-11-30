package dev.viasauerbraten.map;

/**
 * One octree node as stored in an OGZ file (engine/octa.h {@code struct cube}).
 *
 * <p>A node either has 8 {@link #children} (order: index bit0 = +x, bit1 = +y, bit2 = +z, see
 * {@code ivec(i, co, size)}), or it is a leaf with 12 edge bytes describing its (convex) shape.
 * Each edge byte holds two nibbles (low = start, high = end, 0..8 in eighths of the cube size)
 * along one axis. {@code edges[d*4 + c*2 + r]} is the edge parallel to axis {@code d} located at
 * corner coordinate {@code r} along axis {@code R[d]} and {@code c} along axis {@code C[d]}
 * (R = {1,2,0}, C = {2,0,1}).
 */
public final class Cube {
    public static final int[] R = {1, 2, 0};
    public static final int[] C = {2, 0, 1};

    /** Face orientations (engine/octa.h O_*). Same order as {@link #texture}. */
    public static final int O_LEFT = 0, O_RIGHT = 1, O_BACK = 2, O_FRONT = 3, O_BOTTOM = 4, O_TOP = 5;

    static final byte[] EDGES_SOLID = filled((byte) 0x80);
    static final byte[] EDGES_EMPTY = filled((byte) 0);

    /** Non-null for inner nodes (also for LOD cubes, whose own data is only an approximation). */
    public final Cube[] children;
    /** 12 edge bytes for leaves (shared constant arrays for fully solid / empty leaves). */
    public final byte[] edges;
    /** vslot index per face (O_LEFT..O_TOP); null for pure inner nodes. */
    public final short[] texture;
    /** Material bits (MAT_* of shared/iengine.h, already converted to the v33 layout). */
    public final int material;
    public final int merged;

    Cube(Cube[] children, byte[] edges, short[] texture, int material, int merged) {
        this.children = children;
        this.edges = edges;
        this.texture = texture;
        this.material = material;
        this.merged = merged;
    }

    private static byte[] filled(byte b) {
        byte[] e = new byte[12];
        java.util.Arrays.fill(e, b);
        return e;
    }

    public boolean isLeaf() { return children == null; }

    /** isempty(c): faces[0] == F_EMPTY (all x edges zero). */
    public boolean isEmpty() {
        return edges == EDGES_EMPTY || (edges[0] == 0 && edges[1] == 0 && edges[2] == 0 && edges[3] == 0);
    }

    public boolean isEntirelySolid() {
        if (edges == EDGES_SOLID) return true;
        for (byte b : edges) if (b != (byte) 0x80) return false;
        return true;
    }

    /** Start (coord=0) or end (coord=1) nibble of an edge. */
    public int edge(int d, int r, int c, int coord) {
        int e = edges[(d << 2) + (c << 1) + r] & 0xFF;
        return coord != 0 ? e >> 4 : e & 0xF;
    }

    private volatile CubeShape shape;

    /** Exact convex solid of this (non-trivial) leaf, built lazily (see {@link CubeShape}). */
    CubeShape shape() {
        CubeShape s = shape;
        if (s == null) shape = s = new CubeShape(this);
        return s;
    }

    /**
     * Point-in-shape test in cube-local eighths ({@code 0..8} per axis), using the engine's exact
     * collision solid (tight corner bounding box clipped by the face planes, {@code genclipplanes}).
     */
    public boolean containsLocal(double lx, double ly, double lz) {
        if (edges == EDGES_SOLID) return true;
        if (edges == EDGES_EMPTY || isEmpty()) return false;
        if (isEntirelySolid()) return lx >= 0 && ly >= 0 && lz >= 0 && lx <= 8 && ly <= 8 && lz <= 8;
        return shape().contains(lx, ly, lz);
    }
}
