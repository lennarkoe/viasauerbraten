package dev.viasauerbraten.bridge.game;

import dev.viasauerbraten.map.OgzLoader;
import dev.viasauerbraten.map.SauerMap;
import dev.viasauerbraten.sauer.Game;
import dev.viasauerbraten.sauer.PlayerPosition;
import dev.viasauerbraten.sauer.PlayerState;
import dev.viasauerbraten.sauer.SauerClient;
import dev.viasauerbraten.sauer.SauerListener;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.io.InputStream;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Live check of the gameplay protocol against the real server: shoots a bot once or twice with the
 * {@link Ballistics} hit computation (rifle, insta), then suicides and respawns via N_TRYSPAWN.
 * Run with {@code ./gradlew test -Dlive=true --tests '*LiveShootIT*'}.
 */
@EnabledIfSystemProperty(named = "live", matches = "true")
class LiveShootIT {
    private static final String HOST = System.getProperty("live.host", "79.218.95.166");
    private static final int PORT = Integer.getInteger("live.port", 37010);
    private final long t0 = System.currentTimeMillis();

    private void log(String fmt, Object... a) { System.out.printf("[%5d ms] %s%n", System.currentTimeMillis() - t0, String.format(fmt, a)); }

    @Test
    void shootBotSuicideRespawn() throws Exception {
        SauerMap map;
        try (InputStream in = getClass().getResourceAsStream("/maps/venice.ogz")) { map = OgzLoader.load(in); }
        SauerRay.World world = SauerRay.of(map);
        Map<Integer, PlayerPosition> pos = new ConcurrentHashMap<>();
        CountDownLatch welcome = new CountDownLatch(1), spawned = new CountDownLatch(1), hitConfirmed = new CountDownLatch(1),
                suicided = new CountDownLatch(1), respawned = new CountDownLatch(1);
        SauerClient[] h = new SauerClient[1];
        int[] spawns = {0};
        SauerListener l = new SauerListener() {
            @Override public void welcome() { welcome.countDown(); }
            @Override public void mapChange(String m, int mode, boolean items) { log("map %s mode %s", m, Game.modeName(mode)); }
            @Override public void spawnState(int cn, PlayerState s) {
                if (cn != h[0].clientNum()) return;
                log("spawnstate ls=%d hp=%d gun=%d rifle ammo=%d", s.lifeSequence(), s.health(), s.gunSelect(), s.ammo()[Game.GUN_RIFLE]);
                if (++spawns[0] == 1) spawned.countDown(); else respawned.countDown();
            }
            @Override public void position(PlayerPosition p) { pos.put(p.clientNum(), p); }
            @Override public void damage(int t, int a, int d, int ar, int hp) {
                if (a == h[0].clientNum()) { log("DAMAGE target=%d actor=%d (us) dmg=%d health=%d", t, a, d, hp); hitConfirmed.countDown(); }
            }
            @Override public void died(int v, int a, int f, int tf) {
                if (a == h[0].clientNum() || v == h[0].clientNum()) log("DIED victim=%d actor=%d actorFrags=%d", v, a, f);
                if (v == h[0].clientNum() && a == v) suicided.countDown();
                if (a == h[0].clientNum() && v != a) hitConfirmed.countDown();
            }
            @Override public void servMsg(String t) { log("servmsg %s", SauerText.strip(t)); }
            @Override public void unknownMessage(int ch, int type, int cn) { log("UNKNOWN %d %d", ch, type); }
        };
        SauerClient c = new SauerClient(l);
        h[0] = c;
        c.connect(HOST, PORT, "mcproxy-gtest", "", 0);
        assertTrue(welcome.await(15, TimeUnit.SECONDS));
        if (!spawned.await(3, TimeUnit.SECONDS)) { c.trySpawn(); assertTrue(spawned.await(5, TimeUnit.SECONDS), "no spawnstate"); }
        Thread.sleep(1500); // collect positions
        int self = c.clientNum();

        boolean hit = false;
        Random rnd = new Random();
        for (int attempt = 0; attempt < 4 && !hit; attempt++) {
            // pick an alive enemy bot with a recent position and a free line of fire from 40 units away
            Ballistics.Target tgt = null;
            V3 from = null;
            for (SauerClient.RemoteClient rc : c.clients()) {
                PlayerPosition p = pos.get(rc.clientNum());
                if (rc.state() != Game.CS_ALIVE || p == null || rc.team().equals(c.team()) && Game.mTeamMode(c.gameMode())) continue;
                double lag = c.ping() / 2000.0 + 0.02;
                V3 eye = new V3(p.x() + p.velX() * lag, p.y() + p.velY() * lag, p.z());
                for (int k = 0; k < 16 && from == null; k++) {
                    V3 cand = eye.add(V3.fromYawPitch(k * 22.5, 0).mul(40));
                    V3 aim = eye.withZ(eye.z() - 5);
                    V3 d = aim.sub(cand).safeNormalize();
                    if (map.isSolidAt(cand.x(), cand.y(), cand.z())) continue;
                    if (world.raycube(cand, d, cand.dist(aim)) >= cand.dist(aim) - 0.01) from = cand;
                }
                if (from != null) { tgt = new Ballistics.Target(rc.clientNum(), rc.lifeSequence(), eye); break; }
            }
            if (tgt == null) { log("no target with line of fire yet"); Thread.sleep(1000); continue; }
            V3 aim = tgt.eye().withZ(tgt.eye().z() - 5);
            V3 targ = aim.add(aim.sub(from).safeNormalize().mul(200));
            Ballistics.ShotResult r = Ballistics.shoot(Game.GUN_RIFLE, from, targ, world, List.of(tgt), self, false, rnd::nextDouble);
            log("shoot at cn %d (%s): from %s to %s hits=%s", tgt.cn(), c.client(tgt.cn()).name(), from, r.to(), r.hits());
            assertEquals(1, r.hits().size(), "computed hit");
            int id = c.gameMillis();
            c.shoot(id, Game.GUN_RIFLE, (float) from.x(), (float) from.y(), (float) from.z(),
                    (float) r.to().x(), (float) r.to().y(), (float) r.to().z(), r.hits());
            hit = hitConfirmed.await(1700, TimeUnit.MILLISECONDS);
        }
        assertTrue(hit, "server did not confirm damage on our hit");

        c.suicide();
        assertTrue(suicided.await(5, TimeUnit.SECONDS), "suicide not confirmed");
        Thread.sleep(400); // > DEATHMILLIS
        c.trySpawn();
        assertTrue(respawned.await(5, TimeUnit.SECONDS), "no spawnstate after N_TRYSPAWN");
        c.spectator(self, true);
        Thread.sleep(300);
        c.disconnect();
        Thread.sleep(500);
    }
}
