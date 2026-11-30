package dev.viasauerbraten.map;

import net.minestom.server.Auth;
import net.minestom.server.MinecraftServer;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.entity.GameMode;
import net.minestom.server.entity.Player;
import net.minestom.server.event.player.AsyncPlayerConfigurationEvent;
import net.minestom.server.event.player.PlayerSpawnEvent;
import net.minestom.server.event.player.PlayerChatEvent;
import net.kyori.adventure.text.Component;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;

/**
 * Dev tool: offline-mode Minestom server on port 25566 that shows a Sauerbraten map.
 * Usage: {@code java ... dev.viasauerbraten.map.MapPreviewServer [map] [port]} (default venice 25566).
 * Joining players spawn at a playerstart in creative mode. Chat "spawn N" teleports to playerstart N,
 * "ent N" to entity N.
 */
public final class MapPreviewServer {
    private static final Logger LOG = LoggerFactory.getLogger(MapPreviewServer.class);

    public static void main(String[] args) throws Exception {
        String mapName = args.length > 0 ? args[0] : "venice";
        int port = args.length > 1 ? Integer.parseInt(args[1]) : 25566;

        MinecraftServer server = MinecraftServer.init(new Auth.Offline());
        LoadedMap map = new MapRepository().load(mapName);
        MapInstanceBuilder.Built built = MapInstanceBuilder.build(map);
        List<MapEntities.Ent> starts = map.entities().playerStarts();
        LOG.info("{}: {} playerstarts, spawn {}", map.sauer().title(), starts.size(), built.spawn());

        var events = MinecraftServer.getGlobalEventHandler();
        events.addListener(AsyncPlayerConfigurationEvent.class, e -> {
            e.setSpawningInstance(built.instance());
            Player p = e.getPlayer();
            Pos spawn = starts.isEmpty() ? built.spawn()
                    : map.spawnAt(starts.get(Math.floorMod(p.getUsername().hashCode(), starts.size())));
            p.setRespawnPoint(spawn);
        });
        events.addListener(PlayerSpawnEvent.class, e -> {
            Player p = e.getPlayer();
            p.setGameMode(GameMode.CREATIVE);
            p.setAllowFlying(true);
            p.sendMessage(Component.text("viasauerbraten map preview: " + mapName + " (" + map.sauer().title()
                    + "). Chat 'spawn <n>' (0-" + (starts.size() - 1) + ") or 'ent <index>'."));
        });
        events.addListener(PlayerChatEvent.class, e -> {
            String[] a = e.getRawMessage().trim().split("\\s+");
            if (a.length != 2) return;
            try {
                int i = Integer.parseInt(a[1]);
                MapEntities.Ent ent = switch (a[0]) {
                    case "spawn" -> starts.get(i);
                    case "ent" -> map.entities().get(i);
                    default -> null;
                };
                if (ent == null) return;
                e.setCancelled(true);
                e.getPlayer().teleport(map.spawnAt(ent));
                e.getPlayer().sendMessage(Component.text("-> " + ent));
            } catch (RuntimeException ignored) {
                // not a command
            }
        });

        server.start("0.0.0.0", port);
        LOG.info("map preview server listening on port {}", port);
    }
}
