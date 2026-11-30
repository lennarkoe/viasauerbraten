package dev.viasauerbraten.map;

/** Sauerbraten material bits (shared/iengine.h, map version 33 layout). */
public final class Mat {
    private Mat() {}

    public static final int INDEX_SHIFT = 0, VOLUME_SHIFT = 2, CLIP_SHIFT = 5, FLAG_SHIFT = 8;
    public static final int INDEX = 3 << INDEX_SHIFT, VOLUME = 7 << VOLUME_SHIFT, CLIP = 7 << CLIP_SHIFT,
            FLAGS = 0xFF << FLAG_SHIFT;

    public static final int AIR = 0;
    public static final int WATER = 1 << VOLUME_SHIFT;
    public static final int LAVA = 2 << VOLUME_SHIFT;
    public static final int GLASS = 3 << VOLUME_SHIFT;
    public static final int NOCLIP = 1 << CLIP_SHIFT;
    public static final int MAT_CLIP = 2 << CLIP_SHIFT;
    public static final int GAMECLIP = 3 << CLIP_SHIFT;
    public static final int DEATH = 1 << FLAG_SHIFT;
    public static final int ALPHA = 4 << FLAG_SHIFT;

    /** convertoldmaterial() for map versions 27..32 (one byte). */
    static int convertOld(int mat) {
        return ((mat & 7) << VOLUME_SHIFT) | (((mat >> 3) & 3) << CLIP_SHIFT) | (((mat >> 5) & 7) << FLAG_SHIFT);
    }

    /** matconv[] for map versions < 27. */
    static int convertAncient(int mat) {
        int[] conv = {AIR, WATER, MAT_CLIP, GLASS | MAT_CLIP, NOCLIP, LAVA | DEATH, GAMECLIP, DEATH};
        return mat >= 0 && mat < conv.length ? conv[mat] : AIR;
    }

    public static int volume(int m) { return m & VOLUME; }
    public static int clip(int m) { return m & CLIP; }
    public static boolean isDeath(int m) { return (m & DEATH) != 0; }

    public static String describe(int m) {
        StringBuilder sb = new StringBuilder();
        switch (volume(m)) {
            case WATER -> sb.append("water");
            case LAVA -> sb.append("lava");
            case GLASS -> sb.append("glass");
            default -> {}
        }
        if ((m & INDEX) != 0 && volume(m) != 0) sb.append(m & INDEX);
        switch (clip(m)) {
            case NOCLIP -> sb.append(sb.isEmpty() ? "" : "+").append("noclip");
            case MAT_CLIP -> sb.append(sb.isEmpty() ? "" : "+").append("clip");
            case GAMECLIP -> sb.append(sb.isEmpty() ? "" : "+").append("gameclip");
            default -> {}
        }
        if (isDeath(m)) sb.append(sb.isEmpty() ? "" : "+").append("death");
        if ((m & ALPHA) != 0) sb.append(sb.isEmpty() ? "" : "+").append("alpha");
        return sb.isEmpty() ? "air" : sb.toString();
    }
}
