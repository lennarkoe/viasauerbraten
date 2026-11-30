package dev.viasauerbraten.sauer;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalTime;

/**
 * Optional Sauerbraten packet logger (all sessions into one file). Enabled with {@code debug.packetlog=<file>}
 * in proxy.properties (or -Dvia.packetlog=<file>). One line per packet: time, player, direction, channel,
 * size, first message type and the raw bytes as hex.
 */
public final class PacketLog {
    private PacketLog() {}

    private static volatile PrintWriter out;

    public static synchronized void enable(Path file) throws IOException {
        if (out != null) out.close();
        out = new PrintWriter(Files.newBufferedWriter(file, StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.APPEND), true);
        out.println("# " + LocalTime.now() + " packet log started");
    }

    public static boolean enabled() { return out != null; }

    /** Raw packet. dir is "->" (to server) or "<-" (from server). */
    public static void packet(String who, String dir, int channel, byte[] data) {
        PrintWriter w = out;
        if (w == null) return;
        String first = "";
        if (channel == 1 && data.length > 0) {
            int type = SauerBuf.wrap(data).getInt();
            first = N.name(type);
        } else if (channel == 0) first = "POS";
        StringBuilder hex = new StringBuilder(data.length * 3);
        for (byte b : data) hex.append(String.format("%02x ", b & 0xFF));
        synchronized (PacketLog.class) {
            w.printf("%s %-15s %s ch%d %4dB %-14s %s%n", LocalTime.now(), who, dir, channel, data.length, first, hex);
        }
    }

    /** Free-form line (decoded positions, disconnect reasons, warnings). */
    public static void note(String who, String text) {
        PrintWriter w = out;
        if (w == null) return;
        synchronized (PacketLog.class) { w.printf("%s %-15s ## %s%n", LocalTime.now(), who, text); }
    }
}
