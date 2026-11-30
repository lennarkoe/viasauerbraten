package dev.viasauerbraten.map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.io.ByteArrayInputStream;
import java.util.Map;
import java.util.TreeMap;

class OccupancyScratchTest {
    @Test
    @EnabledIfEnvironmentVariable(named = "ANALYZE", matches = ".+")
    void analyze() throws Exception {
        byte[] ogz = OccupancyScratchTest.class.getClassLoader().getResourceAsStream("maps/venice.ogz").readAllBytes();
        SauerMap map = OgzLoader.load(new ByteArrayInputStream(ogz));
        long t = System.nanoTime();
        Occupancy o = Occupancy.build(map);
        System.out.println("occupancy ms " + (System.nanoTime() - t) / 1_000_000);
        int mixed = 0, full = 0, extr = 0, layered = 0, waterCells = 0, waterMixed = 0;
        Map<String, Integer> pat = new TreeMap<>();
        for (int i = 0; i < o.solid.length; i++) {
            long[] m = o.solid[i];
            if (o.water[i] != null) { waterCells++; if (m != null) waterMixed++; }
            if (m == null) continue;
            if (m == Occupancy.FULL) { full++; continue; }
            mixed++;
            boolean ex = true;
            for (int z = 1; z < 8; z++) if (m[z] != m[0]) ex = false;
            boolean lay = true;
            for (int z = 0; z < 8; z++) if (m[z] != 0 && m[z] != -1L) lay = false;
            if (ex) { extr++; pat.merge("X " + foot(m[0]), 1, Integer::sum); }
            else if (lay) {
                layered++;
                StringBuilder sb = new StringBuilder("L ");
                for (int z = 0; z < 8; z++) sb.append(m[z] == 0 ? '.' : '#');
                pat.merge(sb.toString(), 1, Integer::sum);
            }
        }
        System.out.printf("full %d mixed %d extrusions %d layered %d other %d water %d waterMixed %d%n", full, mixed, extr, layered,
                mixed - extr - layered, waterCells, waterMixed);
        // half-wall neighbour analysis
        Map<String, Integer> nb = new TreeMap<>();
        int n = o.n;
        for (int cz = 0; cz < n; cz++) for (int cy = 0; cy < n; cy++) for (int cx = 0; cx < n; cx++) {
            long[] m = o.solid[o.idx(cx, cy, cz)];
            if (m == null || m == Occupancy.FULL) continue;
            boolean ex = true;
            for (int z = 1; z < 8; z++) if (m[z] != m[0]) ex = false;
            if (!ex) continue;
            String f = foot(m[0]);
            int dx = 0, dy = 0;
            if (f.equals("rect x0..4 y0..8")) dx = 1; else if (f.equals("rect x4..8 y0..8")) dx = -1;
            else if (f.equals("rect x0..8 y0..4")) dy = 1; else if (f.equals("rect x0..8 y4..8")) dy = -1;
            else continue;
            // solid half is towards -dx (x0..4 -> solid on low side). Neighbour on solid side:
            long[] a = o.solidAt(cx - dx, cy - dy, cz), b = o.solidAt(cx + dx, cy + dy, cz);
            nb.merge("solidside=" + kind(a) + " openside=" + kind(b), 1, Integer::sum);
        }
        nb.forEach((k, v) -> System.out.println("NB " + v + " " + k));
        pat.entrySet().stream().sorted(Map.Entry.<String, Integer>comparingByValue().reversed()).limit(60)
                .forEach(e -> System.out.println(e.getValue() + " " + e.getKey()));
    }

    static String kind(long[] m) {
        if (m == null) return "empty";
        if (m == Occupancy.FULL) return "full";
        boolean ex = true;
        for (int z = 1; z < 8; z++) if (m[z] != m[0]) ex = false;
        return ex ? foot(m[0]) : "mixed" + Occupancy.count(m);
    }

    /** footprint description: bounding rows/cols */
    static String foot(long f) {
        int minx = 8, maxx = -1, miny = 8, maxy = -1, cnt = Long.bitCount(f);
        for (int y = 0; y < 8; y++) for (int x = 0; x < 8; x++) if ((f >>> (y * 8 + x) & 1) != 0) {
            minx = Math.min(minx, x); maxx = Math.max(maxx, x); miny = Math.min(miny, y); maxy = Math.max(maxy, y);
        }
        boolean rect = cnt == (maxx - minx + 1) * (maxy - miny + 1);
        return (rect ? "rect" : "poly") + " x" + minx + ".." + (maxx + 1) + " y" + miny + ".." + (maxy + 1) + (rect ? "" : " n=" + cnt);
    }

    /** DUMPCELL="sx,sy,sz[;...]" (sauer units): occupancy layers, texture, class and resulting block of the cell. */
    @Test
    @EnabledIfEnvironmentVariable(named = "DUMPCELL", matches = ".+")
    void dumpCell() throws Exception {
        LoadedMap lm = new MapRepository(java.nio.file.Path.of("build/tmpcache-offline"), MapRepository.DEFAULT_SVN, false).load("venice");
        Occupancy o = Occupancy.build(lm.sauer());
        for (String spec : System.getenv("DUMPCELL").split(";")) {
            String[] p = spec.split(",");
            int cx = Integer.parseInt(p[0].trim()) / 8, cy = Integer.parseInt(p[1].trim()) / 8, cz = Integer.parseInt(p[2].trim()) / 8;
            int idx = o.idx(cx, cy, cz);
            int vs = lm.voxels().vslot(cx, cy, cz);
            String tex = vs >= 0 ? lm.textureSlots().textureOf(vs) : "-";
            System.out.println("CELL " + cx + "," + cy + "," + cz + " solid=" + Occupancy.count(o.solid[idx]) + " water=" + Occupancy.count(o.water[idx])
                    + " tex=" + tex + " -> " + (vs >= 0 ? lm.blockMapper().decide(tex).block() : "-")
                    + " | mc " + lm.blocks().get(cx, cz, cy).state());
            for (int z = 7; z >= 0; z--) {
                StringBuilder sb = new StringBuilder("  z" + z + " ");
                for (int y = 0; y < 8; y++) {
                    for (int x = 0; x < 8; x++) sb.append(Occupancy.get(o.solid[idx], x, y, z) ? '#' : Occupancy.get(o.water[idx], x, y, z) ? '~' : '.');
                    sb.append(' ');
                }
                System.out.println(sb);
            }
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "MMODELS", matches = ".+")
    void mapmodels() throws Exception {
        LoadedMap lm = new MapRepository(java.nio.file.Path.of("build/tmpcache-offline"), MapRepository.DEFAULT_SVN, false).load("venice");
        for (MapEntities.Ent e : lm.entities().mapmodels())
            System.out.printf("MM idx=%d model=%d yaw=%d sauer=(%.0f,%.0f,%.0f) attrs=%d,%d,%d,%d%n", e.index(), e.mapmodelIndex(), e.attr1(),
                    e.sauerPos().x(), e.sauerPos().y(), e.sauerPos().z(), e.attr1(), e.attr2(), e.attr3(), e.attr4());
    }
}
