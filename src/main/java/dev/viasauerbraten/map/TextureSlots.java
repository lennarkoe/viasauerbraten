package dev.viasauerbraten.map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

/**
 * Texture slots declared by a map cfg (and the package cfgs it execs), plus the binding of the map's
 * vslots to those slots, mirroring engine/texture.cpp ({@code texture}, {@code emptyvslot},
 * {@code reassignvslot}, {@code lookupvslot}).
 *
 * <p>Only the cubescript commands relevant for slots are interpreted: {@code texturereset},
 * {@code texture}, {@code exec}; everything else is ignored.
 */
public final class TextureSlots {
    private static final Logger LOG = LoggerFactory.getLogger(TextureSlots.class);
    static final int DEFAULT_SKY = 0, DEFAULT_GEOM = 1;

    private static final Set<String> SLOT_TEX_TYPES = Set.of("c", "u", "d", "n", "g", "s", "z", "a", "e");
    private static final Set<String> MATERIALS = Set.of("air", "water", "water1", "water2", "water3", "water4",
            "glass", "glass1", "glass2", "glass3", "glass4", "lava", "lava1", "lava2", "lava3", "lava4",
            "clip", "noclip", "gameclip", "death", "alpha");

    /** Diffuse texture path per slot, e.g. "ik2k/ik_brick_6464c.jpg" (relative to packages/). */
    private final List<String> slots = new ArrayList<>();
    /** vslot index -> slot index (-1 = unbound). */
    private int[] vslotToSlot = new int[0];

    private TextureSlots() {}

    /**
     * Builds the slot table for a map.
     *
     * @param map        parsed map (for its vslots)
     * @param mapCfg     map cfg text (may be null -> only default slots)
     * @param execLoader resolves an exec path such as {@code packages/dg/package.cfg} to its text
     *                   (empty when unavailable)
     */
    public static TextureSlots build(SauerMap map, String mapCfg, Function<String, Optional<String>> execLoader) {
        TextureSlots ts = new TextureSlots();
        if (mapCfg != null) ts.run(mapCfg, execLoader, new HashSet<>(), 0);
        ts.bind(map.vslots());
        return ts;
    }

    public List<String> slots() { return List.copyOf(slots); }

    public int slotCount() { return slots.size(); }

    /** Slot index for a vslot as {@code lookupvslot} resolves it (unbound -> DEFAULT_GEOM). */
    public int slotOf(int vslot) {
        if (vslot >= 0 && vslot < vslotToSlot.length && vslotToSlot[vslot] >= 0) return vslotToSlot[vslot];
        return slots.size() > DEFAULT_GEOM ? DEFAULT_GEOM : -1;
    }

    /** Diffuse texture path of a vslot ("" when nothing is known). */
    public String textureOf(int vslot) {
        int s = slotOf(vslot);
        return s >= 0 && s < slots.size() ? slots.get(s) : "";
    }

    public boolean isSky(int vslot) { return slotOf(vslot) == DEFAULT_SKY; }

    // ------------------------------------------------------------------ binding

    private void bind(List<VSlot> vslots) {
        int n = Math.max(vslots.size(), slots.size());
        int[] owner = new int[n];
        java.util.Arrays.fill(owner, -1);
        boolean[] changed = new boolean[n];
        int[] next = new int[n];
        java.util.Arrays.fill(next, -1);
        for (VSlot v : vslots) changed[v.index()] = v.changed() != 0;
        for (VSlot v : vslots) if (v.prev() >= 0 && v.prev() < vslots.size()) next[v.prev()] = v.index();
        int total = vslots.size();
        int lastVariantIndex = -1; // index of the last slot's "variants" head
        for (int s = 0; s < slots.size(); s++) {
            int offset = lastVariantIndex + 1;
            int found = -1;
            for (int i = offset; i < total; i++) if (!changed[i]) { found = i; break; }
            if (found < 0) { // vslots.add(new VSlot(&owner, vslots.length()))
                if (total >= owner.length) {
                    owner = java.util.Arrays.copyOf(owner, total + 16);
                    next = grow(next, total + 16);
                    changed = java.util.Arrays.copyOf(changed, total + 16);
                }
                found = total++;
            }
            for (int v = found, guard = 0; v >= 0 && guard < total; v = next[v], guard++) owner[v] = s;
            lastVariantIndex = found;
        }
        vslotToSlot = java.util.Arrays.copyOf(owner, total);
    }

    private static int[] grow(int[] a, int n) {
        int[] b = java.util.Arrays.copyOf(a, n);
        for (int i = a.length; i < n; i++) b[i] = -1;
        return b;
    }

    // ------------------------------------------------------------------ mini cubescript

    private void run(String text, Function<String, Optional<String>> loader, Set<String> seen, int depth) {
        if (depth > 8) return;
        for (List<String> cmd : parse(text)) {
            if (cmd.isEmpty()) continue;
            switch (cmd.get(0)) {
                case "texturereset" -> {
                    int keep = cmd.size() > 1 ? parseInt(cmd.get(1)) : 0;
                    while (slots.size() > Math.max(0, keep)) slots.removeLast();
                }
                case "texture" -> texture(cmd);
                case "exec" -> {
                    if (cmd.size() < 2) break;
                    String path = cmd.get(1).replace('\\', '/');
                    if (!seen.add(path)) break;
                    Optional<String> t = loader.apply(path);
                    if (t.isPresent()) run(t.get(), loader, seen, depth + 1);
                    else LOG.warn("texture cfg not found: {}", path);
                }
                default -> {}
            }
        }
    }

    private void texture(List<String> cmd) {
        if (cmd.size() < 3) return;
        String type = cmd.get(1), name = cmd.get(2).replace('\\', '/');
        boolean material = MATERIALS.contains(type);
        int tnum = SLOT_TEX_TYPES.contains(type) ? (type.equals("c") ? 0 : 1) : material ? 0 : parseInt(type);
        if (tnum == 0 && !material && slots.size() < 0x10000) slots.add(name);
        // secondary textures (normal/spec/...) never change the diffuse name
    }

    private static int parseInt(String s) {
        try {
            return Integer.parseInt(s.trim());
        } catch (NumberFormatException e) {
            return 0; // atoi semantics
        }
    }

    /** Splits cubescript into commands (newline / ';'), handling "strings", [blocks] and // comments. */
    static List<List<String>> parse(String text) {
        List<List<String>> out = new ArrayList<>();
        List<String> cur = new ArrayList<>();
        int i = 0, n = text.length();
        while (i < n) {
            char c = text.charAt(i);
            if (c == '\n' || c == ';' || c == '\r') {
                if (!cur.isEmpty()) out.add(cur);
                cur = new ArrayList<>();
                i++;
            } else if (c == ' ' || c == '\t') {
                i++;
            } else if (c == '/' && i + 1 < n && text.charAt(i + 1) == '/') {
                while (i < n && text.charAt(i) != '\n') i++;
            } else if (c == '"') {
                StringBuilder sb = new StringBuilder();
                i++;
                while (i < n && text.charAt(i) != '"' && text.charAt(i) != '\n') {
                    if (text.charAt(i) == '^' && i + 1 < n) i++;
                    sb.append(text.charAt(i++));
                }
                i++;
                cur.add(sb.toString());
            } else if (c == '[' || c == '(') {
                char open = c, close = c == '[' ? ']' : ')';
                int level = 0, start = i;
                while (i < n) {
                    char d = text.charAt(i);
                    if (d == open) level++;
                    else if (d == close && --level == 0) { i++; break; }
                    i++;
                }
                cur.add(text.substring(start, Math.min(i, n)));
            } else {
                int start = i;
                while (i < n && " \t\r\n;\"".indexOf(text.charAt(i)) < 0
                        && !(text.charAt(i) == '/' && i + 1 < n && text.charAt(i + 1) == '/')) i++;
                cur.add(text.substring(start, i));
            }
        }
        if (!cur.isEmpty()) out.add(cur);
        return out;
    }
}
