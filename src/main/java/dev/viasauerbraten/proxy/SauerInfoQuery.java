package dev.viasauerbraten.proxy;

import dev.viasauerbraten.sauer.CubeCharset;
import dev.viasauerbraten.sauer.SauerBuf;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;

/** Queries the Sauerbraten info port (game port + 1), see server.cpp serverinforeply. */
public final class SauerInfoQuery {
    private SauerInfoQuery() {}

    private static final String[] MODES = {"ffa", "coop edit", "teamplay", "instagib", "insta team",
            "efficiency", "effic team", "tactics", "tac team", "capture", "regen capture", "ctf", "insta ctf",
            "protect", "insta protect", "hold", "insta hold", "effic ctf", "effic protect", "effic hold",
            "collect", "insta collect", "effic collect"};

    public record Info(int players, int protocol, int mode, int secondsLeft, int maxClients,
                       int masterMode, String map, String description) {
        public String modeName() { return mode >= 0 && mode < MODES.length ? MODES[mode] : "mode " + mode; }
    }

    public static String modeName(int mode) { return mode >= 0 && mode < MODES.length ? MODES[mode] : "mode " + mode; }

    public static Info query(String host, int gamePort, int timeoutMs) throws Exception {
        try (DatagramSocket s = new DatagramSocket()) {
            s.setSoTimeout(timeoutMs);
            byte[] req = {1};
            s.send(new DatagramPacket(req, 1, new InetSocketAddress(host, gamePort + 1)));
            byte[] buf = new byte[1024];
            DatagramPacket resp = new DatagramPacket(buf, buf.length);
            s.receive(resp);
            SauerBuf p = SauerBuf.wrap(buf, 0, resp.getLength());
            p.getInt(); // echoed request
            int players = p.getInt();
            int nattrs = p.getInt();
            int[] a = new int[nattrs];
            for (int i = 0; i < nattrs; i++) a[i] = p.getInt();
            String map = p.getString(260);
            String desc = CubeCharset.stripColors(p.getString(260));
            return new Info(players, a.length > 0 ? a[0] : 0, a.length > 1 ? a[1] : 0, a.length > 2 ? a[2] : 0,
                    a.length > 3 ? a[3] : 0, a.length > 4 ? a[4] : 0, map, desc);
        }
    }
}
