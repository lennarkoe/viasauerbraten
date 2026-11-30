package dev.viasauerbraten.sauer;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Connects to the real backend for ~10 s as a spectator and logs every event.
 * Run with {@code ./gradlew test -Dlive=true --tests '*LiveServerIT*'}.
 */
@EnabledIfSystemProperty(named = "live", matches = "true")
class LiveServerIT {

    private static final String HOST = System.getProperty("live.host", "79.218.95.166");
    private static final int PORT = Integer.getInteger("live.port", 37010);

    private final long t0 = System.currentTimeMillis();
    private final Map<String, AtomicInteger> counts = new ConcurrentHashMap<>();
    private final Map<Integer, Integer> positionsPerClient = new ConcurrentHashMap<>();
    private volatile String map;
    private volatile int mode = Integer.MIN_VALUE;

    private void log(String event, String fmt, Object... args) {
        counts.computeIfAbsent(event, k -> new AtomicInteger()).incrementAndGet();
        System.out.printf("[%5d ms] %-14s %s%n", System.currentTimeMillis() - t0, event, String.format(fmt, args));
    }

    @Test
    void connectObserveAndDisconnect() throws Exception {
        CountDownLatch welcome = new CountDownLatch(1);
        CountDownLatch gone = new CountDownLatch(1);
        SauerClient[] holder = new SauerClient[1];

        SauerListener l = new SauerListener() {
            @Override public void connected(int cn, int prot, int sid, boolean pwd, String desc, String auth) {
                log("servinfo", "cn=%d protocol=%d session=%x password=%b desc='%s' auth='%s'", cn, prot, sid, pwd, CubeCharset.stripColors(desc), auth);
            }
            @Override public void welcome() {
                log("welcome", "");
                welcome.countDown();
                // be a polite observer: spectate instead of standing around as a target
                holder[0].spectator(holder[0].clientNum(), true);
            }
            @Override public void disconnected(int disc, String msg) { log("disconnected", "%d %s", disc, msg); gone.countDown(); }
            @Override public void mapChange(String m, int md, boolean items) { map = m; mode = md; log("mapchange", "%s mode=%d (%s) serverNeedsItems=%b", m, md, Game.modeName(md), items); }
            @Override public void itemList(int[] idx, int[] types) { log("itemlist", "%d items", idx.length); }
            @Override public void timeUp(int s) { log("timeup", "%d s", s); }
            @Override public void teamInfo(Map<String, Integer> t) { log("teaminfo", "%s", t); }
            @Override public void currentMaster(int mm, int[] cns, int[] privs) { log("currentmaster", "mm=%d n=%d", mm, cns.length); }
            @Override public void masterMode(int mm) { log("mastermode", "%d", mm); }
            @Override public void servMsg(String t) { log("servmsg", "%s", CubeCharset.stripColors(t)); }
            @Override public void initClient(int cn, String name, String team, int model, boolean isNew) { log("initclient", "cn=%d name=%s team=%s model=%d new=%b", cn, name, team, model, isNew); }
            @Override public void initAi(int cn, int owner, int type, int skill, int model, String name, String team) { log("initai", "cn=%d owner=%d skill=%d name=%s team=%s", cn, owner, skill, name, team); }
            @Override public void clientDisconnect(int cn) { log("cdis", "cn=%d", cn); }
            @Override public void setTeam(int cn, String team, int reason) { log("setteam", "cn=%d team=%s reason=%d", cn, team, reason); }
            @Override public void spectator(int cn, boolean on) { log("spectator", "cn=%d %b", cn, on); }
            @Override public void spawnState(int cn, PlayerState s) { log("spawnstate", "cn=%d ls=%d hp=%d armour=%d gun=%d", cn, s.lifeSequence(), s.health(), s.armour(), s.gunSelect()); }
            @Override public void spawn(int cn, PlayerState s) { log("spawn", "cn=%d ls=%d gun=%d", cn, s.lifeSequence(), s.gunSelect()); }
            @Override public void resume(int cn, int st, int f, int fl, int d, int q, PlayerState s) { log("resume", "cn=%d state=%d frags=%d deaths=%d ls=%d hp=%d", cn, st, f, d, s.lifeSequence(), s.health()); }
            @Override public void forceDeath(int cn) { log("forcedeath", "cn=%d", cn); }
            @Override public void position(PlayerPosition p) {
                int n = positionsPerClient.merge(p.clientNum(), 1, Integer::sum);
                if (n == 1 || n % 100 == 0)
                    log("pos", "cn=%d #%d eye=(%.1f %.1f %.1f) yaw=%.0f pitch=%.0f vel=(%.0f %.0f %.0f) phys=%d move=%d strafe=%d",
                            p.clientNum(), n, p.x(), p.y(), p.z(), p.yaw(), p.pitch(), p.velX(), p.velY(), p.velZ(), p.physState(), p.move(), p.strafe());
                else counts.computeIfAbsent("pos", k -> new AtomicInteger()).incrementAndGet();
            }
            @Override public void teleport(int cn, int tp, int td) { log("teleport", "cn=%d %d->%d", cn, tp, td); }
            @Override public void jumppad(int cn, int jp) { log("jumppad", "cn=%d %d", cn, jp); }
            @Override public void shotFx(int cn, int gun, int id, float fx, float fy, float fz, float tx, float ty, float tz) { log("shotfx", "cn=%d gun=%s id=%d", cn, Game.gun(gun).name(), id); }
            @Override public void explodeFx(int cn, int gun, int id) { log("explodefx", "cn=%d gun=%d id=%d", cn, gun, id); }
            @Override public void damage(int t, int a, int d, int ar, int h) { log("damage", "%d<-%d dmg=%d armour=%d health=%d", t, a, d, ar, h); }
            @Override public void hitPush(int t, int g, int d, float x, float y, float z) { log("hitpush", "cn=%d", t); }
            @Override public void died(int v, int a, int f, int tf) { log("died", "victim=%d actor=%d frags=%d", v, a, f); }
            @Override public void gunSelect(int cn, int gun) { log("gunselect", "cn=%d gun=%d", cn, gun); }
            @Override public void itemSpawn(int i) { log("itemspawn", "%d", i); }
            @Override public void itemAcc(int i, int cn) { log("itemacc", "%d by %d", i, cn); }
            @Override public void text(int cn, String t) { log("text", "cn=%d %s", cn, t); }
            @Override public void sayTeam(int cn, String t) { log("sayteam", "cn=%d %s", cn, t); }
            @Override public void clientPing(int cn, int ping) { counts.computeIfAbsent("clientping", k -> new AtomicInteger()).incrementAndGet(); }
            @Override public void pong(int rtt, int ping) { counts.computeIfAbsent("pong", k -> new AtomicInteger()).incrementAndGet(); }
            @Override public void sound(int cn, int s) { counts.computeIfAbsent("sound", k -> new AtomicInteger()).incrementAndGet(); }
            @Override public void taunt(int cn) { log("taunt", "cn=%d", cn); }
            @Override public void pause(boolean p, int by) { log("pause", "%b by %d", p, by); }
            @Override public void gameSpeed(int s, int by) { log("gamespeed", "%d", s); }
            @Override public void announce(int t) { log("announce", "%d", t); }
            @Override public void initFlags(int[] scores, List<FlagState> flags) { log("initflags", "%d flags", flags.size()); }
            @Override public void bases(List<BaseState> b) { log("bases", "%d", b.size()); }
            @Override public void initTokens(int[] s, List<TokenState> t, int[] c, int[] n) { log("inittokens", "%d", t.size()); }
            @Override public void editMessage(int cn, int type) { log("edit", "%s", N.name(type)); }
            @Override public void unknownMessage(int ch, int type, int cn) { log("UNKNOWN", "channel=%d type=%d cn=%d", ch, type, cn); }
        };

        SauerClient c = new SauerClient(l);
        holder[0] = c;
        c.connect(HOST, PORT, "mcproxy-test", "", 0);
        assertTrue(welcome.await(15, TimeUnit.SECONDS), "no N_WELCOME within 15 s (status " + c.status() + ")");
        Thread.sleep(10_000);

        System.out.println("---- clients:");
        for (SauerClient.RemoteClient rc : c.clients()) System.out.println("  " + rc + " ping=" + rc.ping() + " frags=" + rc.frags());
        System.out.println("---- event counts: " + new java.util.TreeMap<>(counts));
        System.out.println("---- positions per client: " + positionsPerClient + ", own ping " + c.ping() + " ms, enet rtt " + c.enetRoundTripTime() + " ms");

        c.disconnect();
        assertTrue(gone.await(5, TimeUnit.SECONDS), "disconnect not confirmed");
        assertEquals(SauerClient.Status.DISCONNECTED, c.status());

        assertNotNull(counts.get("servinfo"));
        assertNotNull(counts.get("welcome"));
        assertEquals("venice", map);
        assertNull(counts.get("UNKNOWN"), "stream desync / unknown message");
        assertNotNull(counts.get("pong"), "no N_PONG received");
        boolean othersPlaying = c.clients().stream().anyMatch(rc -> rc.state() == Game.CS_ALIVE);
        if (othersPlaying) assertFalse(positionsPerClient.isEmpty(), "other players alive but no positions received");
        else System.out.println("NOTE: no other alive players on the server, position reception not verifiable");
    }
}
