package dev.viasauerbraten.map;

import net.minestom.server.instance.block.Block;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

class AsciiDumpScratchTest {
    @Test
    @EnabledIfEnvironmentVariable(named = "DUMP", matches = ".+")
    void dump() throws Exception {
        LoadedMap m = new MapRepository(java.nio.file.Path.of("build/tmpcache-offline"), MapRepository.DEFAULT_SVN, false).load("venice");
        String[] a = System.getenv("DUMP").split(",");
        String axis = a[0]; int fixed = Integer.parseInt(a[1]), from = Integer.parseInt(a[2]), to = Integer.parseInt(a[3]), y0 = Integer.parseInt(a[4]), y1 = Integer.parseInt(a[5]);
        BlockGrid g = m.blocks();
        if (axis.equals("y")) {
            // top-down: fixed unused; from..to = x range, y0..y1 = z range, env DUMPY = levels
            for (String ys : System.getenv("DUMPY").split(":")) {
                int yy = Integer.parseInt(ys);
                System.out.println("ROW level " + yy);
                for (int z = y0; z <= y1; z++) {
                    StringBuilder sb = new StringBuilder(String.format("%3d ", z));
                    for (int x = from; x <= to; x++) sb.append(ch(g.get(x, yy, z)));
                    System.out.println("ROW " + sb);
                }
            }
            return;
        }
        for (int y = y1; y >= y0; y--) {
            StringBuilder sb = new StringBuilder(String.format("%3d ", y));
            for (int t = from; t <= to; t++) {
                Block b = axis.equals("z") ? g.get(t, y, fixed) : g.get(fixed, y, t);
                sb.append(ch(b));
            }
            System.out.println("ROW " + sb);
        }
    }
    static char ch(Block b) {
        if (b.air()) return '.';
        if (b.compare(Block.WATER)) return '~';
        if (b.compare(Block.BARRIER)) return 'B';
        if (b.compare(Block.LIGHT)) return '*';
        String t = b.getProperty("type");
        if (b.key().value().endsWith("_slab")) return "top".equals(t) ? '^' : '_';
        return '#';
    }
}
