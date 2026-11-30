package dev.viasauerbraten.map;

import dev.viasauerbraten.Coords;

import java.util.HashMap;
import java.util.Map;

/**
 * Where a Sauerbraten player can be, from the exact map geometry ({@link Occupancy}, mapmodels ignored):
 * a cell is <em>player space</em> when some position of a standing (or swimming) sauer player overlaps it.
 * The player is the engine's box: {@link Coords#SAUER_RADIUS} ≈ 4 units around the centre and
 * {@link #FIT_HEIGHT} = 15 units tall ({@code eyeheight + aboveeye}); it must stand on solid geometry
 * (or be in water). The overlap test uses {@link #CLEAR_HEIGHT} (the 2.6 block tall Minecraft player) so
 * a decoration never ends up at head height of the scaled Minecraft player either.
 *
 * <p>Cell coordinates are sauer cells (8 units, {@link Coords#SCALE}); MC block (x, y, z) is sauer cell
 * (x, z, y). Results are cached per cell.
 */
final class PlayerSpace {
    static final int S = 8;
    /** Height a sauer player needs (eyeheight 14 + aboveeye 1). */
    static final int FIT_HEIGHT = (int) Math.round(Coords.SAUER_EYEHEIGHT + Coords.SAUER_ABOVEEYE);
    /** Height kept clear above the feet (2.6 MC blocks, the scaled Minecraft player). */
    static final int CLEAR_HEIGHT = 21;
    /** Footprint (units) of the player box: 2 x radius 4.1 = 8.2 units always overlaps 9 units. */
    static final int FOOT = 9;

    private final Occupancy occ;
    private final Map<Integer, Boolean> cache = new HashMap<>();

    PlayerSpace(Occupancy occ) { this.occ = occ; }

    /** True if a sauer player standing anywhere could overlap the MC block (x, y, z). */
    boolean mcClear(int x, int y, int z) { return clear(x, z, y); }

    /** True if a standing / swimming sauer player can overlap sauer cell (cx, cy, cz). */
    boolean clear(int cx, int cy, int cz) {
        if (!occ.inside(cx, cy, cz)) return false;
        return cache.computeIfAbsent(occ.idx(cx, cy, cz), k -> compute(cx, cy, cz));
    }

    private boolean solidUnit(int ux, int uy, int uz) {
        int cx = Math.floorDiv(ux, S), cy = Math.floorDiv(uy, S), cz = Math.floorDiv(uz, S);
        if (!occ.inside(cx, cy, cz)) return true;
        int idx = occ.idx(cx, cy, cz);
        if (occ.clip[idx] >= 256) return true;
        return Occupancy.get(occ.solid[idx], ux & 7, uy & 7, uz & 7);
    }

    private boolean waterUnit(int ux, int uy, int uz) {
        int cx = Math.floorDiv(ux, S), cy = Math.floorDiv(uy, S), cz = Math.floorDiv(uz, S);
        if (!occ.inside(cx, cy, cz)) return false;
        return Occupancy.get(occ.water[occ.idx(cx, cy, cz)], ux & 7, uy & 7, uz & 7);
    }

    private boolean compute(int cx, int cy, int cz) {
        // player box: units [p - 4, p + 4) horizontally, [fz, fz + FIT) must be free, support at fz - 1;
        // it overlaps the cell when [p - 4, p + 4) meets [c*8, c*8 + 8) and [fz, fz + CLEAR) meets the cell's z range.
        int x0 = cx * S - (FOOT - 1), y0 = cy * S - (FOOT - 1);
        int w = S + 2 * (FOOT - 1);
        int fz0 = cz * S - (CLEAR_HEIGHT - 1), fz1 = cz * S + S - 1;
        int z0 = fz0 - 1, h = fz1 + FIT_HEIGHT - z0;
        boolean[][][] solid = new boolean[w][w][h];
        boolean[][][] water = new boolean[w][w][h];
        boolean any = false;
        for (int x = 0; x < w; x++)
            for (int y = 0; y < w; y++)
                for (int z = 0; z < h; z++) {
                    solid[x][y][z] = solidUnit(x0 + x, y0 + y, z0 + z);
                    water[x][y][z] = waterUnit(x0 + x, y0 + y, z0 + z);
                    if (!solid[x][y][z]) any = true;
                }
        if (!any) return false;
        // up[x][y][z] = free units upwards starting at z (capped)
        int[][][] up = new int[w][w][h + 1];
        for (int x = 0; x < w; x++)
            for (int y = 0; y < w; y++)
                for (int z = h - 1; z >= 0; z--)
                    up[x][y][z] = solid[x][y][z] ? 0 : Math.min(FIT_HEIGHT, up[x][y][z + 1] + 1 + (z == h - 1 ? FIT_HEIGHT : 0));
        int[][] fit = new int[w + 1][w + 1], sup = new int[w + 1][w + 1];
        for (int fz = fz0; fz <= fz1; fz++) {
            int zi = fz - z0;
            for (int x = 0; x < w; x++)
                for (int y = 0; y < w; y++) {
                    fit[x + 1][y + 1] = fit[x][y + 1] + fit[x + 1][y] - fit[x][y] + (up[x][y][zi] >= FIT_HEIGHT ? 1 : 0);
                    boolean s = solid[x][y][zi - 1] || water[x][y][zi];
                    sup[x + 1][y + 1] = sup[x][y + 1] + sup[x + 1][y] - sup[x][y] + (s ? 1 : 0);
                }
            // box origin (lower corner) a in [0, w - FOOT] covers units a .. a + FOOT - 1; it always overlaps the cell
            for (int a = 0; a + FOOT <= w; a++)
                for (int b = 0; b + FOOT <= w; b++) {
                    int f = fit[a + FOOT][b + FOOT] - fit[a][b + FOOT] - fit[a + FOOT][b] + fit[a][b];
                    if (f != FOOT * FOOT) continue;
                    int s = sup[a + FOOT][b + FOOT] - sup[a][b + FOOT] - sup[a + FOOT][b] + sup[a][b];
                    if (s > 0) return true;
                }
        }
        return false;
    }
}
