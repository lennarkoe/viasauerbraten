package dev.viasauerbraten.proxy;

import dev.viasauerbraten.Config;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.minestom.server.event.server.ServerListPingEvent;
import net.minestom.server.ping.Status;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;

/** Shows the live Sauerbraten server state (map, mode, players) in the Minecraft server list. */
final class ServerListHandler {
    private static final Logger LOG = LoggerFactory.getLogger(ServerListHandler.class);
    private static final byte[] FAVICON = loadFavicon();
    private final Config config;
    private volatile SauerInfoQuery.Info cached;
    private volatile long cachedAt;

    ServerListHandler(Config config) { this.config = config; }

    private static byte[] loadFavicon() {
        try (InputStream in = ServerListHandler.class.getResourceAsStream("/Logo/ViaSauerbraten64.png")) {
            if (in == null) {
                LOG.warn("server logo /Logo/ViaSauerbraten64.png not found");
                return null;
            }
            return in.readAllBytes();
        } catch (IOException e) {
            LOG.warn("cannot read server logo", e);
            return null;
        }
    }

    SauerInfoQuery.Info info() {
        long now = System.currentTimeMillis();
        if (now - cachedAt > 5000) {
            cachedAt = now;
            try {
                cached = SauerInfoQuery.query(config.backendHost(), config.backendPort(), 1500);
            } catch (Exception e) {
                LOG.debug("info query failed: {}", e.toString());
                cached = null;
            }
        }
        return cached;
    }

    void onPing(ServerListPingEvent event) {
        SauerInfoQuery.Info info = info();
        Component desc;
        int online = 0, max = config.maxPlayers();
        if (info == null) {
            desc = Component.text(config.motd(), NamedTextColor.GOLD).appendNewline()
                    .append(Component.text("Sauerbraten-Server offline", NamedTextColor.RED));
        } else {
            online = info.players();
            max = info.maxClients();
            desc = Component.text(info.description().isBlank() ? config.motd() : info.description(), NamedTextColor.GOLD)
                    .appendNewline()
                    .append(Component.text(info.map(), NamedTextColor.AQUA))
                    .append(Component.text(" | " + info.modeName(), NamedTextColor.GRAY))
                    .append(Component.text(" | " + info.secondsLeft() / 60 + ":" + String.format("%02d", info.secondsLeft() % 60), NamedTextColor.YELLOW));
        }
        Status.Builder status = Status.builder().description(desc).playerInfo(online, max);
        if (FAVICON != null) status.favicon(FAVICON);
        event.setStatus(status.build());
    }
}
