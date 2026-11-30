package dev.viasauerbraten.enet;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static dev.viasauerbraten.enet.EnetProtocol.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Drives {@link EnetClient} against a hand written ENet "server" over loopback UDP and checks the wire
 * format byte by byte (handshake, session ids, sentTime flag, acks, ordering, fragmentation, disconnect).
 */
class EnetLoopbackTest {

    private DatagramSocket server;
    private EnetClient client;
    private InetSocketAddress clientAddr;
    private int serverTime = 0x1234;
    private final int[] serverRelSeq = new int[256];   // per channel outgoing reliable seq (0xFF = system)
    private final int[] serverUnrelSeq = new int[256];

    private static final int SERVER_PEER_ID = 5;
    private static final int CLIENT_IN_SESSION = 1, CLIENT_OUT_SESSION = 2;

    record Cmd(int command, int channel, int relSeq, ByteBuffer body, byte[] payload) {
        int type() { return command & COMMAND_MASK; }
    }

    record Datagram(int peerIdField, Integer sentTime, List<Cmd> cmds) {}

    private final BlockingQueue<Object> events = new LinkedBlockingQueue<>();

    @AfterEach
    void tearDown() {
        if (client != null) client.close();
        if (server != null) server.close();
    }

    // ------------------------------------------------------------------ fake server helpers

    private Datagram recv() throws Exception {
        byte[] buf = new byte[8192];
        DatagramPacket dp = new DatagramPacket(buf, buf.length);
        server.receive(dp);
        clientAddr = new InetSocketAddress(dp.getAddress(), dp.getPort());
        ByteBuffer b = ByteBuffer.wrap(buf, 0, dp.getLength());
        int peerId = b.getShort() & 0xFFFF;
        Integer sentTime = null;
        if ((peerId & HEADER_FLAG_SENT_TIME) != 0) sentTime = b.getShort() & 0xFFFF;
        List<Cmd> cmds = new ArrayList<>();
        while (b.remaining() >= 4) {
            int start = b.position();
            int command = b.get(start) & 0xFF;
            int size = commandSize(command);
            assertTrue(size > 0 && b.remaining() >= size, "truncated command");
            ByteBuffer body = ByteBuffer.wrap(buf, start, size).slice();
            int channel = b.get(start + 1) & 0xFF;
            int rel = b.getShort(start + 2) & 0xFFFF;
            b.position(start + size);
            byte[] payload = null;
            int t = command & COMMAND_MASK;
            int len = switch (t) {
                case COMMAND_SEND_RELIABLE -> body.getShort(4) & 0xFFFF;
                case COMMAND_SEND_UNRELIABLE, COMMAND_SEND_UNSEQUENCED, COMMAND_SEND_FRAGMENT,
                     COMMAND_SEND_UNRELIABLE_FRAGMENT -> body.getShort(6) & 0xFFFF;
                default -> -1;
            };
            if (len >= 0) {
                payload = new byte[len];
                b.get(payload);
            }
            cmds.add(new Cmd(command, channel, rel, body, payload));
        }
        return new Datagram(peerId, sentTime, cmds);
    }

    /** Receives datagrams until a command of {@code type} on {@code channel} (-1 any) shows up; acks everything. */
    private Cmd expect(int type, int channel, List<Cmd> others) throws Exception {
        long deadline = System.currentTimeMillis() + 5000;
        while (System.currentTimeMillis() < deadline) {
            Datagram d = recv();
            Cmd found = null;
            for (Cmd c : d.cmds) {
                if ((c.command & COMMAND_FLAG_ACKNOWLEDGE) != 0) ack(c, d.sentTime);
                if (found == null && c.type() == type && (channel < 0 || c.channel == channel)) found = c;
                else if (others != null) others.add(c);
            }
            if (found != null) return found;
        }
        fail("command " + type + " not received");
        return null;
    }

    private void ack(Cmd c, Integer sentTime) throws Exception {
        assertNotNull(sentTime, "reliable command in datagram without sentTime");
        ByteBuffer b = ByteBuffer.allocate(8);
        b.put((byte) COMMAND_ACKNOWLEDGE).put((byte) c.channel).putShort((short) c.relSeq);
        b.putShort((short) c.relSeq).putShort((short) (int) sentTime);
        send(false, b.array());
    }

    private void send(boolean withSentTime, byte[]... commands) throws Exception {
        ByteBuffer b = ByteBuffer.allocate(8192);
        int peerField = 0 /* client's incomingPeerID */ | (CLIENT_IN_SESSION << HEADER_SESSION_SHIFT);
        if (withSentTime) peerField |= HEADER_FLAG_SENT_TIME;
        b.putShort((short) peerField);
        if (withSentTime) b.putShort((short) (serverTime++));
        for (byte[] c : commands) b.put(c);
        server.send(new DatagramPacket(b.array(), b.position(), clientAddr));
    }

    private byte[] reliable(int channel, int seq, byte[] data) {
        ByteBuffer b = ByteBuffer.allocate(6 + data.length);
        b.put((byte) (COMMAND_SEND_RELIABLE | COMMAND_FLAG_ACKNOWLEDGE)).put((byte) channel).putShort((short) seq);
        b.putShort((short) data.length).put(data);
        return b.array();
    }

    private byte[] unreliable(int channel, int relSeq, int unrelSeq, byte[] data) {
        ByteBuffer b = ByteBuffer.allocate(8 + data.length);
        b.put((byte) COMMAND_SEND_UNRELIABLE).put((byte) channel).putShort((short) relSeq);
        b.putShort((short) unrelSeq).putShort((short) data.length).put(data);
        return b.array();
    }

    private byte[] fragment(int channel, int seq, int startSeq, int count, int number, int total, int offset, byte[] all, int len) {
        ByteBuffer b = ByteBuffer.allocate(24 + len);
        b.put((byte) (COMMAND_SEND_FRAGMENT | COMMAND_FLAG_ACKNOWLEDGE)).put((byte) channel).putShort((short) seq);
        b.putShort((short) startSeq).putShort((short) len).putInt(count).putInt(number).putInt(total).putInt(offset);
        b.put(all, offset, len);
        return b.array();
    }

    // ------------------------------------------------------------------ test

    @Test
    void handshakeDataFragmentationOrderingAndDisconnect() throws Exception {
        server = new DatagramSocket(0, InetAddress.getLoopbackAddress());
        server.setSoTimeout(5000);
        CountDownLatch connected = new CountDownLatch(1);
        CountDownLatch disconnected = new CountDownLatch(1);
        EnetClient.DisconnectReason[] reason = new EnetClient.DisconnectReason[1];
        client = new EnetClient(new EnetClient.Listener() {
            @Override public void onConnect() { connected.countDown(); }
            @Override public void onReceive(int channel, byte[] data) { events.add(channel + ":" + new String(data, java.nio.charset.StandardCharsets.ISO_8859_1)); }
            @Override public void onDisconnect(EnetClient.DisconnectReason r) { reason[0] = r; disconnected.countDown(); }
        });
        client.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), server.getLocalPort()), 3, 0);

        // ---- CONNECT
        Datagram d = recv();
        assertEquals(MAXIMUM_PEER_ID | HEADER_FLAG_SENT_TIME, d.peerIdField, "CONNECT header: peer 0xFFF + sentTime flag, no session");
        assertNotNull(d.sentTime);
        assertEquals(1, d.cmds.size());
        Cmd c = d.cmds.get(0);
        assertEquals(COMMAND_CONNECT | COMMAND_FLAG_ACKNOWLEDGE, c.command);
        assertEquals(0xFF, c.channel);
        assertEquals(1, c.relSeq);
        ByteBuffer cb = c.body;
        assertEquals(0, cb.getShort(4));                 // outgoingPeerID (client's incoming peer id)
        assertEquals(0xFF, cb.get(6) & 0xFF);            // incomingSessionID
        assertEquals(0xFF, cb.get(7) & 0xFF);            // outgoingSessionID
        assertEquals(1392, cb.getInt(8));                // mtu
        assertEquals(65536, cb.getInt(12));              // window size
        assertEquals(3, cb.getInt(16));                  // channels
        assertEquals(0, cb.getInt(20));
        assertEquals(0, cb.getInt(24));
        assertEquals(5000, cb.getInt(28));
        assertEquals(2, cb.getInt(32));
        assertEquals(2, cb.getInt(36));
        int connectID = cb.getInt(40);
        assertEquals(0, cb.getInt(44));                  // data

        // ---- ACK + VERIFY_CONNECT
        ByteBuffer ackb = ByteBuffer.allocate(8);
        ackb.put((byte) COMMAND_ACKNOWLEDGE).put((byte) 0xFF).putShort((short) 1).putShort((short) 1).putShort((short) (int) d.sentTime);
        ByteBuffer v = ByteBuffer.allocate(44);
        v.put((byte) (COMMAND_VERIFY_CONNECT | COMMAND_FLAG_ACKNOWLEDGE)).put((byte) 0xFF).putShort((short) ++serverRelSeq[0xFF]);
        v.putShort((short) SERVER_PEER_ID).put((byte) CLIENT_IN_SESSION).put((byte) CLIENT_OUT_SESSION);
        v.putInt(1392).putInt(65536).putInt(3).putInt(0).putInt(0).putInt(5000).putInt(2).putInt(2).putInt(connectID);
        // the server's datagram for the not-yet-connected peer must still use our session (client does not check yet)
        send(true, ackb.array(), v.array());

        assertTrue(connected.await(3, TimeUnit.SECONDS), "onConnect");
        assertEquals(EnetClient.State.CONNECTED, client.state());

        // ---- client acks VERIFY_CONNECT with session 2, peer id 5, no sentTime
        d = recv();
        assertEquals(SERVER_PEER_ID | (CLIENT_OUT_SESSION << HEADER_SESSION_SHIFT), d.peerIdField & ~HEADER_FLAG_SENT_TIME);
        Cmd a = d.cmds.stream().filter(x -> x.type() == COMMAND_ACKNOWLEDGE).findFirst().orElseThrow();
        assertEquals(0xFF, a.channel);
        assertEquals(1, a.body.getShort(4) & 0xFFFF);            // receivedReliableSequenceNumber
        assertEquals(0x1234, a.body.getShort(6) & 0xFFFF);       // echoed sentTime
        for (Cmd x : d.cmds) if ((x.command & COMMAND_FLAG_ACKNOWLEDGE) != 0) ack(x, d.sentTime);

        // ---- client -> server reliable
        client.sendNow(1, "hello".getBytes(), PACKET_FLAG_RELIABLE);
        Cmd r = expect(COMMAND_SEND_RELIABLE, 1, null);
        assertEquals(1, r.relSeq);
        assertEquals("hello", new String(r.payload));

        // ---- client -> server unreliable (sequence 1 after reliable 1)
        client.sendNow(0, "pos".getBytes(), 0);
        Cmd u = expect(COMMAND_SEND_UNRELIABLE, 0, null);
        assertEquals(0, u.relSeq);
        assertEquals(1, u.body.getShort(4) & 0xFFFF);
        assertEquals("pos", new String(u.payload));

        // ---- server -> client reliable out of order: seq 2 before seq 1
        send(true, reliable(1, 2, "B".getBytes()));
        Thread.sleep(50);
        assertNull(events.poll(), "seq 2 must wait for seq 1");
        send(true, reliable(1, 1, "A".getBytes()));
        assertEquals("1:A", events.poll(2, TimeUnit.SECONDS));
        assertEquals("1:B", events.poll(2, TimeUnit.SECONDS));
        // duplicate is dropped
        send(true, reliable(1, 2, "B".getBytes()));

        // ---- server -> client fragmented reliable (3 fragments, seq 3..5, sent out of order)
        byte[] big = new byte[3000];
        for (int i = 0; i < big.length; i++) big[i] = (byte) ('a' + i % 26);
        send(true, fragment(1, 5, 3, 3, 2, 3000, 2000, big, 1000));
        send(true, fragment(1, 3, 3, 3, 0, 3000, 0, big, 1000));
        Thread.sleep(50);
        assertNull(events.poll());
        send(true, fragment(1, 4, 3, 3, 1, 3000, 1000, big, 1000));
        assertEquals("1:" + new String(big, java.nio.charset.StandardCharsets.ISO_8859_1), events.poll(2, TimeUnit.SECONDS));

        // ---- unreliable on channel 0: newer first, older is dropped
        send(false, unreliable(0, 0, 2, "u2".getBytes()));
        assertEquals("0:u2", events.poll(2, TimeUnit.SECONDS));
        send(false, unreliable(0, 0, 1, "u1".getBytes()));
        send(false, unreliable(0, 0, 3, "u3".getBytes()));
        assertEquals("0:u3", events.poll(2, TimeUnit.SECONDS));

        // ---- client -> server fragmented reliable
        byte[] big2 = new byte[5000];
        for (int i = 0; i < big2.length; i++) big2[i] = (byte) i;
        client.sendNow(2, big2, PACKET_FLAG_RELIABLE);
        byte[] re = new byte[5000];
        int fragLen = 1392 - 4 - 24;
        int expectedCount = (5000 + fragLen - 1) / fragLen;
        boolean[] got = new boolean[expectedCount];
        int gotCount = 0;
        List<Cmd> collected = new ArrayList<>();
        while (gotCount < expectedCount) {
            Cmd f = expect(COMMAND_SEND_FRAGMENT, 2, collected);
            ByteBuffer fb = f.body;
            assertEquals(1, fb.getShort(4) & 0xFFFF, "startSequenceNumber");
            assertEquals(expectedCount, fb.getInt(8));
            int num = fb.getInt(12);
            assertEquals(5000, fb.getInt(16));
            int off = fb.getInt(20);
            assertEquals(1 + num, f.relSeq);
            System.arraycopy(f.payload, 0, re, off, f.payload.length);
            if (!got[num]) { got[num] = true; gotCount++; }
            for (Cmd o : collected) if (o.type() == COMMAND_SEND_FRAGMENT && o.channel == 2) {
                int n2 = o.body.getInt(12);
                System.arraycopy(o.payload, 0, re, o.body.getInt(20), o.payload.length);
                if (!got[n2]) { got[n2] = true; gotCount++; }
            }
            collected.clear();
        }
        assertArrayEquals(big2, re);

        // ---- graceful disconnect
        client.disconnect(0);
        Cmd disc = expect(COMMAND_DISCONNECT, 0xFF, null); // acked by expect()
        assertEquals(COMMAND_DISCONNECT | COMMAND_FLAG_ACKNOWLEDGE, disc.command);
        assertTrue(disconnected.await(3, TimeUnit.SECONDS), "onDisconnect");
        assertEquals(EnetClient.Cause.LOCAL, reason[0].cause());
        assertEquals(EnetClient.State.DISCONNECTED, client.state());
    }

    @Test
    void remoteDisconnectIsReported() throws Exception {
        server = new DatagramSocket(0, InetAddress.getLoopbackAddress());
        server.setSoTimeout(5000);
        CountDownLatch connected = new CountDownLatch(1);
        CountDownLatch disconnected = new CountDownLatch(1);
        EnetClient.DisconnectReason[] reason = new EnetClient.DisconnectReason[1];
        client = new EnetClient(new EnetClient.Listener() {
            @Override public void onConnect() { connected.countDown(); }
            @Override public void onReceive(int channel, byte[] data) { }
            @Override public void onDisconnect(EnetClient.DisconnectReason r) { reason[0] = r; disconnected.countDown(); }
        });
        client.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), server.getLocalPort()), 3, 0);
        Datagram d = recv();
        int connectID = d.cmds.get(0).body.getInt(40);
        ByteBuffer v = ByteBuffer.allocate(44);
        v.put((byte) (COMMAND_VERIFY_CONNECT | COMMAND_FLAG_ACKNOWLEDGE)).put((byte) 0xFF).putShort((short) 1);
        v.putShort((short) 0).put((byte) CLIENT_IN_SESSION).put((byte) CLIENT_OUT_SESSION);
        v.putInt(1400).putInt(32768).putInt(3).putInt(0).putInt(0).putInt(5000).putInt(2).putInt(2).putInt(connectID);
        send(true, v.array());
        assertTrue(connected.await(3, TimeUnit.SECONDS));

        // a datagram with the wrong session must be ignored
        ByteBuffer bad = ByteBuffer.allocate(12);
        bad.putShort((short) (HEADER_FLAG_SENT_TIME | (3 << HEADER_SESSION_SHIFT))).putShort((short) 1);
        bad.put((byte) (COMMAND_DISCONNECT | COMMAND_FLAG_ACKNOWLEDGE)).put((byte) 0xFF).putShort((short) 2).putInt(3);
        server.send(new DatagramPacket(bad.array(), 12, clientAddr));
        Thread.sleep(100);
        assertEquals(1, disconnected.getCount());

        ByteBuffer dc = ByteBuffer.allocate(8);
        dc.put((byte) (COMMAND_DISCONNECT | COMMAND_FLAG_ACKNOWLEDGE)).put((byte) 0xFF).putShort((short) 2).putInt(3 /* DISC_KICK */);
        send(true, dc.array());
        assertTrue(disconnected.await(3, TimeUnit.SECONDS));
        assertEquals(EnetClient.Cause.REMOTE, reason[0].cause());
        assertEquals(3, reason[0].data());
        // the client acknowledges the DISCONNECT
        boolean acked = false;
        try {
            for (int i = 0; i < 5 && !acked; i++) {
                Datagram x = recv();
                for (Cmd cmd : x.cmds) if (cmd.type() == COMMAND_ACKNOWLEDGE && (cmd.body.getShort(4) & 0xFFFF) == 2) acked = true;
            }
        } catch (SocketTimeoutException ignored) { }
        assertTrue(acked, "DISCONNECT must be acknowledged");
    }

    @Test
    void connectTimeout() throws Exception {
        server = new DatagramSocket(0, InetAddress.getLoopbackAddress());
        CountDownLatch disconnected = new CountDownLatch(1);
        EnetClient.DisconnectReason[] reason = new EnetClient.DisconnectReason[1];
        client = new EnetClient(new EnetClient.Listener() {
            @Override public void onConnect() { }
            @Override public void onReceive(int channel, byte[] data) { }
            @Override public void onDisconnect(EnetClient.DisconnectReason r) { reason[0] = r; disconnected.countDown(); }
        });
        client.setConnectTimeout(700);
        client.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), server.getLocalPort()), 3, 0);
        assertTrue(disconnected.await(3, TimeUnit.SECONDS));
        assertEquals(EnetClient.Cause.CONNECT_FAILED, reason[0].cause());
        // CONNECT must have been retransmitted with the same connectID
        server.setSoTimeout(200);
        List<Integer> ids = new ArrayList<>();
        try { while (true) ids.add(recv().cmds.get(0).body.getInt(40)); } catch (SocketTimeoutException ignored) { }
        assertTrue(ids.size() >= 2, "expected retransmissions, got " + ids.size());
        assertEquals(1, ids.stream().distinct().count(), Arrays.toString(ids.toArray()));
    }
}
