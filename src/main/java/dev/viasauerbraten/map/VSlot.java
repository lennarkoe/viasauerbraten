package dev.viasauerbraten.map;

import java.util.List;

/**
 * Virtual texture slot as loaded by {@code loadvslots()} (engine/worldio.cpp). Slots with
 * {@code changed == 0} are plain slots that get bound to the texture slots declared in the map cfg;
 * slots with {@code changed != 0} are variants (scale/rotation/colour/... overrides) of the slot whose
 * variant chain they belong to ({@code prev} = previous vslot index in that chain, -1 = none).
 */
public record VSlot(int index, int changed, int prev,
                    List<ShaderParam> params, float scale, int rotation, int offsetX, int offsetY,
                    float scrollX, float scrollY, int layer, float alphaFront, float alphaBack,
                    float[] colorScale) {

    public static final int VSLOT_SHPARAM = 0, VSLOT_SCALE = 1, VSLOT_ROTATION = 2, VSLOT_OFFSET = 3,
            VSLOT_SCROLL = 4, VSLOT_LAYER = 5, VSLOT_ALPHA = 6, VSLOT_COLOR = 7;

    public record ShaderParam(String name, float[] val) {}

    static VSlot plain(int index) {
        return new VSlot(index, 0, -1, List.of(), 1f, 0, 0, 0, 0f, 0f, 0, 0.5f, 0f, new float[]{1f, 1f, 1f});
    }
}
