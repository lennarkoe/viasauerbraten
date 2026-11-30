package dev.viasauerbraten.bridge.movement;

import dev.viasauerbraten.Config;
import dev.viasauerbraten.Coords;
import dev.viasauerbraten.proxy.ProxyServer;
import dev.viasauerbraten.sauer.Game;
import dev.viasauerbraten.sauer.PlayerPosition;
import dev.viasauerbraten.sauer.SauerClient;
import dev.viasauerbraten.sauer.SauerListener;
import net.minestom.server.MinecraftServer;
import net.minestom.server.coordinate.Pos;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.net.ServerSocket;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * End-to-end: real proxy (in-process) + headless MC client + a second sauer client as spectating observer
 * on the live backend. Checks that the proxied player's N_POS as seen by the observer matches the MC
 * movement, and that remote players are spawned as mannequins for the MC client.
 * Run with {@code ./gradlew test -Dlive=true --tests '*MovementLiveIT*'}.
 */
@EnabledIfSystemProperty(named = "live", matches = "true")
class MovementLiveIT {
    private static final String HOST = System.getProperty("live.host", "79.218.95.166");
    private static final int PORT = Integer.getInteger("live.port", 37010);

    record Sample(long t, double x, double y, double z) {}

    @Test
    void positionsReachOtherClientsAndRemotesGetEntities() throws Exception {
        int mcPort;
        try (ServerSocket s = new ServerSocket(0)) { mcPort = s.getLocalPort(); }
        // map dimensions are registered lazily after server start (see report: production needs this too)
        System.setProperty("minestom.registry.unsafe-ops", "true");
        Config cfg = new Config("127.0.0.1", mcPort, HOST, PORT, "test", 4, "0", "", "", "");
        new ProxyServer(cfg).start();

        // ---- observer
        Map<Integer, List<PlayerPosition>> seen = new ConcurrentHashMap<>();
        CountDownLatch obsWelcome = new CountDownLatch(1);
        SauerClient[] obs = new SauerClient[1];
        obs[0] = new SauerClient(new SauerListener() {
            @Override public void welcome() { obs[0].spectator(obs[0].clientNum(), true); obsWelcome.countDown(); }
            @Override public void position(PlayerPosition p) { seen.computeIfAbsent(p.clientNum(), k -> new ArrayList<>()).add(p); }
        });
        obs[0].connect(HOST, PORT, "vsobserver", "", 0);
        assertTrue(obsWelcome.await(10, TimeUnit.SECONDS), "observer welcome");

        // ---- MC client
        String name = "vsmovetest";
        List<Sample> sent = new ArrayList<>();
        try (MiniMcClient mc = new MiniMcClient("127.0.0.1", mcPort, name)) {
            mc.onTeleport = p -> System.out.printf("[mini-mc] teleport #%d to %s%n", mc.teleports, p);
            assertTrue(mc.inPlay.await(30, TimeUnit.SECONDS), "MC client reached play state");
            assertTrue(mc.firstTeleport.await(15, TimeUnit.SECONDS), "MC client got a position");
            long t0 = System.currentTimeMillis();
            while (mc.teleports < 2 && System.currentTimeMillis() - t0 < 10_000) Thread.sleep(50);
            System.out.printf("teleports=%d position after spawn: %s%n", mc.teleports, mc.position);
            assertTrue(mc.teleports >= 2, "movement bridge placed us at a playerstart");
            Pos start = mc.position;
            // walk forward/back along x for ~3 s at ~10 blocks/s, sending 20 Hz like the real client
            for (int i = 0; i < 60; i++) {
                double dx = (i % 20 < 10 ? i % 20 : 20 - i % 20) * 0.4;
                Pos p = start.add(dx, 0, 0).withYaw(-90f + i);
                mc.move(p, true, true);
                double[] eye = Coords.mcFeetToEye(p);
                synchronized (sent) { sent.add(new Sample(System.currentTimeMillis(), eye[0], eye[1], eye[2])); }
                Thread.sleep(50);
            }
            Thread.sleep(500);
            SauerClient.RemoteClient me = obs[0].clients().stream().filter(c -> c.name().equals(name)).findFirst().orElse(null);
            assertNotNull(me, "observer knows the proxied player " + obs[0].clients());
            List<PlayerPosition> mine = seen.getOrDefault(me.clientNum(), List.of());
            System.out.printf("observer received %d positions of cn %d (%s), state %d%n", mine.size(), me.clientNum(), name, me.state());
            assertTrue(mine.size() > 40, "about 30 Hz of positions over 3 s");
            // every observed position must be close to something the MC client sent
            double worst = 0;
            int checked = 0;
            for (PlayerPosition p : mine) {
                double best = Double.MAX_VALUE;
                for (Sample s : sent) best = Math.min(best, Math.hypot(Math.hypot(s.x - p.x(), s.y - p.y()), s.z - p.z()));
                worst = Math.max(worst, best);
                checked++;
            }
            for (int k = mine.size() / 3; k < mine.size() / 3 + 4; k++) {
                PlayerPosition q = mine.get(k);
                System.out.printf("  observed: eye=(%.1f %.1f %.1f) yaw=%.0f vel=(%.0f %.0f %.0f) fall=(%.0f) phys=%d move=%d strafe=%d%n",
                        q.x(), q.y(), q.z(), q.yaw(), q.velX(), q.velY(), q.velZ(), q.fallZ(), q.physState(), q.move(), q.strafe());
            }
            PlayerPosition last = mine.getLast();
            System.out.printf("checked %d, worst distance to a sent sample: %.2f units; last: eye=(%.1f %.1f %.1f) yaw=%.0f vel=(%.0f %.0f %.0f) phys=%d move=%d ls=%d%n",
                    checked, worst, last.x(), last.y(), last.z(), last.yaw(), last.velX(), last.velY(), last.velZ(), last.physState(), last.move(), last.lifeSequence());
            assertTrue(worst < 4.5, "observed positions match MC movement (worst " + worst + ")");
            long alive = obs[0].clients().stream().filter(c -> c.clientNum() != me.clientNum() && c.state() == Game.CS_ALIVE).count();
            System.out.printf("MC client sees %d mannequins; observer sees %d other alive players%n", mc.mannequins(), alive);
            if (alive > 0) assertTrue(mc.mannequins() > 0, "remote players rendered as mannequins");
        } finally {
            obs[0].disconnect();
            Thread.sleep(300);
            MinecraftServer.stopCleanly();
        }
    }
}
