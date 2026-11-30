package dev.viasauerbraten.proxy;

import dev.viasauerbraten.Config;
import dev.viasauerbraten.bridge.movement.SauerSkins;
import dev.viasauerbraten.map.LoadedMap;
import dev.viasauerbraten.map.MapEntities;
import dev.viasauerbraten.map.MapInstanceBuilder;
import dev.viasauerbraten.map.MapRepository;
import dev.viasauerbraten.sauer.CubeCharset;
import dev.viasauerbraten.sauer.Game;
import dev.viasauerbraten.sauer.MapDataProvider;
import dev.viasauerbraten.sauer.SauerClient;
import dev.viasauerbraten.sauer.SauerListener;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.minestom.server.Auth;
import net.minestom.server.MinecraftServer;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.entity.GameMode;
import net.minestom.server.entity.Player;
import net.minestom.server.event.GlobalEventHandler;
import net.minestom.server.event.player.AsyncPlayerConfigurationEvent;
import net.minestom.server.event.player.PlayerDisconnectEvent;
import net.minestom.server.event.player.PlayerSkinInitEvent;
import net.minestom.server.event.player.PlayerSpawnEvent;
import net.minestom.server.event.server.ServerListPingEvent;
import net.minestom.server.instance.Instance;
import net.minestom.server.timer.TaskSchedule;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/** Minestom bootstrap: offline-mode (cracked) login, server list, per-player sessions. */
public final class ProxyServer {
    private static final Logger LOG = LoggerFactory.getLogger(ProxyServer.class);

    /** Bridges are discovered by class name so the bridge packages can evolve independently. */
    private static final String[] BRIDGE_CLASSES = {
            "dev.viasauerbraten.bridge.movement.MovementBridge",
            "dev.viasauerbraten.bridge.game.GameBridge",
    };

    private final Config config;
    private final MapRepository maps = new MapRepository();
    private final Map<String, MapInstanceBuilder.Built> instances = new ConcurrentHashMap<>();
    private final Map<UUID, Live> sessions = new ConcurrentHashMap<>();

    /** One proxied player. */
    private final class Live {
        final Session session;
        final List<Session.Bridge> bridges = new ArrayList<>();
        final CompletableFuture<String> firstMap = new CompletableFuture<>();
        volatile boolean closed;

        Live(Session session) { this.session = session; }
    }

    public ProxyServer(Config config) { this.config = config; }

    public void start() {
        MinecraftServer server = MinecraftServer.init(new Auth.Offline());
        GlobalEventHandler events = MinecraftServer.getGlobalEventHandler();
        ServerListHandler list = new ServerListHandler(config);
        events.addListener(ServerListPingEvent.class, list::onPing);
        events.addListener(AsyncPlayerConfigurationEvent.class, this::onConfigure);
        events.addListener(PlayerSkinInitEvent.class, e -> {
            if (SauerSkins.available()) {
                var skin = SauerSkins.local(playerModel(config));
                if (skin != null) e.setSkin(skin);
            }
        });
        events.addListener(PlayerSpawnEvent.class, this::onSpawn);
        events.addListener(PlayerDisconnectEvent.class, e -> close(e.getPlayer().getUuid(), null));

        MinecraftServer.getSchedulerManager().buildTask(this::tickAll).repeat(TaskSchedule.tick(1)).schedule();

        // registries are frozen once the server runs: register the map dimensions up front
        // (grid height = worldsize / 8 → buckets 256 for worldsize <= 2048, 512 for 4096)
        MapInstanceBuilder.dimension(256);
        MapInstanceBuilder.dimension(512);

        // warm up the map the server is currently running so the first join is fast
        Thread.ofVirtual().start(() -> {
            SauerInfoQuery.Info info = list.info();
            if (info != null) {
                try { instance(info.map()); } catch (Exception e) { LOG.warn("preload of {} failed: {}", info.map(), e.toString()); }
            }
        });

        server.start(config.bindHost(), config.bindPort());
        LOG.info("viasauerbraten listening on {}:{} -> sauer {}:{}", config.bindHost(), config.bindPort(),
                config.backendHost(), config.backendPort());
    }

    // ------------------------------------------------------------------ maps

    private MapInstanceBuilder.Built instance(String mapName) {
        return instances.computeIfAbsent(mapName, n -> {
            LOG.info("loading map {}", n);
            LoadedMap m;
            try { m = maps.load(n); } catch (java.io.IOException e) { throw new java.io.UncheckedIOException(e); }
            MapInstanceBuilder.Built b = MapInstanceBuilder.build(m);
            LOG.info("map {} ready (crc {})", n, Integer.toHexString(m.crc()));
            return b;
        });
    }

    private MapDataProvider mapData() {
        return new MapDataProvider() {
            @Override public Integer mapCrc(String name) {
                try { return instance(name).map().crc(); } catch (Exception e) { return null; }
            }

            @Override public List<MapItem> items(String name) {
                try {
                    List<MapItem> out = new ArrayList<>();
                    for (MapEntities.Ent e : instance(name).map().entities().items()) out.add(new MapItem(e.index(), e.typeId()));
                    return out;
                } catch (Exception e) { return null; }
            }

            @Override public List<ModeSpot> modeSpots(String name, int mode) {
                try {
                    MapEntities ents = instance(name).map().entities();
                    List<ModeSpot> out = new ArrayList<>();
                    if (Game.mCtf(mode)) {
                        for (MapEntities.Ent e : ents.flags()) {
                            out.add(new ModeSpot(e.attr2(), (float) e.sauerPos().x(), (float) e.sauerPos().y(), (float) e.sauerPos().z()));
                        }
                    } else if (Game.mCapture(mode)) {
                        for (MapEntities.Ent e : ents.bases()) {
                            out.add(new ModeSpot(e.attr1(), (float) e.sauerPos().x(), (float) e.sauerPos().y(), (float) e.sauerPos().z()));
                        }
                    } else if (Game.mCollect(mode)) {
                        for (MapEntities.Ent e : ents.flags()) {
                            out.add(new ModeSpot(e.attr2(), (float) e.sauerPos().x(), (float) e.sauerPos().y(), (float) e.sauerPos().z()));
                        }
                    }
                    return out;
                } catch (Exception e) { return null; }
            }
        };
    }

    // ------------------------------------------------------------------ join

    private static String sauerName(String prefix, String mcName) {
        StringBuilder sb = new StringBuilder();
        for (char c : (prefix + mcName).toCharArray()) {
            if (sb.length() >= 15) break;
            if (c > 32 && c < 127 && CubeCharset.uni2cube(c) != 0) sb.append(c);
        }
        return sb.isEmpty() ? "unnamed" : sb.toString();
    }

    private void onConfigure(AsyncPlayerConfigurationEvent event) {
        Player player = event.getPlayer();
        ListenerFanout fanout = new ListenerFanout();
        SauerClient sauer = new SauerClient(fanout.listener());
        sauer.setMapDataProvider(mapData());
        Session session = new Session(config, player, sauer, fanout);
        Live live = new Live(session);

        // lifecycle listener (first so map changes are handled before the bridges see them)
        fanout.add(new SauerListener() {
            @Override public void mapChange(String map, int mode, boolean hasItems) { onMapChange(live, map); }

            @Override public void disconnected(int discReason, String message) {
                close(player.getUuid(), "Sauerbraten: " + (message == null || message.isEmpty() ? "disconnected (" + discReason + ")" : message));
            }
        });
        String disabled = System.getProperty("via.disable", "");
        for (String cls : BRIDGE_CLASSES) {
            if (!disabled.isEmpty() && cls.toLowerCase().contains(disabled.toLowerCase())) continue;
            try {
                Object b = Class.forName(cls).getConstructor(Session.class).newInstance(session);
                if (b instanceof SauerListener l) fanout.add(l);
                if (b instanceof Session.Bridge br) live.bridges.add(br);
            } catch (ClassNotFoundException e) {
                LOG.warn("bridge {} not present", cls);
            } catch (ReflectiveOperationException e) {
                LOG.error("cannot create bridge {}", cls, e);
            }
        }
        sessions.put(player.getUuid(), live);

        String name = sauerName(config.namePrefix(), player.getUsername());
        try {
            int model = playerModel(config);
            sauer.connect(config.backendHost(), config.backendPort(), name, config.defaultTeam(), model);
            String mapName = live.firstMap.get(15, TimeUnit.SECONDS);
            MapInstanceBuilder.Built built = instance(mapName);
            session.setMap(built.map(), built.instance());
            event.setSpawningInstance(built.instance());
            player.setRespawnPoint(built.spawn());
        } catch (Exception e) {
            LOG.warn("join of {} failed", player.getUsername(), e);
            sessions.remove(player.getUuid());
            sauer.disconnect();
            player.kick(Component.text("Sauerbraten-Server nicht erreichbar: " + e.getMessage(), NamedTextColor.RED));
        }
    }

    private void onSpawn(PlayerSpawnEvent event) {
        Player player = event.getPlayer();
        // real MC players never see each other: everyone is rendered through the sauer protocol instead
        player.updateViewableRule(p -> false);
        player.setGameMode(GameMode.ADVENTURE);
        Live live = sessions.get(player.getUuid());
        if (live == null) return;
        for (Session.Bridge b : live.bridges) {
            try { b.onMapLoaded(live.session); } catch (Exception e) { LOG.error("onMapLoaded failed", e); }
        }
    }

    private static int playerModel(Config cfg) {
        try { return Integer.parseInt(cfg.playerModel().trim()); } catch (NumberFormatException e) { return 0; }
    }

    private void onMapChange(Live live, String mapName) {
        if (!live.firstMap.isDone()) { live.firstMap.complete(mapName); return; }
        Session s = live.session;
        if (s.map() != null && s.map().name().equals(mapName)) {
            // same map restarted: bridges still get mapChange through the fanout, nothing to swap
            return;
        }
        Thread.ofVirtual().start(() -> {
            try {
                MapInstanceBuilder.Built built = instance(mapName);
                s.player().scheduleNextTick(e -> {
                    s.setMap(built.map(), built.instance());
                    s.player().setRespawnPoint(built.spawn());
                    s.player().setInstance(built.instance(), built.spawn()); // PlayerSpawnEvent -> onMapLoaded
                });
            } catch (Exception e) {
                LOG.error("map change to {} failed", mapName, e);
                s.player().sendMessage(Component.text("Map " + mapName + " konnte nicht geladen werden: " + e.getMessage(), NamedTextColor.RED));
            }
        });
    }

    // ------------------------------------------------------------------ tick / close

    private void tickAll() {
        for (Live live : sessions.values()) {
            if (live.closed || live.session.instance() == null || live.session.player().getInstance() == null) continue;
            for (Session.Bridge b : live.bridges) {
                try { b.tick(live.session); } catch (Exception e) { LOG.error("bridge tick failed", e); }
            }
        }
    }

    private void close(UUID id, String kickReason) {
        Live live = sessions.remove(id);
        if (live == null || live.closed) return;
        live.closed = true;
        live.firstMap.completeExceptionally(new IllegalStateException(kickReason == null ? "closed" : kickReason));
        for (Session.Bridge b : live.bridges) {
            try { b.close(live.session); } catch (Exception e) { LOG.error("bridge close failed", e); }
        }
        live.session.sauer().disconnect();
        if (kickReason != null && live.session.player().isOnline()) {
            Player p = live.session.player();
            MinecraftServer.getSchedulerManager().scheduleNextTick(() -> p.kick(Component.text(kickReason, NamedTextColor.RED)));
        }
    }
}
