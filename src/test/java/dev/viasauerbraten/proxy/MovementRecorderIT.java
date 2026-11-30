package dev.viasauerbraten.proxy;

import dev.viasauerbraten.sauer.PlayerPosition;
import dev.viasauerbraten.sauer.SauerClient;
import dev.viasauerbraten.sauer.SauerListener;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Records how real players/bots move on the live server (as spectator) and prints speed/jump statistics
 * used to calibrate the Minecraft physics. Run: ./gradlew test -Dlive=true --tests '*MovementRecorderIT*'
 * Raw samples go to build/movement-recording.csv. Duration: -Drecord.seconds (default 60).
 */
@EnabledIfSystemProperty(named = "live", matches = "true")
class MovementRecorderIT {
    record S(long t, PlayerPosition p) {}

    @Test
    void record() throws Exception {
        Map<Integer, List<S>> tracks = Collections.synchronizedMap(new HashMap<>());
        Map<Integer, String> names = new HashMap<>();
        long t0 = System.nanoTime();
        SauerClient[] c = new SauerClient[1];
        c[0] = new SauerClient(new SauerListener() {
            @Override public void welcome() { c[0].spectator(c[0].clientNum(), true); }
            @Override public void initClient(int cn, String name, String team, int model, boolean isNew) { names.put(cn, name); }
            @Override public void initAi(int cn, int owner, int aiType, int skill, int model, String name, String team) { names.put(cn, name + "[bot]"); }
            @Override public void position(PlayerPosition p) {
                tracks.computeIfAbsent(p.clientNum(), k -> Collections.synchronizedList(new ArrayList<>()))
                        .add(new S((System.nanoTime() - t0) / 1_000_000, p));
            }
        });
        c[0].connect("79.218.95.166", 37010, "mcproxy-rec", "good", 0);
        Thread.sleep(Long.getLong("record.seconds", 60) * 1000);
        c[0].disconnect();

        // physics.cpp moveplayer: water is looked up at o.z + (3*aboveeye - eyeheight)/4
        dev.viasauerbraten.map.LoadedMap map = new dev.viasauerbraten.map.MapRepository().load("venice");
        try (PrintWriter w = new PrintWriter(Files.newBufferedWriter(Path.of("build/movement-recording.csv")))) {
            w.println("cn,name,t_ms,x,y,z,velx,vely,velz,fallz,phys,move,strafe,inwater,pitch");
            tracks.forEach((cn, l) -> { for (S s : l) {
                int mat = map.materialAtSauer(s.p.x(), s.p.y(), s.p.z() + (3 * 1.0 - 14.0) / 4);
                boolean water = (mat & dev.viasauerbraten.map.Mat.VOLUME) == dev.viasauerbraten.map.Mat.WATER;
                w.printf("%d,%s,%d,%.2f,%.2f,%.2f,%.1f,%.1f,%.1f,%.1f,%d,%d,%d,%d,%.0f%n", cn, names.getOrDefault(cn, "?"), s.t,
                    s.p.x(), s.p.y(), s.p.z(), s.p.velX(), s.p.velY(), s.p.velZ(), s.p.fallZ(), s.p.physState(), s.p.move(), s.p.strafe(), water ? 1 : 0, s.p.pitch()); } });
        }

        List<Double> groundSpeeds = new ArrayList<>(), airSpeeds = new ArrayList<>(), apexes = new ArrayList<>(), upVel = new ArrayList<>();
        for (Map.Entry<Integer, List<S>> e : tracks.entrySet()) {
            List<S> l = e.getValue();
            Double takeoffZ = null; double maxZ = 0; boolean airborne = false;
            for (int i = 1; i < l.size(); i++) {
                S a = l.get(i - 1), b = l.get(i);
                double dt = (b.t - a.t) / 1000.0;
                if (dt <= 0.005 || dt > 0.2) { airborne = false; continue; }
                double dx = b.p.x() - a.p.x(), dy = b.p.y() - a.p.y();
                double hs = Math.hypot(dx, dy) / dt;
                if (hs > 1000) { airborne = false; continue; } // teleport / respawn
                boolean floor = b.p.physState() == 4 || b.p.physState() == 3 || b.p.physState() == 5 || b.p.physState() == 6;
                if (floor && (b.p.move() != 0 || b.p.strafe() != 0)) groundSpeeds.add(hs);
                if (!floor) airSpeeds.add(hs);
                // jump detection: floor -> air with upward motion; apex = max z - takeoff z until landing
                if (!airborne && !floor && b.p.z() > a.p.z()) { airborne = true; takeoffZ = (double) a.p.z(); maxZ = b.p.z(); upVel.add((b.p.z() - a.p.z()) / dt); }
                else if (airborne && !floor) maxZ = Math.max(maxZ, b.p.z());
                else if (airborne && floor) {
                    double apex = maxZ - takeoffZ;
                    if (apex > 2 && Math.abs(b.p.z() - takeoffZ) < 6) apexes.add(apex); // landed ~same height = clean jump
                    airborne = false;
                }
            }
        }
        System.out.println("players: " + names + " samples: " + tracks.values().stream().mapToInt(List::size).sum());
        stats("ground speed while moving (u/s)", groundSpeeds);
        stats("air speed (u/s)", airSpeeds);
        stats("jump apex, same-level landings (units)", apexes);
        stats("initial upward speed (u/s)", upVel);
    }

    private static void stats(String what, List<Double> v) {
        if (v.isEmpty()) { System.out.println(what + ": no data"); return; }
        List<Double> s = new ArrayList<>(v);
        Collections.sort(s);
        System.out.printf("%s: n=%d p10=%.1f p25=%.1f median=%.1f p75=%.1f p90=%.1f max=%.1f%n", what, s.size(),
                s.get(s.size() / 10), s.get(s.size() / 4), s.get(s.size() / 2), s.get(s.size() * 3 / 4), s.get(s.size() * 9 / 10), s.get(s.size() - 1));
    }
}
