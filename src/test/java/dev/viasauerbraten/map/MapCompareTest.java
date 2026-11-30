package dev.viasauerbraten.map;

import net.minestom.server.instance.block.Block;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Ground truth (exact octree occupancy) vs Minecraft comparison renders, written to
 * build/map-preview/compare/: side elevations at 1 px (x2) per sauer unit and perspective views.
 * Areas can be overridden with env COMPARE_AREAS="name:cx:cy:cz:yawDeg:dist;..." (sauer units).
 */
class MapCompareTest {
    static LoadedMap map;
    static Occupancy occ;
    static final Path OUT = Path.of("build/map-preview/compare");

    /** Static fields outlive the class in the shared test JVM: release the map for the next test class. */
    @AfterAll
    static void release() {
        map = null;
        occ = null;
    }

    @BeforeAll
    static void load() throws Exception {
        map = new MapRepository(Path.of("build/tmpcache-offline"), MapRepository.DEFAULT_SVN, false).load("venice");
        occ = Occupancy.build(map.sauer());
        Files.createDirectories(OUT);
    }

    int color(Block b) {
        if (b.air()) return 0;
        String n = b.key().value();
        if (n.contains("glass")) return 0xa0e8ff;
        if (n.equals("iron_bars")) return 0x707070;
        if (n.equals("ladder")) return 0xb08850;
        if (n.contains("torch") || n.contains("lantern")) return 0xffd040;
        if (n.contains("leaves")) return 0x4f7f34;
        if (n.contains("fern")) return 0x6aa84a;
        int c = map.blockMapper().paletteColor(n);
        if (c >= 0) return c;
        String[] strip = {"_stairs", "_slab", "_wall", "_fence", "_trapdoor"};
        for (String s : strip)
            if (n.endsWith(s)) {
                String base = n.substring(0, n.length() - s.length());
                for (String cand : new String[]{base, base + "s", base + "_planks", base + "_block", "polished_" + base}) {
                    c = map.blockMapper().paletteColor(cand);
                    if (c >= 0) return c;
                }
            }
        if (n.contains("iron")) return 0xc8c8c8;
        return 0x999999;
    }

    record Elev(String name, int axis, boolean reverse, int u0, int u1, int z0, int z1, int d0, int d1) {}

    record View(String name, double[] eye, double[] target, int[] boxMin, int[] boxMax) {}

    /** Perspective view around a centre: camera at yaw (deg, 0 = looking +y) and distance, 35 deg down. */
    static View view(String name, double cx, double cy, double cz, double yawDeg, double dist, double pitchDeg, int radius) {
        double yaw = Math.toRadians(yawDeg), pitch = Math.toRadians(pitchDeg);
        double dx = -Math.sin(yaw), dy = Math.cos(yaw);
        double[] eye = {cx - dx * dist * Math.cos(pitch), cy - dy * dist * Math.cos(pitch), cz + dist * Math.sin(pitch)};
        return new View(name, eye, new double[]{cx, cy, cz},
                new int[]{(int) cx - radius, (int) cy - radius, Math.max(0, (int) cz - 96)},
                new int[]{(int) cx + radius, (int) cy + radius, (int) cz + 160});
    }

    static List<View> views() {
        String env = System.getenv("COMPARE_AREAS");
        List<View> l = new ArrayList<>();
        if (env != null && !env.isBlank()) {
            for (String a : env.split(";")) {
                String[] p = a.split(":");
                l.add(view(p[0], Double.parseDouble(p[1]), Double.parseDouble(p[2]), Double.parseDouble(p[3]), Double.parseDouble(p[4]),
                        Double.parseDouble(p[5]), p.length > 6 ? Double.parseDouble(p[6]) : 30, p.length > 7 ? Integer.parseInt(p[7]) : 120));
            }
            return l;
        }
        l.add(view("bridge-west", 320, 440, 500, 0, 150, 25, 120));
        l.add(view("harbour-boats", 528, 150, 500, 0, 160, 30, 140));
        l.add(view("pier-facade", 720, 600, 530, 270, 200, 15, 160));
        l.add(view("courtyard", 560, 384, 530, 45, 170, 30, 140));
        l.add(view("roof-terrace", 190, 762, 600, 180, 60, 20, 120));
        l.add(view("jetty", 564, 596, 500, 300, 120, 35, 120));
        l.add(view("window", 258, 626, 600, 180, 70, 25, 120));
        l.add(view("square", 448, 536, 520, 0, 170, 30, 140));
        return l;
    }

    static List<Elev> elevations() {
        String env = System.getenv("COMPARE_ELEVS");
        List<Elev> l = new ArrayList<>();
        if (env != null && !env.isBlank()) {
            for (String a : env.split(";")) {
                String[] p = a.split(":");
                l.add(new Elev(p[0], Integer.parseInt(p[1]), Boolean.parseBoolean(p[2]), Integer.parseInt(p[3]), Integer.parseInt(p[4]),
                        Integer.parseInt(p[5]), Integer.parseInt(p[6]), Integer.parseInt(p[7]), Integer.parseInt(p[8])));
            }
            return l;
        }
        l.add(new Elev("bridge-along", 1, false, 240, 400, 440, 600, 420, 460));
        l.add(new Elev("bridge-across", 0, false, 380, 500, 470, 560, 300, 340));
        l.add(new Elev("facade-windows", 0, false, 520, 680, 490, 600, 740, 800));
        l.add(new Elev("canal-edge", 0, false, 760, 880, 440, 530, 684, 700));
        l.add(new Elev("jetty-water", 1, false, 500, 640, 456, 530, 590, 600));
        l.add(new Elev("window", 1, true, 200, 320, 580, 660, 560, 626));
        l.add(new Elev("open-stairs", 0, false, 520, 640, 490, 580, 60, 100));
        return l;
    }

    @Test
    void renderComparisons() throws Exception {
        StringBuilder hist = new StringBuilder("water blocks per y:");
        BlockGrid g = map.blocks();
        for (int y = 0; y < g.sizeY(); y++) {
            int c = 0;
            for (int z = 0; z < g.sizeZ(); z++) for (int x = 0; x < g.sizeX(); x++) if (g.get(x, y, z).compare(Block.WATER)) c++;
            if (c > 0) hist.append(' ').append(y).append('=').append(c);
        }
        System.out.println(hist);
        StringBuilder wl = new StringBuilder("waterlogged samples (mc x,y,z block):");
        int cnt = 0;
        for (int y = 0; y < g.sizeY(); y++)
            for (int z = 0; z < g.sizeZ(); z++)
                for (int x = 0; x < g.sizeX(); x++)
                    if ("true".equals(g.get(x, y, z).getProperty("waterlogged")) && (cnt++ % 25) == 0)
                        wl.append(String.format(" (%d,%d,%d %s)", x, y, z, g.get(x, y, z).key().value()));
        System.out.println(wl);
        UnitRender.Source truth = UnitRender.truth(map, occ, this::color);
        UnitRender.Source mc = UnitRender.mc(map.blocks(), this::color);
        for (Elev e : elevations()) {
            BufferedImage a = UnitRender.elevation(truth, e.axis, e.reverse, e.u0, e.u1, e.z0, e.z1, e.d0, e.d1, 3);
            BufferedImage b = UnitRender.elevation(mc, e.axis, e.reverse, e.u0, e.u1, e.z0, e.z1, e.d0, e.d1, 3);
            ImageIO.write(UnitRender.sideBySide("elev " + e.name + " axis " + e.axis + " depth " + e.d0 + ".." + e.d1, "sauer (exact)", a,
                    "minecraft", b), "png", OUT.resolve("elev-" + e.name + ".png").toFile());
        }
        String probe = System.getenv("PROBE");
        if (probe != null) {
            String[] p = probe.split(",");
            View v = views().getFirst();
            int[] hit = UnitRender.probe(mc, v.eye, v.target, 70, 480, 360, Integer.parseInt(p[0]), Integer.parseInt(p[1]));
            if (hit != null) {
                Block b = map.blocks().get(hit[0] >> 3, hit[2] >> 3, hit[1] >> 3);
                int vs = map.voxels().vslot(hit[0] >> 3, hit[1] >> 3, hit[2] >> 3);
                System.out.println("PROBE unit " + java.util.Arrays.toString(hit) + " cell " + (hit[0] >> 3) + "," + (hit[1] >> 3) + "," + (hit[2] >> 3)
                        + " block " + b.state() + " tex " + (vs >= 0 ? map.textureSlots().textureOf(vs) + " -> " + map.blockMapper().decide(map.textureSlots().textureOf(vs)).block() : "-"));
            }
        }
        for (View v : views()) {
            BufferedImage a = UnitRender.perspective(truth, v.eye, v.target, 70, 480, 360, v.boxMin, v.boxMax);
            BufferedImage b = UnitRender.perspective(mc, v.eye, v.target, 70, 480, 360, v.boxMin, v.boxMax);
            ImageIO.write(UnitRender.sideBySide("view " + v.name, "sauer (exact)", a, "minecraft", b), "png",
                    OUT.resolve("view-" + v.name + ".png").toFile());
        }
    }
}
