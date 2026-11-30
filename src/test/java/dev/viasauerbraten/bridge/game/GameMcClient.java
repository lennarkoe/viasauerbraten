package dev.viasauerbraten.bridge.game;

import net.minestom.server.MinecraftServer;
import net.minestom.server.coordinate.Point;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.entity.EntityType;
import net.minestom.server.network.ConnectionState;
import net.minestom.server.network.NetworkBuffer;
import net.minestom.server.network.packet.PacketRegistry;
import net.minestom.server.network.packet.PacketVanilla;
import net.minestom.server.network.packet.PacketWriting;
import net.minestom.server.network.packet.client.ClientPacket;
import net.minestom.server.network.packet.client.common.ClientKeepAlivePacket;
import net.minestom.server.network.packet.client.configuration.ClientFinishConfigurationPacket;
import net.minestom.server.network.packet.client.configuration.ClientSelectKnownPacksPacket;
import net.minestom.server.network.packet.client.handshake.ClientHandshakePacket;
import net.minestom.server.network.packet.client.login.ClientLoginAcknowledgedPacket;
import net.minestom.server.network.packet.client.login.ClientLoginStartPacket;
import net.minestom.server.network.packet.client.play.ClientChunkBatchReceivedPacket;
import net.minestom.server.network.packet.client.play.ClientInputPacket;
import net.minestom.server.network.packet.client.play.ClientPlayerLoadedPacket;
import net.minestom.server.network.packet.client.play.ClientPlayerPositionAndRotationPacket;
import net.minestom.server.network.packet.client.play.ClientTeleportConfirmPacket;
import net.minestom.server.network.packet.server.common.KeepAlivePacket;
import net.minestom.server.network.packet.server.configuration.SelectKnownPacksPacket;
import net.minestom.server.network.packet.server.login.SetCompressionPacket;
import net.minestom.server.network.packet.server.play.ChunkBatchFinishedPacket;
import net.minestom.server.network.packet.server.play.PlayerPositionAndLookPacket;
import net.minestom.server.network.packet.server.play.SpawnEntityPacket;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.function.Consumer;
import java.util.zip.Inflater;

/**
 * Copy of the movement tests' MiniMcClient (package-private there) plus packet statistics for gameplay tests.
 * Minimal headless Minecraft protocol client for tests (offline login, configuration, play), built on
 * Minestom's own packet serializers. Only parses the few server packets it needs; ignores everything else.
 */
final class GameMcClient implements AutoCloseable {
    private final Socket socket;
    private final OutputStream out;
    private final DataInputStream in;
    private volatile ConnectionState state = ConnectionState.HANDSHAKE;
    private volatile int threshold = -1;
    private final Thread reader;

    volatile Pos position;
    volatile int teleports;
    final Map<Integer, EntityType> spawned = new ConcurrentHashMap<>();
    final CountDownLatch inPlay = new CountDownLatch(1);
    final CountDownLatch firstTeleport = new CountDownLatch(1);
    volatile Consumer<Pos> onTeleport = p -> {};
    final Map<String, java.util.concurrent.atomic.AtomicInteger> packetCounts = new ConcurrentHashMap<>();
    final java.util.List<String> chat = new java.util.concurrent.CopyOnWriteArrayList<>();

    GameMcClient(String host, int port, String name) throws IOException {
        socket = new Socket(host, port);
        socket.setTcpNoDelay(true);
        out = socket.getOutputStream();
        in = new DataInputStream(socket.getInputStream());
        send(new ClientHandshakePacket(MinecraftServer.PROTOCOL_VERSION, host, port, ClientHandshakePacket.Intent.LOGIN));
        state = ConnectionState.LOGIN;
        send(new ClientLoginStartPacket(name, UUID.nameUUIDFromBytes(("OfflinePlayer:" + name).getBytes())));
        reader = Thread.ofVirtual().start(this::readLoop);
    }

    synchronized void send(ClientPacket packet) throws IOException {
        NetworkBuffer buf = NetworkBuffer.resizableBuffer(256);
        PacketWriting.writeFramedPacket(buf, state, packet, threshold);
        byte[] bytes = buf.read(NetworkBuffer.RAW_BYTES);
        out.write(bytes);
        out.flush();
    }

    void move(Pos p, boolean onGround, boolean forward) throws IOException {
        send(new ClientInputPacket(forward, false, false, false, false, false, false));
        send(new ClientPlayerPositionAndRotationPacket(p, onGround, false));
        position = p;
    }

    private static int readVarInt(InputStream s) throws IOException {
        int v = 0, shift = 0, b;
        do {
            b = s.read();
            if (b < 0) throw new IOException("eof");
            v |= (b & 0x7F) << shift;
            shift += 7;
        } while ((b & 0x80) != 0);
        return v;
    }

    private void readLoop() {
        try {
            while (!socket.isClosed()) {
                int len = readVarInt(in);
                byte[] frame = new byte[len];
                in.readFully(frame);
                byte[] data = frame;
                if (threshold >= 0) {
                    java.io.ByteArrayInputStream bi = new java.io.ByteArrayInputStream(frame);
                    int dataLen = readVarInt(bi);
                    byte[] rest = bi.readAllBytes();
                    if (dataLen == 0) data = rest;
                    else {
                        Inflater inf = new Inflater();
                        inf.setInput(rest);
                        data = new byte[dataLen];
                        int n = 0;
                        while (n < dataLen) n += inf.inflate(data, n, dataLen - n);
                        inf.end();
                    }
                }
                java.io.ByteArrayInputStream bi = new java.io.ByteArrayInputStream(data);
                int id = readVarInt(bi);
                byte[] body = bi.readAllBytes();
                handle(id, body);
            }
        } catch (Exception e) {
            if (!socket.isClosed()) System.out.println("[game-mc] reader stopped: " + e);
        }
    }

    @SuppressWarnings("unchecked")
    private <T> T parse(int id, byte[] body, Class<T> cls) {
        PacketRegistry<?> reg = PacketVanilla.SERVER_PACKET_PARSER.stateRegistry(state);
        PacketRegistry.PacketInfo<?> info = reg.packetInfo(id);
        if (info == null || info.packetClass() != cls) return null;
        NetworkBuffer b = NetworkBuffer.resizableBuffer(Math.max(16, body.length), MinecraftServer.process());
        b.write(NetworkBuffer.RAW_BYTES, body);
        return (T) b.read(info.serializer());
    }

    private void handle(int id, byte[] body) throws IOException {
        switch (state) {
            case LOGIN -> {
                SetCompressionPacket sc = parse(id, body, SetCompressionPacket.class);
                if (sc != null) { threshold = sc.threshold(); return; }
                PacketRegistry.PacketInfo<?> info = PacketVanilla.SERVER_PACKET_PARSER.stateRegistry(state).packetInfo(id);
                if (info != null && info.packetClass().getSimpleName().equals("LoginSuccessPacket")) {
                    send(new ClientLoginAcknowledgedPacket());
                    state = ConnectionState.CONFIGURATION;
                } else if (info != null && info.packetClass().getSimpleName().contains("Disconnect")) {
                    System.out.println("[game-mc] login disconnect");
                }
            }
            case CONFIGURATION -> {
                SelectKnownPacksPacket kp = parse(id, body, SelectKnownPacksPacket.class);
                if (kp != null) { send(new ClientSelectKnownPacksPacket(kp.entries())); return; }
                KeepAlivePacket ka = parse(id, body, KeepAlivePacket.class);
                if (ka != null) { send(new ClientKeepAlivePacket(ka.id())); return; }
                PacketRegistry.PacketInfo<?> info = PacketVanilla.SERVER_PACKET_PARSER.stateRegistry(state).packetInfo(id);
                if (info != null && info.packetClass().getSimpleName().equals("FinishConfigurationPacket")) {
                    send(new ClientFinishConfigurationPacket());
                    state = ConnectionState.PLAY;
                    inPlay.countDown();
                }
            }
            case PLAY -> {
                PacketRegistry.PacketInfo<?> info = PacketVanilla.SERVER_PACKET_PARSER.stateRegistry(state).packetInfo(id);
                if (info == null) return;
                Class<?> c = info.packetClass();
                packetCounts.computeIfAbsent(c.getSimpleName(), k -> new java.util.concurrent.atomic.AtomicInteger()).incrementAndGet();
                if (c == net.minestom.server.network.packet.server.play.SystemChatPacket.class) {
                    try {
                        var sc = parse(id, body, net.minestom.server.network.packet.server.play.SystemChatPacket.class);
                        String t = net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(sc.message());
                        if (!sc.overlay()) chat.add(t);
                    } catch (RuntimeException ignored) { }
                }
                if (c == KeepAlivePacket.class) {
                    send(new ClientKeepAlivePacket(parse(id, body, KeepAlivePacket.class).id()));
                } else if (c == PlayerPositionAndLookPacket.class) {
                    PlayerPositionAndLookPacket p = parse(id, body, PlayerPositionAndLookPacket.class);
                    Pos base = position == null ? Pos.ZERO : position;
                    int f = p.flags();
                    Point np = p.position();
                    Pos abs = new Pos((f & 1) != 0 ? base.x() + np.x() : np.x(), (f & 2) != 0 ? base.y() + np.y() : np.y(),
                            (f & 4) != 0 ? base.z() + np.z() : np.z(), (f & 8) != 0 ? base.yaw() + p.yaw() : p.yaw(),
                            (f & 16) != 0 ? base.pitch() + p.pitch() : p.pitch());
                    position = abs;
                    teleports++;
                    send(new ClientTeleportConfirmPacket(p.teleportId(), abs));
                    if (firstTeleport.getCount() > 0) {
                        send(new ClientPlayerLoadedPacket());
                        firstTeleport.countDown();
                    }
                    onTeleport.accept(abs);
                } else if (c == ChunkBatchFinishedPacket.class) {
                    send(new ClientChunkBatchReceivedPacket(50f));
                } else if (c == SpawnEntityPacket.class) {
                    try {
                        SpawnEntityPacket s = parse(id, body, SpawnEntityPacket.class);
                        spawned.put(s.entityId(), s.type());
                    } catch (RuntimeException e) { System.out.println("[game-mc] spawn parse failed " + e); }
                } else if (c.getSimpleName().equals("DestroyEntitiesPacket")) {
                    try {
                        var d = parse(id, body, net.minestom.server.network.packet.server.play.DestroyEntitiesPacket.class);
                        for (int e : d.entityIds()) spawned.remove(e);
                    } catch (RuntimeException ignored) { }
                } else if (c.getSimpleName().contains("Disconnect")) {
                    System.out.println("[game-mc] disconnected by server");
                }
            }
            default -> { }
        }
    }

    long mannequins() { return spawned.values().stream().filter(t -> t == EntityType.MANNEQUIN).count(); }

    @Override public void close() throws IOException { socket.close(); }
}
