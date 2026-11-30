package dev.viasauerbraten;

import dev.viasauerbraten.proxy.ProxyServer;

import java.nio.file.Path;

public final class Main {
    public static void main(String[] args) throws Exception {
        Config config = Config.load(Path.of("proxy.properties"));
        if (!config.packetLog().isEmpty()) {
            dev.viasauerbraten.sauer.PacketLog.enable(Path.of(config.packetLog()));
            System.out.println("Sauerbraten packet log -> " + Path.of(config.packetLog()).toAbsolutePath());
        }
        new ProxyServer(config).start();
    }
}
