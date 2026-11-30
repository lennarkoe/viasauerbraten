package dev.viasauerbraten;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/** proxy.properties in the working directory (created with defaults on first start). */
public record Config(
        String bindHost, int bindPort,
        String backendHost, int backendPort,
        String motd, int maxPlayers,
        String playerModel, String defaultTeam,
        String namePrefix,
        String packetLog) {

    public static Config load(Path file) throws IOException {
        Properties p = new Properties();
        p.setProperty("bind.host", "0.0.0.0");
        p.setProperty("bind.port", "25565");
        p.setProperty("backend.host", "79.218.95.166");
        p.setProperty("backend.port", "37010");
        p.setProperty("motd", "Sauerbraten via Minecraft");
        p.setProperty("max-players", "32");
        p.setProperty("sauer.playermodel", "0");
        p.setProperty("sauer.team", "good");
        p.setProperty("sauer.name-prefix", "");
        p.setProperty("debug.packetlog", "");
        if (Files.exists(file)) {
            try (InputStream in = Files.newInputStream(file)) { p.load(in); }
        } else {
            try (OutputStream out = Files.newOutputStream(file)) { p.store(out, "viasauerbraten proxy config"); }
        }
        return new Config(
                p.getProperty("bind.host"), Integer.parseInt(p.getProperty("bind.port").trim()),
                p.getProperty("backend.host"), Integer.parseInt(p.getProperty("backend.port").trim()),
                p.getProperty("motd"), Integer.parseInt(p.getProperty("max-players").trim()),
                p.getProperty("sauer.playermodel"), p.getProperty("sauer.team"),
                p.getProperty("sauer.name-prefix"),
                System.getProperty("via.packetlog", p.getProperty("debug.packetlog", "")).trim());
    }
}
