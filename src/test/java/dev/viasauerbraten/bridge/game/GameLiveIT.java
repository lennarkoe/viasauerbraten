package dev.viasauerbraten.bridge.game;

import dev.viasauerbraten.Config;
import dev.viasauerbraten.proxy.ProxyServer;
import dev.viasauerbraten.sauer.Game;
import dev.viasauerbraten.sauer.PlayerState;
import dev.viasauerbraten.sauer.SauerClient;
import dev.viasauerbraten.sauer.SauerListener;
import net.minestom.server.MinecraftServer;
import net.minestom.server.entity.PlayerHand;
import net.minestom.server.network.packet.client.play.ClientCommandChatPacket;
import net.minestom.server.network.packet.client.play.ClientUseItemPacket;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.net.ServerSocket;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * End-to-end gameplay: in-process proxy + headless MC client + spectating observer on the live backend.
 * Right click → N_SHOOT (observer sees N_SHOTFX), /kill → N_SUICIDE (N_DIED), click while dead → N_TRYSPAWN
 * (observer sees N_SPAWN), and the HUD packets reach the MC client.
 * Run with {@code ./gradlew test -Dlive=true --tests '*GameLiveIT*'}.
 */
@EnabledIfSystemProperty(named = "live", matches = "true")
class GameLiveIT {
    private static final String HOST = System.getProperty("live.host", "79.218.95.166");
    private static final int PORT = Integer.getInteger("live.port", 37010);
    private final long t0 = System.currentTimeMillis();

    private void log(String fmt, Object... a) { System.out.printf("[%5d ms] %s%n", System.currentTimeMillis() - t0, String.format(fmt, a)); }

    @Test
    void shootDieRespawnAndHud() throws Exception {
        int mcPort;
        try (ServerSocket s = new ServerSocket(0)) { mcPort = s.getLocalPort(); }
        System.setProperty("minestom.registry.unsafe-ops", "true");
        new ProxyServer(new Config("127.0.0.1", mcPort, HOST, PORT, "test", 4, "0", "", "", "")).start();

        String name = "vsgametest";
        Map<String, AtomicInteger> seen = new ConcurrentHashMap<>();
        int[] myCn = {-1};
        CountDownLatch obsWelcome = new CountDownLatch(1), shot = new CountDownLatch(1), died = new CountDownLatch(1), respawn = new CountDownLatch(1);
        SauerClient[] obs = new SauerClient[1];
        obs[0] = new SauerClient(new SauerListener() {
            @Override public void welcome() { obs[0].spectator(obs[0].clientNum(), true); obsWelcome.countDown(); }
            @Override public void initClient(int cn, String n, String team, int model, boolean isNew) { if (n.equals(name)) myCn[0] = cn; }
            @Override public void shotFx(int cn, int gun, int id, float fx, float fy, float fz, float tx, float ty, float tz) {
                if (cn != myCn[0]) return;
                log("observer: SHOTFX cn=%d gun=%s id=%d from (%.0f %.0f %.0f) to (%.0f %.0f %.0f)", cn, Game.gun(gun).name(), id, fx, fy, fz, tx, ty, tz);
                shot.countDown();
            }
            @Override public void died(int v, int a, int f, int tf) { if (v == myCn[0]) { log("observer: DIED victim=%d actor=%d", v, a); died.countDown(); } }
            @Override public void spawn(int cn, PlayerState s) { if (cn == myCn[0]) { log("observer: SPAWN cn=%d ls=%d", cn, s.lifeSequence()); respawn.countDown(); } }
        });
        obs[0].connect(HOST, PORT, "vsobserver2", "", 0);
        assertTrue(obsWelcome.await(10, TimeUnit.SECONDS));

        try (GameMcClient mc = new GameMcClient("127.0.0.1", mcPort, name)) {
            assertTrue(mc.inPlay.await(30, TimeUnit.SECONDS), "play state");
            assertTrue(mc.firstTeleport.await(15, TimeUnit.SECONDS), "position");
            long w = System.currentTimeMillis();
            while (mc.teleports < 2 && System.currentTimeMillis() - w < 10_000) Thread.sleep(50);
            Thread.sleep(2500); // HUD updates once per second
            log("chat so far: %s", mc.chat);
            // fire: right click (use item) looking slightly down
            int seq = 1;
            for (int i = 0; i < 3 && shot.getCount() > 0; i++) {
                mc.send(new ClientUseItemPacket(PlayerHand.MAIN, seq++, mc.position.yaw(), 10f));
                shot.await(1600, TimeUnit.MILLISECONDS);
            }
            assertEquals(0, shot.getCount(), "observer saw our N_SHOTFX");
            mc.send(new ClientCommandChatPacket("kill"));
            assertTrue(died.await(5, TimeUnit.SECONDS), "suicide via /kill");
            Thread.sleep(600);
            mc.send(new ClientUseItemPacket(PlayerHand.MAIN, seq++, 0f, 0f)); // click while dead = respawn
            assertTrue(respawn.await(5, TimeUnit.SECONDS), "respawn via click");
            Thread.sleep(1500);
            log("packet counts: %s", new java.util.TreeMap<>(mc.packetCounts));
            log("chat: %s", mc.chat);
            for (String p : new String[]{"ScoreboardObjectivePacket", "BossBarPacket", "PlayerListHeaderAndFooterPacket",
                    "ActionBarPacket", "UpdateHealthPacket", "SetTitleTextPacket"})
                assertNotNull(mc.packetCounts.get(p), p + " received");
            assertTrue(mc.packetCounts.containsKey("SetSlotPacket") || mc.packetCounts.containsKey("WindowItemsPacket")
                    || mc.packetCounts.containsKey("SetPlayerInventorySlotPacket"), "hotbar items");
            assertTrue(mc.chat.stream().anyMatch(c -> c.contains("suicided")), "kill feed");
        } finally {
            obs[0].disconnect();
            Thread.sleep(300);
            MinecraftServer.stopCleanly();
        }
    }
}
