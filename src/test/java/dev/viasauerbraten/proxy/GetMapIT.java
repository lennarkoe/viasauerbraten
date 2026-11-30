package dev.viasauerbraten.proxy;

import dev.viasauerbraten.sauer.SauerClient;
import dev.viasauerbraten.sauer.SauerListener;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.nio.file.Files;
import java.nio.file.Path;

/** Lead's probe: can we download the map the server runs (N_GETMAP)? Run with -Dlive=true. */
@EnabledIfSystemProperty(named = "live", matches = "true")
class GetMapIT {
    @Test
    void getMap() throws Exception {
        final SauerClient[] c = new SauerClient[1];
        c[0] = new SauerClient(new SauerListener() {
            @Override public void welcome() { System.out.println("welcome"); }
            @Override public void mapChange(String map, int mode, boolean hasItems) {
                System.out.println("mapchange " + map + " " + mode);
                
            }
            @Override public void spectator(int cn, boolean on) { System.out.println("spectator " + cn + " " + on); }
            @Override public void servMsg(String text) { System.out.println("servmsg " + text); }
            @Override public void sendMap(byte[] data) {
                System.out.println("SENDMAP " + data.length + " bytes");
                try { Files.write(Path.of("build/server-map.ogz"), data); } catch (Exception e) { throw new RuntimeException(e); }
            }
        });
        c[0].setMapDataProvider(n -> (int) Long.parseLong(System.getProperty("crc", "0")));
        c[0].connect("79.218.95.166", 37010, "mcproxy-probe", "good", 0);
        Thread.sleep(8000);
        c[0].disconnect();
        Thread.sleep(500);
    }
}
