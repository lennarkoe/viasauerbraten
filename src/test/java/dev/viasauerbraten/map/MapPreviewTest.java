package dev.viasauerbraten.map;

import net.minestom.server.instance.block.Block;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.*;

/** Loads venice, prints stats and renders previews into build/map-preview/. */
class MapPreviewTest {
    static LoadedMap map;
    static final Path OUT = Path.of("build/map-preview");
    static final int PX = 4;

    /** Static fields outlive the class in the shared test JVM: release the map for the next test class. */
    @AfterAll
    static void release() {
        map = null;
    }

    @BeforeAll
    static void load() throws Exception {
        MapRepository repo = new MapRepository(Path.of("build/tmpcache-offline"), MapRepository.DEFAULT_SVN, false);
        map = repo.load("venice");
        Files.createDirectories(OUT);
    }

    @Test
    void stats() {
        SauerMap s = map.sauer();
        System.out.println(s.summary());
        System.out.println("title: " + s.title());
        System.out.println("entities: " + map.entities().countByType());
        System.out.println("items: " + map.entities().items().size());
        BlockGrid g = map.blocks();
        System.out.println("grid " + g.sizeX() + "x" + g.sizeY() + "x" + g.sizeZ() + " non-air=" + g.nonAirCount());
        Map<String, Integer> counts = new TreeMap<>();
        g.counts().forEach((b, c) -> counts.merge(b.state(), c, Integer::sum));
        counts.entrySet().stream().sorted(Map.Entry.<String, Integer>comparingByValue().reversed())
                .forEach(e -> System.out.println("  " + e.getValue() + " " + e.getKey()));
        map.textureDecisions().forEach((k, v) -> System.out.println("DEC " + k + " -> " + v.block() + " (" + v.reason() + ")"));
        System.out.println("death cells: " + map.deathBlocksMc().size());
        System.out.printf("crc %08x%n", map.crc());
        assertEquals(128, g.sizeX());
        assertEquals(319, map.entities().all().size());
        // entity indices stay identical to the file order
        for (int i = 0; i < map.entities().all().size(); i++) assertEquals(i, map.entities().get(i).index());
    }

    @Test
    void spawnsAndItemsHaveHeadroom() {
        List<String> bad = new ArrayList<>();
        int checked = 0;
        for (MapEntities.Ent e : map.entities().all()) {
            if (!(e.type() == MapEntities.Type.PLAYERSTART || e.type().isItem() || e.type() == MapEntities.Type.TELEDEST
                    || e.type() == MapEntities.Type.FLAG)) continue;
            checked++;
            var p = map.spawnAt(e);
            int x = (int) Math.floor(p.x()), y = (int) Math.floor(p.y()), z = (int) Math.floor(p.z());
            double fy = p.y();
            int head = (int) Math.floor(fy + 1.79);
            int fyb = (int) Math.floor(fy + 0.01);
            boolean ok = map.collisionTop(x, fyb, z) <= fy - fyb + 0.01;
            ok &= !map.blocksPlayer(x, head, z);
            double drop = e.mcPos().y() - fy;
            System.out.printf("%-12s #%3d sauer(%.0f,%.0f,%.0f) mc feet (%.1f,%.1f,%.1f) drop %.2f %s%n", e.type(), e.index(),
                    e.sauerPos().x(), e.sauerPos().y(), e.sauerPos().z(), p.x(), p.y(), p.z(), drop, ok ? "" : "BLOCKED");
            boolean overWater = false;
            for (int yy = (int) Math.floor(fy); yy <= (int) Math.floor(e.mcPos().y()); yy++) overWater |= map.blocks().get(x, yy, z).compare(Block.WATER);
            if (!ok || (Math.abs(drop) > 3 && !overWater)) bad.add(e.type() + "#" + e.index() + " drop=" + drop);
        }
        System.out.println("checked " + checked + ", problems: " + bad);
        assertTrue(bad.size() <= checked / 20, "too many blocked/odd spawn points: " + bad);
    }

    private boolean isBottomSlabAt(int x, int y, int z) {
        Block b = map.blocks().get(x, y, z);
        return "bottom".equals(b.getProperty("type"));
    }

    /**
     * Flood fill over standing positions (half-block resolution, 2 blocks clearance) from the first
     * playerstart; reports which spawn points / items are reachable with a given max step-up.
     */
    int lastReach, lastTotal;

    @Test
    void reachability() {
        for (int maxUpHalf : new int[]{2, 3, 10, 11, 12}) {
            Reach r = new Reach(map, maxUpHalf);
            List<MapEntities.Ent> starts = map.entities().playerStarts();
            r.flood(map.spawnAt(starts.getFirst()));
            int reach = 0, total = 0;
            List<String> missing = new ArrayList<>();
            for (MapEntities.Ent e : map.entities().all()) {
                if (!(e.type() == MapEntities.Type.PLAYERSTART || e.type().isItem() || e.type() == MapEntities.Type.BASE)) continue;
                total++;
                if (r.reachedNear(map.spawnAt(e))) reach++;
                else missing.add(e.type() + "#" + e.index());
            }
            if (maxUpHalf == 2) renderReach(r, missing);
            System.out.printf("reachability (max step up %.1f blocks): %d/%d reachable, %d standing cells; missing %s%n",
                    maxUpHalf / 2.0, reach, total, r.visitedCount(), missing);
            lastReach = reach;
            lastTotal = total;
        }
    }

    private void renderReach(Reach r, List<String> missing) {
        BlockGrid g = map.blocks();
        int n = g.sizeX();
        BufferedImage img = new BufferedImage(n * PX, n * PX, BufferedImage.TYPE_INT_RGB);
        for (int z = 0; z < n; z++)
            for (int x = 0; x < n; x++) {
                int best = -1;
                for (int h = 0; h < 2 * g.sizeY(); h++) if (r.visited.get(r.i(x, h, z))) best = h;
                int top = topVisible(g, x, z);
                int c = best >= 0 ? shade(0x30c030, 0.5 + best / 256.0) : shade(color(top < 0 ? Block.AIR : g.get(x, top, z)), 0.5);
                fill(img, x, z, c);
            }
        Graphics2D gr = img.createGraphics();
        for (MapEntities.Ent e : map.entities().all()) {
            if (!(e.type() == MapEntities.Type.PLAYERSTART || e.type().isItem() || e.type() == MapEntities.Type.BASE)) continue;
            boolean miss = missing.contains(e.type() + "#" + e.index());
            int x = (int) (e.mcPos().x() * PX), z = (int) (e.mcPos().z() * PX);
            gr.setColor(miss ? Color.RED : Color.YELLOW);
            gr.fillOval(x - 3, z - 3, 7, 7);
            if (miss) {
                var sp = map.spawnAt(e);
                System.out.printf("  missing %s#%d mc (%.1f,%.1f,%.1f) entity y %.1f%n", e.type(), e.index(), sp.x(), sp.y(), sp.z(), e.mcPos().y());
            }
        }
        gr.dispose();
        try {
            ImageIO.write(img, "png", OUT.resolve("venice-reach.png").toFile());
        } catch (java.io.IOException ex) {
            throw new RuntimeException(ex);
        }
    }

    // ------------------------------------------------------------------ rendering

    int color(Block b) {
        if (b.air()) return 0x000000;
        if (b.compare(Block.WATER)) return 0x2a5fc4;
        if (b.compare(Block.LAVA)) return 0xff6a00;
        if (b.compare(Block.BARRIER)) return 0xff00ff;
        if (b.compare(Block.GLASS)) return 0xa0e8ff;
        if (b.compare(Block.LIGHT)) return 0xffff00;
        int c = map.blockMapper().paletteColor(b.key().value());
        if (c < 0) {
            String n = b.key().value().replace("_slab", "").replace("brick", "bricks").replace("bricks_", "bricks");
            c = map.blockMapper().paletteColor(n);
            if (c < 0) c = map.blockMapper().paletteColor(n + "_planks");
            if (c < 0) c = map.blockMapper().paletteColor(n.replace("_slab", "") + "s");
        }
        return c < 0 ? 0x999999 : c;
    }

    static int shade(int c, double f) {
        int r = (int) Math.min(255, ((c >> 16) & 0xFF) * f), g = (int) Math.min(255, ((c >> 8) & 0xFF) * f),
                b = (int) Math.min(255, (c & 0xFF) * f);
        return r << 16 | g << 8 | b;
    }

    @Test
    void renderTopDown() throws Exception {
        BlockGrid g = map.blocks();
        int n = g.sizeX();
        BufferedImage img = new BufferedImage(n * PX, n * PX, BufferedImage.TYPE_INT_RGB);
        BufferedImage height = new BufferedImage(n * PX, n * PX, BufferedImage.TYPE_INT_RGB);
        int maxTop = 0;
        for (int z = 0; z < n; z++) for (int x = 0; x < n; x++) maxTop = Math.max(maxTop, topVisible(g, x, z));
        for (int z = 0; z < n; z++)
            for (int x = 0; x < n; x++) {
                int y = topVisible(g, x, z);
                int c = y < 0 ? 0 : color(g.get(x, y, z));
                double f = 0.45 + 0.75 * (y / (double) Math.max(1, maxTop));
                fill(img, x, z, shade(c, f));
                int h = y < 0 ? 0 : (int) (255.0 * y / Math.max(1, maxTop));
                fill(height, x, z, (h << 16) | (h << 8) | h);
            }
        markEntities(img);
        ImageIO.write(img, "png", OUT.resolve("venice-top.png").toFile());
        ImageIO.write(height, "png", OUT.resolve("venice-height.png").toFile());
    }

    /** Top block ignoring barriers and light blocks (they are invisible). */
    private static int topVisible(BlockGrid g, int x, int z) {
        for (int y = g.sizeY() - 1; y >= 0; y--) {
            Block b = g.get(x, y, z);
            if (!b.air() && !b.compare(Block.BARRIER) && !b.compare(Block.LIGHT)) return y;
        }
        return -1;
    }

    @Test
    void renderSlices() throws Exception {
        BlockGrid g = map.blocks();
        TreeSet<Integer> levels = new TreeSet<>();
        for (MapEntities.Ent e : map.entities().playerStarts()) levels.add((int) Math.floor(map.spawnAt(e).y()));
        for (MapEntities.Ent e : map.entities().items()) levels.add((int) Math.floor(map.spawnAt(e).y()));
        System.out.println("slice levels (feet y): " + levels);
        // collapse near-identical levels to at most ~6 images
        List<Integer> chosen = new ArrayList<>();
        for (int y : levels) if (chosen.isEmpty() || y - chosen.getLast() >= 2) chosen.add(y);
        for (int y : chosen) renderSlice(g, y);
    }

    @Test
    void renderSideViews() throws Exception {
        BlockGrid g = map.blocks();
        int n = g.sizeX();
        StringBuilder hist = new StringBuilder("barrier per y:");
        for (int y = 0; y < g.sizeY(); y++) {
            int c = 0;
            for (int z = 0; z < n; z++) for (int x = 0; x < n; x++) if (g.get(x, y, z).compare(Block.BARRIER)) c++;
            if (c > 0) hist.append(' ').append(y).append('=').append(c);
        }
        System.out.println(hist);
        for (int z : new int[]{n / 4, n / 2, 3 * n / 4}) {
            BufferedImage img = new BufferedImage(n * PX, g.sizeY() * PX, BufferedImage.TYPE_INT_RGB);
            for (int y = 0; y < g.sizeY(); y++)
                for (int x = 0; x < n; x++) fill(img, x, g.sizeY() - 1 - y, color(g.get(x, y, z)));
            ImageIO.write(img, "png", OUT.resolve("venice-side-z" + z + ".png").toFile());
        }
    }

    /** Walkability slice: white = 2 blocks of air at feet level y, colours = blocking block at feet/head. */
    private void renderSlice(BlockGrid g, int y) throws Exception {
        int n = g.sizeX();
        BufferedImage img = new BufferedImage(n * PX, n * PX, BufferedImage.TYPE_INT_RGB);
        for (int z = 0; z < n; z++)
            for (int x = 0; x < n; x++) {
                Block feet = g.get(x, y, z), head = g.get(x, y + 1, z), floor = g.get(x, y - 1, z);
                int c;
                boolean feetFree = !map.blocksPlayer(x, y, z) || "bottom".equals(feet.getProperty("type"));
                boolean headFree = !map.blocksPlayer(x, y + 1, z);
                if (feetFree && headFree) {
                    if (feet.compare(Block.WATER) || head.compare(Block.WATER)) c = 0x5b8fff;
                    else if (map.blocksPlayer(x, y - 1, z) || "bottom".equals(feet.getProperty("type"))) c = 0xf4f4f4; // walkable floor
                    else c = 0xc8c8c8; // open but no floor (drop)
                } else {
                    Block blocker = feetFree ? head : feet;
                    c = shade(color(blocker), feetFree ? 0.6 : 0.9);
                    if ("bottom".equals(feet.getProperty("type"))) c = 0xe0d0a0;
                }
                fill(img, x, z, c);
            }
        markEntities(img);
        ImageIO.write(img, "png", OUT.resolve("venice-slice-y" + y + ".png").toFile());
    }

    private void markEntities(BufferedImage img) {
        Graphics2D gr = img.createGraphics();
        for (MapEntities.Ent e : map.entities().all()) {
            Color c;
            switch (e.type()) {
                case PLAYERSTART -> c = Color.GREEN;
                case BASE -> c = Color.RED;
                case LIGHT, SPOTLIGHT, MAPMODEL -> { continue; }
                default -> c = e.type().isItem() ? Color.ORANGE : Color.CYAN;
            }
            int x = (int) (e.mcPos().x() * PX), z = (int) (e.mcPos().z() * PX);
            gr.setColor(Color.BLACK);
            gr.fillOval(x - 4, z - 4, 9, 9);
            gr.setColor(c);
            gr.fillOval(x - 3, z - 3, 7, 7);
        }
        gr.dispose();
    }

    private static void fill(BufferedImage img, int x, int z, int c) {
        for (int dz = 0; dz < PX; dz++) for (int dx = 0; dx < PX; dx++) img.setRGB(x * PX + dx, z * PX + dz, c);
    }

}
