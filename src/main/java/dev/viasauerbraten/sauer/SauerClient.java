package dev.viasauerbraten.sauer;

import dev.viasauerbraten.enet.EnetClient;
import dev.viasauerbraten.enet.EnetProtocol;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import static dev.viasauerbraten.sauer.Game.*;

/**
 * A Sauerbraten (2020 edition, protocol 260) client connection: one instance per proxied player.
 *
 * <p>Owns an {@link EnetClient} with 3 channels like the real client (0 = positions, 1 = messages,
 * 2 = files), performs the intro (N_SERVINFO → N_CONNECT), parses everything the server sends
 * exactly like fpsgame/client.cpp (parsepositions / parsemessages / receivefile, including N_CLIENT
 * wrapping) and dispatches it to a {@link SauerListener}.
 *
 * <p>Sending mirrors client.cpp: game messages are collected with {@code addmsg} semantics into one
 * buffer and flushed every 33 ms on channel 1 together with N_MAPCRC / N_ITEMLIST (after a map
 * change) and N_PING (every 250 ms) – the packet is reliable if any queued message is. Positions are
 * driven by the caller ({@link #sendPosition}, ~every 33 ms while alive).
 *
 * <p>Thread-safe: writer methods may be called from any thread. Listener callbacks run on the ENet
 * I/O thread.
 */
public final class SauerClient {

    private static final Logger LOG = LoggerFactory.getLogger(SauerClient.class);

    public static final int CHANNEL_POSITIONS = 0, CHANNEL_MESSAGES = 1, CHANNEL_FILES = 2, NUM_CHANNELS = 3;

    /** Connection status. */
    public enum Status {
        /** Not connected (initial and final state). */
        DISCONNECTED,
        /** ENet handshake in progress. */
        CONNECTING,
        /** ENet connected, waiting for N_SERVINFO. */
        CONNECTED,
        /** N_SERVINFO received and N_CONNECT sent, waiting for N_WELCOME. */
        INTRO_SENT,
        /** N_WELCOME received: in game, messages are accepted. */
        PLAYING
    }

    /** What we know about another client (mirrors the real client's fpsent bookkeeping). */
    public static final class RemoteClient {
        private final int clientNum;
        volatile String name = "", team = "";
        volatile int playerModel = -1;
        volatile int state = CS_ALIVE, editState = CS_ALIVE;
        volatile int lifeSequence = 0;
        volatile int privilege = PRIV_NONE;
        volatile int frags, flags, deaths, ping, gunSelect = GUN_PISTOL, health = 100, armour, tokens;
        volatile boolean bot;
        volatile int ownerNum = -1, aiType, skill;

        RemoteClient(int cn) { this.clientNum = cn; }

        public int clientNum() { return clientNum; }
        public String name() { return name; }
        public String team() { return team; }
        public int playerModel() { return playerModel; }
        /** CS_* */
        public int state() { return state; }
        public int lifeSequence() { return lifeSequence; }
        public int privilege() { return privilege; }
        public int frags() { return frags; }
        public int flags() { return flags; }
        public int deaths() { return deaths; }
        public int ping() { return ping; }
        public int gunSelect() { return gunSelect; }
        public int health() { return health; }
        public int armour() { return armour; }
        public int tokens() { return tokens; }
        public boolean isBot() { return bot; }
        public int ownerNum() { return ownerNum; }

        @Override public String toString() { return "RemoteClient[" + clientNum + " " + name + " team=" + team + " state=" + state + "]"; }
    }

    // ------------------------------------------------------------------ state

    private final SauerListener listener;
    private volatile MapDataProvider mapData = MapDataProvider.classpath();
    private volatile EnetClient enet;
    private volatile Status status = Status.DISCONNECTED;
    private volatile boolean disconnectedNotified;

    private volatile int clientNum = -1;
    private volatile int sessionId;
    private volatile String serverDescription = "", serverAuth = "";
    private volatile String name = "unnamed", team = "", wantedTeam = "";
    private volatile int playerModel;

    private volatile int gameMode = Integer.MAX_VALUE;
    private volatile String mapName = "";
    private volatile int mapStartMillis;
    private volatile boolean intermission, gamePaused;
    private volatile int gameSpeed = 100, masterMode = MM_OPEN;

    // own player (player1)
    private volatile int ownState = CS_ALIVE, ownEditState = CS_ALIVE;
    private volatile int ownLifeSequence, ownGunSelect = GUN_PISTOL, ownPrivilege = PRIV_NONE;
    private volatile PlayerState ownPlayerState;

    private final Map<Integer, RemoteClient> clients = new ConcurrentHashMap<>();

    // outgoing message batching (client.cpp addmsg / sendmessages)
    private final Object msgLock = new Object();
    private SauerBuf messages = new SauerBuf(256);
    private boolean messageReliable;
    private boolean sendCrc, sendItems;
    private int lastPing;
    private volatile int ping;
    private final long t0 = System.nanoTime();
    private volatile boolean autoSpawnAck = true;

    public SauerClient(SauerListener listener) {
        this.listener = listener;
    }

    // ================================================================== configuration / accessors

    /** Map data used for N_MAPCRC / N_ITEMLIST / mode items after map changes. Default: classpath maps/*.ogz crc. */
    public void setMapDataProvider(MapDataProvider provider) { this.mapData = provider; }

    /** Acknowledge N_SPAWNSTATE with N_SPAWN automatically like the real client (default true). */
    public void setAutoSpawnAck(boolean on) { this.autoSpawnAck = on; }

    public Status status() { return status; }

    /** Own client number, -1 before N_SERVINFO. */
    public int clientNum() { return clientNum; }

    public int sessionId() { return sessionId; }

    public String serverDescription() { return serverDescription; }

    public String name() { return name; }

    /** Own team as assigned by the server. */
    public String team() { return team; }

    public int gameMode() { return gameMode; }

    public String mapName() { return mapName; }

    public boolean intermission() { return intermission; }

    public boolean paused() { return gamePaused; }

    public int gameSpeedPercent() { return gameSpeed; }

    public int masterModeValue() { return masterMode; }

    /** Own CS_* state as tracked from server messages. */
    public int ownState() { return ownState; }

    public int ownLifeSequence() { return ownLifeSequence; }

    public int ownPrivilege() { return ownPrivilege; }

    /** Last N_SPAWNSTATE received for us, or null. */
    public PlayerState ownPlayerState() { return ownPlayerState; }

    /** Smoothed ping as reported to the server. */
    public int ping() { return ping; }

    /** ENet round trip time. */
    public int enetRoundTripTime() { EnetClient e = enet; return e == null ? 0 : e.roundTripTime(); }

    public RemoteClient client(int cn) { return clients.get(cn); }

    public Collection<RemoteClient> clients() { return Collections.unmodifiableCollection(clients.values()); }

    /** Client clock in ms (the "totalmillis" used for N_PING). */
    public int totalMillis() { return (int) ((System.nanoTime() - t0) / 1_000_000L) + 1; }

    /** Milliseconds since the current map started (lastmillis - maptime): used as shot / explosion time ids. */
    public int gameMillis() { return totalMillis() - mapStartMillis; }

    // ================================================================== connection

    /**
     * Connects to a server. Returns immediately; progress is reported via the listener.
     *
     * @param name        player name (filtered and truncated to 15 chars like the client)
     * @param team        wanted team, sent as N_SWITCHTEAM after N_WELCOME if it differs from the
     *                    server-assigned team ("" = accept the server's choice)
     * @param playerModel player model index (0 = mr. fixit, 1 = snoutx10k, 2 = ogro, 3 = inky,
     *                    4 = captain cannon, 5 = ironsnout)
     */
    public void connect(String host, int port, String name, String team, int playerModel) throws IOException {
        if (status != Status.DISCONNECTED || enet != null) throw new IllegalStateException("already used");
        this.name = filterText(name, false, false, MAXNAMELEN);
        if (this.name.isEmpty()) this.name = "unnamed";
        this.wantedTeam = team == null ? "" : filterText(team, false, false, MAXTEAMLEN);
        this.team = this.wantedTeam;
        this.playerModel = playerModel;
        InetSocketAddress addr = new InetSocketAddress(InetAddress.getByName(host), port);
        EnetClient e = new EnetClient(new EnetListener());
        enet = e;
        status = Status.CONNECTING;
        e.connect(addr, NUM_CHANNELS, 0);
        e.scheduleRepeating(this::tick, 33);
    }

    /** Graceful disconnect (enet_peer_disconnect with DISC_NONE); {@link SauerListener#disconnected} follows. */
    public void disconnect() {
        EnetClient e = enet;
        if (e != null) e.disconnect(DISC_NONE);
    }

    // ================================================================== ENet glue

    private final class EnetListener implements EnetClient.Listener {
        @Override public void onConnect() {
            status = Status.CONNECTED;
            LOG.debug("enet connected to {}", enet.remoteAddress());
            // engine/client.cpp: throttle() after connect (throttle_interval 5 s, accel 2, decel 2)
            enet.throttleConfigure(5000, 2, 2);
        }

        @Override public void onReceive(int channel, byte[] data) {
            PacketLog.packet(name, "<-", channel, data);
            try {
                switch (channel) {
                    case CHANNEL_POSITIONS -> parsePositions(SauerBuf.wrap(data));
                    case CHANNEL_MESSAGES -> parseMessages(-1, SauerBuf.wrap(data), channel);
                    case CHANNEL_FILES -> receiveFile(SauerBuf.wrap(data));
                    default -> { }
                }
            } catch (RuntimeException ex) {
                LOG.error("error parsing packet on channel {} ({} bytes)", channel, data.length, ex);
            }
        }

        @Override public void onDisconnect(EnetClient.DisconnectReason reason) {
            String msg = switch (reason.cause()) {
                case CONNECT_FAILED -> "could not connect to server";
                case TIMEOUT -> "connection timed out";
                case LOCAL -> "disconnected";
                case ERROR -> "network error";
                case REMOTE -> {
                    String r = Game.disconnectReason(reason.data());
                    yield r != null ? "server network error, disconnecting (" + r + ")" : "server network error, disconnecting";
                }
            };
            int disc = reason.data() >= 0 && reason.data() < DISC_NUM ? reason.data() : DISC_NONE;
            notifyDisconnected(disc, msg);
        }
    }

    private void notifyDisconnected(int disc, String msg) {
        if (disconnectedNotified) return;
        disconnectedNotified = true;
        status = Status.DISCONNECTED;
        clientNum = -1;
        synchronized (msgLock) {
            messages = new SauerBuf(64);
            messageReliable = false;
            sendCrc = sendItems = false;
        }
        LOG.debug("disconnected: {} ({})", msg, disc);
        PacketLog.note(name, "DISCONNECTED disc=" + disc + " msg=" + msg);
        try { listener.disconnected(disc, msg); } catch (RuntimeException e) { LOG.error("listener failed", e); }
    }

    // ================================================================== ticker (client.cpp c2sinfo minus sendpositions)

    private void tick() {
        if (clientNum < 0 || status == Status.DISCONNECTED) return;
        sendMessages();
    }

    private void sendMessages() {
        EnetClient e = enet;
        if (e == null) return;
        SauerBuf p = new SauerBuf(128);
        boolean reliable = false;
        String crcMap = null, itemsMap = null;
        synchronized (msgLock) {
            if (sendCrc) { sendCrc = false; crcMap = mapName; }
            if (sendItems) { sendItems = false; itemsMap = mapName; }
        }
        if (crcMap != null) {
            reliable = true;
            p.putInt(N.MAPCRC);
            p.putString(crcMap);
            Integer crc = crcMap.isEmpty() ? null : safeCrc(crcMap);
            p.putInt(crc == null ? 0 : crc);
        }
        if (itemsMap != null) {
            int mode = gameMode;
            boolean cmode = mCapture(mode) || mCtf(mode) || mCollect(mode);
            if (!mNoItems(mode) || cmode) reliable = true;
            if (!mNoItems(mode)) putItems(p, itemsMap, mode);
            if (cmode) putModeItems(p, itemsMap, mode);
        }
        synchronized (msgLock) {
            if (messages.length() > 0) {
                p.put(messages.array(), 0, messages.length());
                messages = new SauerBuf(256);
                if (messageReliable) reliable = true;
                messageReliable = false;
            }
        }
        int now = totalMillis();
        if (now - lastPing > 250) {
            p.putInt(N.PING);
            p.putInt(now);
            lastPing = now;
        }
        byte[] out = p.toByteArray();
        PacketLog.packet(name, "->", CHANNEL_MESSAGES, out);
        e.send(CHANNEL_MESSAGES, out, reliable ? EnetProtocol.PACKET_FLAG_RELIABLE : 0);
        e.flush();
    }

    private Integer safeCrc(String map) {
        try { return mapData.mapCrc(map); } catch (RuntimeException e) { LOG.warn("map crc provider failed", e); return null; }
    }

    private void putItems(SauerBuf p, String map, int mode) {
        List<MapDataProvider.MapItem> items;
        try { items = mapData.items(map); } catch (RuntimeException e) { items = null; }
        if (items == null) return; // we don't know the map's items: send nothing (like a client without the map)
        p.putInt(N.ITEMLIST);
        boolean noAmmo = mNoAmmo(mode);
        for (MapDataProvider.MapItem it : items) {
            int t = it.type();
            if (t >= I_SHELLS && t <= I_QUAD && (!noAmmo || t < I_SHELLS || t > I_CARTRIDGES)) {
                p.putInt(it.index());
                p.putInt(t);
            }
        }
        p.putInt(-1);
    }

    private void putModeItems(SauerBuf p, String map, int mode) {
        List<MapDataProvider.ModeSpot> spots;
        try { spots = mapData.modeSpots(map, mode); } catch (RuntimeException e) { spots = null; }
        if (spots == null) return;
        // ctf.h / capture.h / collect.h senditems
        p.putInt(mCapture(mode) ? N.BASES : mCtf(mode) ? N.INITFLAGS : N.INITTOKENS);
        p.putInt(spots.size());
        for (MapDataProvider.ModeSpot s : spots) {
            p.putInt(s.teamOrType());
            p.putInt((int) (s.x() * DMF));
            p.putInt((int) (s.y() * DMF));
            p.putInt((int) (s.z() * DMF));
        }
    }

    // ================================================================== message builder (addmsg)

    /** Builder for one client→server message, appended to the batch by {@link #queue()} (client.cpp addmsg). */
    private final class Msg {
        final SauerBuf b = new SauerBuf(32);
        final int type;
        boolean reliable;
        int numi = 1;
        boolean variable;

        Msg(int type) { this.type = type; b.putInt(type); }

        Msg r() { reliable = true; return this; }

        Msg i(int... v) { for (int x : v) b.putInt(x); numi += v.length; return this; }

        Msg s(String str) { b.putString(str); variable = true; return this; }

        Msg f(float v) { b.putFloat(v); variable = true; return this; }

        /** 'v' vector ints: counted like 'i' by addmsg. */
        Msg v(int[] v) { return i(v); }

        boolean queue() {
            int size = N.msgSize(type);
            if (size > 0 && !variable && numi != size)
                throw new IllegalStateException("inconsistent msg size for " + N.name(type) + " (" + numi + " != " + size + ")");
            if (status != Status.PLAYING) {
                LOG.debug("dropping {}: not in game yet", N.name(type));
                return false;
            }
            synchronized (msgLock) {
                if (reliable) messageReliable = true;
                messages.put(b.array(), 0, b.length());
            }
            return true;
        }
    }

    private Msg msg(int type) { return new Msg(type); }

    /** Test hook: removes and returns the queued (not yet flushed) message batch. */
    byte[] takeQueuedMessages() {
        synchronized (msgLock) {
            byte[] b = messages.toByteArray();
            messages = new SauerBuf(256);
            messageReliable = false;
            return b;
        }
    }

    // ================================================================== writer API

    /**
     * Sends our position (client.cpp sendposition) unreliably on channel 0 and flushes. Call ~every 33 ms.
     * Ignored (returns false) unless we have a client number and are alive or editing.
     *
     * @param s own state in sauer units: eye position, yaw/pitch/roll (deg), velocity and falling (units/s),
     *          physstate, current life sequence, move/strafe (-1/0/1), gameclip flag; clientNum is ignored
     */
    public boolean sendPosition(PlayerPosition s) { return sendPosition(s, false); }

    /** Reliable variant of {@link #sendPosition} (sendposition(d, true)). */
    public boolean sendPositionReliable(PlayerPosition s) { return sendPosition(s, true); }

    /**
     * server.cpp N_POS: {@code max(|vel.xy|, |vel.z|) >= 180} marks the client as "exceeded" (speedhack check); unless
     * the server itself pushed it shortly before (hitpush / jumppad) it is disconnected with DISC_MSGERR
     * ("message error"). A real client never gets there (max 130 * 1.3 = 169 u/s); the Minecraft movement
     * occasionally does (sprint-jump momentum, position corrections). Only the reported velocity is limited.
     */
    static final float MAX_REPORTED_SPEED = 170f;

    static PlayerPosition clampVelocity(PlayerPosition s) {
        double h = Math.hypot(s.velX(), s.velY());
        float vz = Math.clamp(s.velZ(), -MAX_REPORTED_SPEED, MAX_REPORTED_SPEED);
        if (h < MAX_REPORTED_SPEED && vz == s.velZ()) return s;
        double k = h >= MAX_REPORTED_SPEED ? MAX_REPORTED_SPEED / h : 1.0;
        return new PlayerPosition(s.clientNum(), s.x(), s.y(), s.z(), s.yaw(), s.pitch(), s.roll(),
                (float) (s.velX() * k), (float) (s.velY() * k), vz, s.fallX(), s.fallY(), s.fallZ(),
                s.physState(), s.lifeSequence(), s.move(), s.strafe(), s.gameClip());
    }

    private boolean sendPosition(PlayerPosition s, boolean reliable) {
        EnetClient e = enet;
        int cn = clientNum;
        if (e == null || cn < 0 || (ownState != CS_ALIVE && ownState != CS_EDITING)) return false;
        s = clampVelocity(s);
        byte[] out = PositionCodec.encode(cn, s);
        if (PacketLog.enabled()) {
            PacketLog.packet(name, "->", CHANNEL_POSITIONS, out);
            PacketLog.note(name, String.format("pos eye=(%.1f %.1f %.1f) vel=(%.0f %.0f %.0f) fall=%.0f phys=%d move=%d strafe=%d ls=%d",
                    s.x(), s.y(), s.z(), s.velX(), s.velY(), s.velZ(), s.fallZ(), s.physState(), s.move(), s.strafe(), s.lifeSequence()));
        }
        e.send(CHANNEL_POSITIONS, out, reliable ? EnetProtocol.PACKET_FLAG_RELIABLE : 0);
        e.flush();
        return true;
    }

    /** N_TEXT: chat message to everyone. */
    public boolean say(String text) { return msg(N.TEXT).r().s(text).queue(); }

    /** N_SAYTEAM: team chat. */
    public boolean sayTeam(String text) { return msg(N.SAYTEAM).r().s(text).queue(); }

    /** N_TRYSPAWN: request respawn while dead. */
    public boolean trySpawn() { return msg(N.TRYSPAWN).r().queue(); }

    /** N_SPAWN: acknowledge a N_SPAWNSTATE (done automatically unless disabled). */
    public boolean spawn(int lifeSequence, int gunSelect) { return msg(N.SPAWN).r().i(lifeSequence, gunSelect).queue(); }

    /** N_GUNSELECT. */
    public boolean gunSelect(int gun) {
        ownGunSelect = gun;
        return msg(N.GUNSELECT).r().i(gun).queue();
    }

    /**
     * N_SHOOT (weapon.cpp shoot / server.cpp N_SHOOT) with id = {@link #gameMillis()}.
     *
     * @param gun  GUN_*
     * @param fromX muzzle origin (world point, also fromY/fromZ; the real client uses the hud gun origin near the eye)
     * @param toX   end point of the shot (world point, also toY/toZ; for hitscan clipped to range / geometry)
     * @param hits victims (empty for projectiles RL/GL, they report hits with {@link #explode})
     * @return the shot id (needed for {@link #explode} of RL/GL projectiles)
     */
    public int shoot(int gun, float fromX, float fromY, float fromZ, float toX, float toY, float toZ, List<Hit> hits) {
        int id = gameMillis();
        shoot(id, gun, fromX, fromY, fromZ, toX, toY, toZ, hits);
        return id;
    }

    /** N_SHOOT with an explicit id (client game time of the shot). */
    public boolean shoot(int id, int gun, float fromX, float fromY, float fromZ, float toX, float toY, float toZ, List<Hit> hits) {
        Msg m = msg(N.SHOOT).r().i(id, gun,
                (int) (fromX * DMF), (int) (fromY * DMF), (int) (fromZ * DMF),
                (int) (toX * DMF), (int) (toY * DMF), (int) (toZ * DMF));
        putHits(m, hits);
        return m.queue();
    }

    /**
     * N_EXPLODE: projectile {@code id} (the id returned by {@link #shoot}) of {@code gun} (GUN_RL / GUN_GL)
     * exploded now ({@code cmillis} = {@link #gameMillis()}), with the damaged players.
     */
    public boolean explode(int gun, int id, List<Hit> hits) { return explode(gameMillis(), gun, id, hits); }

    public boolean explode(int cmillis, int gun, int id, List<Hit> hits) {
        Msg m = msg(N.EXPLODE).r().i(cmillis, gun, id);
        putHits(m, hits);
        return m.queue();
    }

    private static void putHits(Msg m, List<Hit> hits) {
        List<Hit> h = hits == null ? List.of() : hits;
        m.i(h.size());
        for (Hit x : h)
            m.i(x.target(), x.lifeSequence(), (int) (x.dist() * DMF), x.rays(),
                    (int) (x.dirX() * DNF), (int) (x.dirY() * DNF), (int) (x.dirZ() * DNF));
    }

    /** N_SUICIDE. */
    public boolean suicide() { return msg(N.SUICIDE).r().queue(); }

    /** N_ITEMPICKUP: request picking up item entity {@code entityIndex}. */
    public boolean itemPickup(int entityIndex) { return msg(N.ITEMPICKUP).r().i(entityIndex).queue(); }

    /**
     * Teleport like entities.cpp teleporteffects(local): position (unreliable), then reliable N_TELEPORT on
     * channel 0, then flush.
     *
     * @param posAfter our position after teleporting (may be null to skip the position update)
     */
    public boolean teleport(int teleport, int teledest, PlayerPosition posAfter) {
        EnetClient e = enet;
        int cn = clientNum;
        if (e == null || cn < 0) return false;
        if (posAfter != null) sendPosition(posAfter, false);
        SauerBuf p = new SauerBuf(16);
        p.putInt(N.TELEPORT).putInt(cn).putInt(teleport).putInt(teledest);
        e.sendNow(CHANNEL_POSITIONS, p.toByteArray(), EnetProtocol.PACKET_FLAG_RELIABLE);
        return true;
    }

    /** Jumppad like entities.cpp jumppadeffects(local): position, reliable N_JUMPPAD on channel 0, flush. */
    public boolean jumppad(int jumppad, PlayerPosition posAfter) {
        EnetClient e = enet;
        int cn = clientNum;
        if (e == null || cn < 0) return false;
        if (posAfter != null) sendPosition(posAfter, false);
        SauerBuf p = new SauerBuf(16);
        p.putInt(N.JUMPPAD).putInt(cn).putInt(jumppad);
        e.sendNow(CHANNEL_POSITIONS, p.toByteArray(), EnetProtocol.PACKET_FLAG_RELIABLE);
        return true;
    }

    /** N_PING with {@code millis}, appended to the next batch (normally sent automatically every 250 ms). */
    public void ping(int millis) {
        SauerBuf b = new SauerBuf(8).putInt(N.PING).putInt(millis);
        synchronized (msgLock) { messages.put(b.array(), 0, b.length()); }
    }

    /** N_CLIENTPING: report our ping (normally sent automatically on N_PONG). */
    public boolean clientPing(int ping) { return msg(N.CLIENTPING).i(ping).queue(); }

    /** N_MAPCRC (normally sent automatically after N_MAPCHANGE using the {@link MapDataProvider}). */
    public boolean mapCrc(String map, int crc) { return msg(N.MAPCRC).r().s(map).i(crc).queue(); }

    /** N_ITEMLIST: report the map's items (normally automatic when the server lacks them). */
    public boolean itemList(List<MapDataProvider.MapItem> items) {
        Msg m = msg(N.ITEMLIST).r();
        for (MapDataProvider.MapItem it : items) m.i(it.index(), it.type());
        m.i(-1);
        m.variable = true;
        return m.queue();
    }

    /** N_TAUNT. */
    public boolean taunt() { return msg(N.TAUNT).r().queue(); }

    /** N_SOUND: play hardcoded sound S_* for others (unreliable). */
    public boolean sound(int sound) { return msg(N.SOUND).i(sound).queue(); }

    /** N_SWITCHNAME. */
    public boolean switchName(String newName) {
        String n = filterText(newName, false, false, MAXNAMELEN);
        if (n.isEmpty()) n = "unnamed";
        name = n;
        return msg(N.SWITCHNAME).r().s(n).queue();
    }

    /** N_SWITCHTEAM (team modes only; the server answers with N_SETTEAM). */
    public boolean switchTeam(String newTeam) {
        if (clientNum < 0) { wantedTeam = filterText(newTeam, false, false, MAXTEAMLEN); return true; }
        return msg(N.SWITCHTEAM).r().s(newTeam).queue();
    }

    /** N_SWITCHMODEL. */
    public boolean switchModel(int model) {
        playerModel = model;
        return msg(N.SWITCHMODEL).r().i(model).queue();
    }

    /** N_SPECTATOR: set spectator state of {@code cn} (own cn without privileges). */
    public boolean spectator(int cn, boolean spectate) { return msg(N.SPECTATOR).r().i(cn, spectate ? 1 : 0).queue(); }

    /**
     * N_SETMASTER.
     *
     * @param cn   target (own cn to claim/relinquish)
     * @param val  1 = claim / grant, 0 = relinquish / revoke
     * @param hash password hash (hashpassword(cn, sessionid, pwd), Tiger) or "" – hashing is not implemented here
     */
    public boolean setMaster(int cn, int val, String hash) { return msg(N.SETMASTER).r().i(cn, val).s(hash).queue(); }

    /** N_MASTERMODE. */
    public boolean masterMode(int mm) { return msg(N.MASTERMODE).r().i(mm).queue(); }

    /** N_MAPVOTE. */
    public boolean mapVote(String map, int mode) { return msg(N.MAPVOTE).r().s(map).i(mode).queue(); }

    /** N_KICK. */
    public boolean kick(int cn, String reason) { return msg(N.KICK).r().i(cn).s(reason).queue(); }

    /** N_SETTEAM (master): force {@code cn} into {@code team}. */
    public boolean setTeam(int cn, String team) { return msg(N.SETTEAM).r().i(cn).s(team).queue(); }

    /** N_CLEARBANS. */
    public boolean clearBans() { return msg(N.CLEARBANS).r().queue(); }

    /** N_FORCEINTERMISSION. */
    public boolean forceIntermission() { return msg(N.FORCEINTERMISSION).r().queue(); }

    /** N_PAUSEGAME. */
    public boolean pauseGame(boolean pause) { return msg(N.PAUSEGAME).r().i(pause ? 1 : 0).queue(); }

    /** N_GAMESPEED. */
    public boolean gameSpeed(int speed) { return msg(N.GAMESPEED).r().i(speed).queue(); }

    /** N_EDITMODE (coop edit). */
    public boolean editMode(boolean on) {
        if (on) { ownEditState = ownState; ownState = CS_EDITING; }
        else if (ownState == CS_EDITING) ownState = ownEditState;
        return msg(N.EDITMODE).r().i(on ? 1 : 0).queue();
    }

    /** N_CHECKMAPS. */
    public boolean checkMaps() { return msg(N.CHECKMAPS).r().queue(); }

    /** N_SERVCMD. */
    public boolean servCmd(String cmd) { return msg(N.SERVCMD).r().s(cmd).queue(); }

    /** N_TAKEFLAG (ctf): touching flag {@code flag} with its current {@code version}. */
    public boolean takeFlag(int flag, int version) { return msg(N.TAKEFLAG).r().i(flag, version).queue(); }

    /** N_TRYDROPFLAG (ctf). */
    public boolean tryDropFlag() { return msg(N.TRYDROPFLAG).r().queue(); }

    /** N_TAKETOKEN (collect). */
    public boolean takeToken(int id) { return msg(N.TAKETOKEN).r().i(id).queue(); }

    /** N_DEPOSITTOKENS (collect) at base {@code base}. */
    public boolean depositTokens(int base) { return msg(N.DEPOSITTOKENS).r().i(base).queue(); }

    /** N_REPAMMO (capture): replenish ammo at a base. */
    public boolean repAmmo() { return msg(N.REPAMMO).r().queue(); }

    /** N_AUTHTRY. */
    public boolean authTry(String domain, String user) { return msg(N.AUTHTRY).r().s(domain).s(user).queue(); }

    /** N_AUTHANS: answer an auth challenge (sent immediately as its own reliable packet like the client). */
    public boolean authAnswer(String domain, int id, String answer) {
        EnetClient e = enet;
        if (e == null) return false;
        SauerBuf p = new SauerBuf(64);
        p.putInt(N.AUTHANS).putString(domain).putInt(id).putString(answer);
        { byte[] out = p.toByteArray(); PacketLog.packet(name, "->", CHANNEL_MESSAGES, out); e.send(CHANNEL_MESSAGES, out, EnetProtocol.PACKET_FLAG_RELIABLE); }
        return true;
    }

    /** N_ADDBOT (master). */
    public boolean addBot(int skill) { return msg(N.ADDBOT).r().i(skill).queue(); }

    /** N_DELBOT (master). */
    public boolean delBot() { return msg(N.DELBOT).r().queue(); }

    /** N_RECORDDEMO. */
    public boolean recordDemo(int val) { return msg(N.RECORDDEMO).r().i(val).queue(); }

    /** N_STOPDEMO. */
    public boolean stopDemo() { return msg(N.STOPDEMO).r().queue(); }

    /** N_LISTDEMOS. */
    public boolean listDemos() { return msg(N.LISTDEMOS).r().queue(); }

    /** N_GETDEMO. */
    public boolean getDemo(int index, int tag) { return msg(N.GETDEMO).r().i(index, tag).queue(); }

    /** N_GETMAP (coop edit). */
    public boolean getMap() { return msg(N.GETMAP).r().queue(); }

    /** Sends a raw packet (escape hatch). */
    public void sendRaw(int channel, byte[] data, boolean reliable) {
        EnetClient e = enet;
        if (e != null) e.sendNow(channel, data, reliable ? EnetProtocol.PACKET_FLAG_RELIABLE : 0);
    }

    // ================================================================== intro (client.cpp sendintro)

    private void sendIntro() {
        SauerBuf p = new SauerBuf(64);
        p.putInt(N.CONNECT);
        p.putString(name);
        p.putInt(playerModel);
        p.putString(""); // password hash (no password)
        p.putString(""); // auth desc
        p.putString(""); // auth name
        EnetClient e = enet;
        if (e != null) {
            { byte[] out = p.toByteArray(); PacketLog.packet(name, "->", CHANNEL_MESSAGES, out); e.send(CHANNEL_MESSAGES, out, EnetProtocol.PACKET_FLAG_RELIABLE); }
            e.flush();
        }
        status = Status.INTRO_SENT;
    }

    // ================================================================== parsing helpers

    private RemoteClient newClient(int cn) {
        if (cn < 0 || cn > 0xFF + 128) return null;
        if (cn == clientNum) return null; // the own player is tracked separately
        return clients.computeIfAbsent(cn, RemoteClient::new);
    }

    private PlayerState parseState(SauerBuf p) {
        int ls = p.getInt(), health = p.getInt(), maxHealth = p.getInt(), armour = p.getInt(), armourType = p.getInt();
        int gun = clamp(p.getInt(), GUN_FIST, GUN_PISTOL);
        int[] ammo = new int[NUMGUNS];
        ammo[GUN_FIST] = 1;
        for (int i = 0; i < GUN_PISTOL - GUN_SG + 1; i++) ammo[GUN_SG + i] = p.getInt();
        return new PlayerState(ls, health, maxHealth, armour, armourType, gun, ammo);
    }

    private static void applyState(RemoteClient c, PlayerState s) {
        if (c == null) return;
        c.lifeSequence = s.lifeSequence();
        c.health = s.health();
        c.armour = s.armour();
        c.gunSelect = s.gunSelect();
    }

    private static int clamp(int v, int lo, int hi) { return Math.max(lo, Math.min(hi, v)); }

    private static SauerBuf subBuf(SauerBuf p, int len) {
        int n = clamp(len, 0, p.remaining());
        SauerBuf q = SauerBuf.wrap(p.array(), p.position(), n);
        p.position(p.position() + n);
        return q;
    }

    private static float dmf(int v) { return v / DMF; }

    /** stream.cpp/tools.cpp filtertext on a unicode string (cube charset semantics). */
    static String filterText(String src, boolean whitespace, boolean forcespace, int maxLen) {
        if (src == null) return "";
        StringBuilder sb = new StringBuilder();
        int len = 0;
        for (int i = 0; i < src.length(); ) {
            int cp = src.codePointAt(i);
            i += Character.charCount(cp);
            if (cp == '\f') {
                if (i >= src.length()) break;
                i += Character.charCount(src.codePointAt(i));
                continue;
            }
            int c = CubeCharset.uni2cube(cp);
            if (c == 0) continue;
            boolean print = !((c >= 9 && c <= 13) || c == 32); // cubectype: 9-13 and space are CT_SPACE only
            if (!print) {
                if (!whitespace) continue;
                if (forcespace) cp = ' ';
            }
            sb.appendCodePoint(cp);
            if (++len >= maxLen) break;
        }
        return sb.toString();
    }

    private void unknown(int channel, int type, int cn, SauerBuf p) {
        LOG.warn("illegal network message: type {} ({}) on channel {} cn {} at {}/{} – dropping rest of packet: {}",
                type, N.name(type), channel, cn, p.position(), p.length(), p);
        listener.unknownMessage(channel, type, cn);
    }

    // ================================================================== channel 0 (client.cpp parsepositions)

    void parsePositions(SauerBuf p) {
        while (p.remaining() > 0) {
            int type = p.getInt();
            switch (type) {
                case N.DEMOPACKET -> { }
                case N.POS -> {
                    PlayerPosition pos = PositionCodec.decode(p);
                    int cn = pos.clientNum();
                    if (cn == clientNum) continue;
                    RemoteClient d = clients.get(cn);
                    if (d == null || d.lifeSequence < 0 || pos.lifeSequence() != (d.lifeSequence & 1) || d.state == CS_DEAD) continue;
                    if (d.state == CS_LAGGED || d.state == CS_SPAWNING) d.state = CS_ALIVE;
                    listener.position(pos);
                }
                case N.TELEPORT -> {
                    int cn = p.getInt(), tp = p.getInt(), td = p.getInt();
                    RemoteClient d = clients.get(cn);
                    if (d == null || d.lifeSequence < 0 || d.state == CS_DEAD) continue;
                    listener.teleport(cn, tp, td);
                }
                case N.JUMPPAD -> {
                    int cn = p.getInt(), jp = p.getInt();
                    RemoteClient d = clients.get(cn);
                    if (d == null || d.lifeSequence < 0 || d.state == CS_DEAD) continue;
                    listener.jumppad(cn, jp);
                }
                default -> {
                    unknown(CHANNEL_POSITIONS, type, -1, p);
                    return;
                }
            }
        }
    }

    // ================================================================== channel 2 (client.cpp receivefile)

    void receiveFile(SauerBuf p) {
        while (p.remaining() > 0) {
            int type = p.getInt();
            switch (type) {
                case N.DEMOPACKET -> { return; }
                case N.SENDDEMO -> {
                    int tag = p.getInt();
                    listener.sendDemo(tag, p.getBytes(p.remaining()));
                }
                case N.SENDMAP -> {
                    if (!mEdit(gameMode)) return;
                    listener.sendMap(p.getBytes(p.remaining()));
                }
                default -> { }
            }
        }
    }

    // ================================================================== channel 1 (client.cpp parsemessages)

    void parseMessages(int cn, SauerBuf p, int channel) {
        boolean self = cn >= 0 && cn == clientNum;
        while (p.remaining() > 0) {
            int type = p.getInt();
            if (LOG.isTraceEnabled()) LOG.trace("msg {} cn {}", N.name(type), cn);
            switch (type) {
                case N.DEMOPACKET -> { }

                case N.SERVINFO -> {
                    int mycn = p.getInt(), prot = p.getInt();
                    if (prot != N.PROTOCOL_VERSION) {
                        LOG.error("you are using a different game protocol (you: {}, server: {})", N.PROTOCOL_VERSION, prot);
                        listener.connected(mycn, prot, 0, false, "", "");
                        disconnect();
                        return;
                    }
                    int sid = p.getInt();
                    boolean haspwd = p.getInt() > 0;
                    String desc = p.getString(260), auth = p.getString(260);
                    sessionId = sid;
                    clientNum = mycn;
                    serverDescription = desc;
                    serverAuth = auth;
                    sendIntro();
                    listener.connected(mycn, prot, sid, haspwd, desc, auth);
                }

                case N.WELCOME -> {
                    status = Status.PLAYING;
                    listener.welcome();
                }

                case N.PAUSEGAME -> {
                    boolean val = p.getInt() > 0;
                    int by = p.getInt();
                    gamePaused = val;
                    listener.pause(val, by);
                }

                case N.GAMESPEED -> {
                    int val = clamp(p.getInt(), 10, 1000), by = p.getInt();
                    gameSpeed = val;
                    listener.gameSpeed(val, by);
                }

                case N.CLIENT -> {
                    int ccn = p.getInt(), len = p.getUInt();
                    SauerBuf q = subBuf(p, len);
                    parseMessages(ccn, q, channel);
                }

                case N.SOUND -> listener.sound(cn, p.getInt());

                case N.TEXT -> {
                    String text = filterText(p.getString(MAXTRANS), true, true, MAXTRANS);
                    listener.text(cn, text);
                }

                case N.SAYTEAM -> {
                    int tcn = p.getInt();
                    String text = filterText(p.getString(MAXTRANS), true, true, MAXTRANS);
                    listener.sayTeam(tcn, text);
                }

                case N.MAPCHANGE -> {
                    String map = filterText(p.getString(MAXTRANS), false, false, MAXTRANS);
                    int mode = p.getInt();
                    boolean items = p.getInt() != 0;
                    changeMap(map, mode, items);
                    listener.mapChange(map, mode, items);
                }

                case N.FORCEDEATH -> {
                    int fcn = p.getInt();
                    if (fcn == clientNum) ownState = CS_DEAD;
                    else {
                        RemoteClient d = newClient(fcn);
                        if (d != null) d.state = CS_DEAD;
                    }
                    listener.forceDeath(fcn);
                }

                case N.ITEMLIST -> {
                    List<Integer> idx = new ArrayList<>(), types = new ArrayList<>();
                    int n;
                    while ((n = p.getInt()) >= 0 && !p.overread()) {
                        idx.add(n);
                        types.add(p.getInt());
                    }
                    listener.itemList(toArray(idx), toArray(types));
                }

                case N.INITCLIENT -> {
                    int icn = p.getInt();
                    String nm = filterText(p.getString(MAXTRANS), false, false, MAXNAMELEN);
                    if (nm.isEmpty()) nm = "unnamed";
                    String tm = filterText(p.getString(MAXTRANS), false, false, MAXTEAMLEN);
                    int model = p.getInt();
                    RemoteClient d = newClient(icn);
                    boolean isNew = d != null && d.name.isEmpty();
                    if (d != null) {
                        d.name = nm;
                        d.team = tm;
                        d.playerModel = model;
                    }
                    listener.initClient(icn, nm, tm, model, isNew);
                }

                case N.SWITCHNAME -> {
                    String nm = filterText(p.getString(MAXTRANS), false, false, MAXNAMELEN);
                    if (nm.isEmpty()) nm = "unnamed";
                    RemoteClient d = clients.get(cn);
                    if (d != null) d.name = nm;
                    listener.switchName(cn, nm);
                }

                case N.SWITCHMODEL -> {
                    int model = p.getInt();
                    RemoteClient d = clients.get(cn);
                    if (d != null) d.playerModel = model;
                    listener.switchModel(cn, model);
                }

                case N.CDIS -> {
                    int dcn = p.getInt();
                    clients.remove(dcn);
                    listener.clientDisconnect(dcn);
                }

                case N.SPAWN -> {
                    PlayerState s = parseState(p);
                    RemoteClient d = clients.get(cn);
                    if (d != null) {
                        applyState(d, s);
                        d.state = CS_SPAWNING;
                    }
                    listener.spawn(cn, s);
                }

                case N.SPAWNSTATE -> {
                    int scn = p.getInt();
                    PlayerState s = parseState(p);
                    if (scn == clientNum && scn >= 0) {
                        ownState = CS_ALIVE;
                        ownLifeSequence = s.lifeSequence();
                        ownGunSelect = s.gunSelect();
                        ownPlayerState = s;
                        listener.spawnState(scn, s);
                        if (autoSpawnAck) spawn(s.lifeSequence(), s.gunSelect());
                    } else {
                        RemoteClient d = clients.get(scn);
                        if (d != null) {
                            applyState(d, s);
                            d.state = CS_ALIVE;
                            listener.spawnState(scn, s);
                        }
                    }
                }

                case N.SHOTFX -> {
                    int scn = p.getInt(), gun = p.getInt(), id = p.getInt();
                    float fx = dmf(p.getInt()), fy = dmf(p.getInt()), fz = dmf(p.getInt());
                    float tx = dmf(p.getInt()), ty = dmf(p.getInt()), tz = dmf(p.getInt());
                    RemoteClient d = clients.get(scn);
                    if (d != null) d.gunSelect = clamp(gun, GUN_FIST, GUN_PISTOL);
                    listener.shotFx(scn, gun, id, fx, fy, fz, tx, ty, tz);
                }

                case N.EXPLODEFX -> {
                    int ecn = p.getInt(), gun = p.getInt(), id = p.getInt();
                    listener.explodeFx(ecn, gun, id);
                }

                case N.DAMAGE -> {
                    int tcn = p.getInt(), acn = p.getInt(), dmg = p.getInt(), armour = p.getInt(), health = p.getInt();
                    RemoteClient t = clients.get(tcn);
                    if (t != null) { t.armour = armour; t.health = health; }
                    listener.damage(tcn, acn, dmg, armour, health);
                }

                case N.HITPUSH -> {
                    int tcn = p.getInt(), gun = p.getInt(), dmg = p.getInt();
                    float dx = p.getInt() / DNF, dy = p.getInt() / DNF, dz = p.getInt() / DNF;
                    listener.hitPush(tcn, gun, dmg, dx, dy, dz);
                }

                case N.DIED -> {
                    int vcn = p.getInt(), acn = p.getInt(), frags = p.getInt(), tfrags = p.getInt();
                    RemoteClient a = clients.get(acn);
                    if (a != null) a.frags = frags;
                    if (!intermission) {
                        if (vcn == clientNum && vcn >= 0) {
                            if (ownState == CS_EDITING) ownEditState = CS_DEAD;
                            else if (ownState == CS_ALIVE || ownState == CS_LAGGED || ownState == CS_SPAWNING) ownState = CS_DEAD;
                        } else {
                            RemoteClient v = clients.get(vcn);
                            if (v != null) {
                                if (v.state == CS_EDITING) { v.editState = CS_DEAD; v.deaths++; }
                                else if (v.state == CS_ALIVE || v.state == CS_LAGGED || v.state == CS_SPAWNING) { v.state = CS_DEAD; v.deaths++; }
                            }
                        }
                    }
                    listener.died(vcn, acn, frags, tfrags);
                }

                case N.TEAMINFO -> {
                    Map<String, Integer> teams = new LinkedHashMap<>();
                    for (;;) {
                        String t = p.getString(MAXTRANS);
                        if (p.overread() || t.isEmpty()) break;
                        int frags = p.getInt();
                        if (p.overread()) break;
                        teams.put(t, frags);
                    }
                    listener.teamInfo(teams);
                }

                case N.GUNSELECT -> {
                    int gun = clamp(p.getInt(), GUN_FIST, GUN_PISTOL);
                    RemoteClient d = clients.get(cn);
                    if (d != null) d.gunSelect = gun;
                    listener.gunSelect(cn, gun);
                }

                case N.TAUNT -> listener.taunt(cn);

                case N.RESUME -> {
                    for (;;) {
                        int rcn = p.getInt();
                        if (p.overread() || rcn < 0) break;
                        int st = p.getInt(), frags = p.getInt(), flags = p.getInt(), deaths = p.getInt(), quad = p.getInt();
                        PlayerState s = parseState(p);
                        if (rcn == clientNum) {
                            // the real client ignores state/quadmillis/gun/ammo for itself
                            ownLifeSequence = s.lifeSequence();
                        } else {
                            RemoteClient d = newClient(rcn);
                            if (d != null) {
                                d.state = st;
                                d.frags = frags;
                                d.flags = flags;
                                d.deaths = deaths;
                                applyState(d, s);
                            }
                        }
                        listener.resume(rcn, st, frags, flags, deaths, quad, s);
                    }
                }

                case N.ITEMSPAWN -> listener.itemSpawn(p.getInt());

                case N.ITEMACC -> {
                    int i = p.getInt(), icn = p.getInt();
                    listener.itemAcc(i, icn);
                }

                case N.CLIPBOARD -> {
                    int ccn = p.getInt();
                    p.getInt(); // unpacklen
                    int packlen = p.getInt();
                    subBuf(p, Math.max(packlen, 0));
                    listener.editMessage(ccn, type);
                }

                case N.UNDO, N.REDO -> {
                    int ccn = p.getInt();
                    p.getInt(); // unpacklen
                    int packlen = p.getInt();
                    subBuf(p, Math.max(packlen, 0));
                    listener.editMessage(ccn, type);
                }

                case N.EDITF, N.EDITT, N.EDITM, N.FLIP, N.COPY, N.PASTE, N.ROTATE, N.REPLACE, N.DELCUBE, N.EDITVSLOT -> {
                    for (int k = 0; k < 13; k++) p.getInt(); // selinfo o, s, grid, orient, cx, cxs, cy, cys, corner
                    switch (type) {
                        case N.EDITF, N.EDITM -> { p.getInt(); p.getInt(); }
                        case N.ROTATE -> p.getInt();
                        case N.EDITT, N.EDITVSLOT, N.REPLACE -> {
                            p.getInt();
                            p.getInt();
                            if (type == N.REPLACE) p.getInt();
                            if (p.remaining() < 2) return;
                            int extra = p.get() | (p.get() << 8);
                            if (p.remaining() < extra) return;
                            subBuf(p, extra);
                        }
                        default -> { }
                    }
                    listener.editMessage(cn, type);
                }

                case N.REMIP -> listener.editMessage(cn, type);

                case N.EDITENT -> {
                    int i = p.getInt();
                    float x = dmf(p.getInt()), y = dmf(p.getInt()), z = dmf(p.getInt());
                    int etype = p.getInt();
                    int[] attrs = new int[5];
                    for (int k = 0; k < 5; k++) attrs[k] = p.getInt();
                    listener.editEntity(cn, i, x, y, z, etype, attrs);
                }

                case N.EDITVAR -> {
                    int vtype = p.getInt();
                    p.getString(MAXTRANS);
                    switch (vtype) {
                        case 0 -> p.getInt();          // ID_VAR
                        case 1 -> p.getFloat();        // ID_FVAR
                        case 2 -> p.getString(MAXTRANS); // ID_SVAR
                        default -> { }
                    }
                    listener.editMessage(cn, type);
                }

                case N.PONG -> {
                    int sent = p.getInt();
                    int rtt = totalMillis() - sent;
                    ping = (ping * 5 + rtt) / 6;
                    msg(N.CLIENTPING).i(ping).queue();
                    listener.pong(rtt, ping);
                }

                case N.CLIENTPING -> {
                    int pg = p.getInt();
                    RemoteClient d = clients.get(cn);
                    if (d != null) d.ping = pg;
                    listener.clientPing(cn, pg);
                }

                case N.TIMEUP -> {
                    int secs = p.getInt();
                    if (secs <= 0) intermission = true;
                    listener.timeUp(secs);
                }

                case N.SERVMSG -> listener.servMsg(p.getString(MAXTRANS));

                case N.SENDDEMOLIST -> {
                    int demos = p.getInt();
                    List<String> list = new ArrayList<>();
                    for (int i = 0; i < demos; i++) {
                        String d = p.getString(MAXTRANS);
                        if (p.overread()) break;
                        list.add(d);
                    }
                    listener.demoList(list.toArray(new String[0]));
                }

                case N.DEMOPLAYBACK -> {
                    boolean on = p.getInt() != 0;
                    int dcn = p.getInt();
                    if (on) ownState = CS_SPECTATOR;
                    else clients.clear();
                    clientNum = dcn;
                    gamePaused = false;
                    listener.demoPlayback(on, dcn);
                }

                case N.CURRENTMASTER -> {
                    int mm = p.getInt();
                    for (RemoteClient c : clients.values()) c.privilege = PRIV_NONE;
                    ownPrivilege = PRIV_NONE;
                    List<Integer> cns = new ArrayList<>(), privs = new ArrayList<>();
                    int mn;
                    while ((mn = p.getInt()) >= 0 && !p.overread()) {
                        int priv = p.getInt();
                        if (mn == clientNum) ownPrivilege = priv;
                        else {
                            RemoteClient m = newClient(mn);
                            if (m != null) m.privilege = priv;
                        }
                        cns.add(mn);
                        privs.add(priv);
                    }
                    masterMode = mm;
                    listener.currentMaster(mm, toArray(cns), toArray(privs));
                }

                case N.MASTERMODE -> {
                    masterMode = p.getInt();
                    listener.masterMode(masterMode);
                }

                case N.EDITMODE -> {
                    boolean val = p.getInt() != 0;
                    RemoteClient d = clients.get(cn);
                    if (d != null) {
                        if (val) { d.editState = d.state; d.state = CS_EDITING; }
                        else d.state = d.editState;
                    }
                    listener.editMode(cn, val);
                }

                case N.SPECTATOR -> {
                    int sn = p.getInt();
                    boolean val = p.getInt() != 0;
                    if (sn == clientNum && sn >= 0) {
                        if (val) ownState = CS_SPECTATOR;
                        else if (ownState == CS_SPECTATOR) ownState = CS_DEAD;
                    } else {
                        RemoteClient s = newClient(sn);
                        if (s != null) {
                            if (val) s.state = CS_SPECTATOR;
                            else if (s.state == CS_SPECTATOR) s.state = CS_DEAD;
                        }
                    }
                    listener.spectator(sn, val);
                }

                case N.SETTEAM -> {
                    int wn = p.getInt();
                    String t = filterText(p.getString(MAXTRANS), false, false, MAXTEAMLEN);
                    int reason = p.getInt();
                    if (wn == clientNum && wn >= 0) {
                        team = t;
                        if (status == Status.PLAYING && !wantedTeam.isEmpty() && !wantedTeam.equals(t) && reason == -1 && mTeamMode(gameMode)) {
                            String w = wantedTeam;
                            wantedTeam = "";
                            msg(N.SWITCHTEAM).r().s(w).queue();
                        }
                    } else {
                        RemoteClient w = clients.get(wn);
                        if (w != null) w.team = t;
                    }
                    listener.setTeam(wn, t, reason);
                }

                // ---------------------------------------------------------- capture.h
                case N.BASEINFO -> {
                    int base = p.getInt();
                    String owner = p.getString(MAXTRANS), enemy = p.getString(MAXTRANS);
                    int converted = p.getInt(), ammo = p.getInt();
                    listener.baseInfo(base, owner, enemy, converted, ammo);
                }

                case N.BASEREGEN -> {
                    int rcn = p.getInt(), health = p.getInt(), armour = p.getInt(), ammotype = p.getInt(), ammo = p.getInt();
                    listener.baseRegen(rcn, health, armour, ammotype, ammo);
                }

                case N.BASES -> {
                    int numbases = p.getInt();
                    List<SauerListener.BaseState> bases = new ArrayList<>();
                    for (int i = 0; i < numbases; i++) {
                        int ammotype = p.getInt();
                        String owner = p.getString(MAXTRANS), enemy = p.getString(MAXTRANS);
                        int converted = p.getInt(), ammo = p.getInt();
                        bases.add(new SauerListener.BaseState(ammotype, owner, enemy, converted, ammo));
                        if (p.overread()) break;
                    }
                    listener.bases(bases);
                }

                case N.BASESCORE -> {
                    int base = p.getInt();
                    String t = p.getString(MAXTRANS);
                    int total = p.getInt();
                    listener.baseScore(base, t, total);
                }

                case N.REPAMMO -> {
                    int rcn = p.getInt(), ammotype = p.getInt();
                    listener.repAmmo(rcn, ammotype);
                }

                // ---------------------------------------------------------- ctf.h
                case N.INITFLAGS -> {
                    int[] scores = {p.getInt(), p.getInt()};
                    int numflags = p.getInt();
                    boolean hold = mHold(gameMode);
                    List<SauerListener.FlagState> flags = new ArrayList<>();
                    for (int i = 0; i < numflags; i++) {
                        int version = p.getInt(), spawn = p.getInt(), owner = p.getInt(), invis = p.getInt();
                        int dropped = 0, holdteam = -1, holdtime = 0;
                        float dx = 0, dy = 0, dz = 0;
                        if (owner < 0) {
                            dropped = p.getInt();
                            if (dropped != 0) { dx = dmf(p.getInt()); dy = dmf(p.getInt()); dz = dmf(p.getInt()); }
                        }
                        if (hold) {
                            holdteam = p.getInt();
                            if (holdteam >= 0) holdtime = p.getInt() * 100;
                        }
                        if (p.overread()) break;
                        flags.add(new SauerListener.FlagState(version, spawn, owner, invis > 0, dropped != 0, dx, dy, dz, holdteam, holdtime));
                    }
                    listener.initFlags(scores, flags);
                }

                case N.DROPFLAG -> {
                    int ocn = p.getInt(), flag = p.getInt(), version = p.getInt();
                    float x = dmf(p.getInt()), y = dmf(p.getInt()), z = dmf(p.getInt());
                    newClient(ocn);
                    listener.dropFlag(ocn, flag, version, x, y, z);
                }

                case N.SCOREFLAG -> {
                    int ocn = p.getInt(), relayflag = p.getInt(), relayversion = p.getInt(), goalflag = p.getInt(),
                            goalversion = p.getInt(), goalspawn = p.getInt(), t = p.getInt(), score = p.getInt(), oflags = p.getInt();
                    RemoteClient o = newClient(ocn);
                    if (o != null) o.flags = oflags;
                    listener.scoreFlag(ocn, relayflag, relayversion, goalflag, goalversion, goalspawn, t, score, oflags);
                }

                case N.RETURNFLAG -> {
                    int ocn = p.getInt(), flag = p.getInt(), version = p.getInt();
                    newClient(ocn);
                    listener.returnFlag(ocn, flag, version);
                }

                case N.TAKEFLAG -> {
                    int ocn = p.getInt(), flag = p.getInt(), version = p.getInt();
                    newClient(ocn);
                    listener.takeFlag(ocn, flag, version);
                }

                case N.RESETFLAG -> {
                    int flag = p.getInt(), version = p.getInt(), spawnindex = p.getInt(), t = p.getInt(), score = p.getInt();
                    listener.resetFlag(flag, version, spawnindex, t, score);
                }

                case N.INVISFLAG -> {
                    int flag = p.getInt(), invis = p.getInt();
                    listener.invisFlag(flag, invis != 0);
                }

                // ---------------------------------------------------------- collect.h
                case N.INITTOKENS -> {
                    int[] scores = {p.getInt(), p.getInt()};
                    int numtokens = p.getInt();
                    List<SauerListener.TokenState> tokens = new ArrayList<>();
                    for (int i = 0; i < numtokens; i++) {
                        int id = p.getInt(), t = p.getInt(), yaw = p.getInt();
                        float x = dmf(p.getInt()), y = dmf(p.getInt()), z = dmf(p.getInt());
                        if (p.overread()) break;
                        tokens.add(new SauerListener.TokenState(id, t, yaw, x, y, z));
                    }
                    List<Integer> carriers = new ArrayList<>(), carried = new ArrayList<>();
                    for (;;) {
                        int tcn = p.getInt();
                        if (tcn < 0) break;
                        int n = p.getInt();
                        if (p.overread()) break;
                        RemoteClient d = newClient(tcn);
                        if (d != null) d.tokens = n;
                        carriers.add(tcn);
                        carried.add(n);
                    }
                    listener.initTokens(scores, tokens, toArray(carriers), toArray(carried));
                }

                case N.TAKETOKEN -> {
                    int ocn = p.getInt(), id = p.getInt(), total = p.getInt();
                    RemoteClient o = newClient(ocn);
                    if (o != null) o.tokens = total;
                    listener.takeToken(ocn, id, total);
                }

                case N.EXPIRETOKENS -> {
                    List<Integer> ids = new ArrayList<>();
                    for (;;) {
                        int id = p.getInt();
                        if (p.overread() || id < 0) break;
                        ids.add(id);
                    }
                    listener.expireTokens(toArray(ids));
                }

                case N.DROPTOKENS -> {
                    int ocn = p.getInt();
                    newClient(ocn);
                    float x = dmf(p.getInt()), y = dmf(p.getInt()), z = dmf(p.getInt());
                    List<Integer> ids = new ArrayList<>(), teams = new ArrayList<>(), yaws = new ArrayList<>();
                    for (;;) {
                        int id = p.getInt();
                        if (id < 0) break;
                        int t = p.getInt(), yaw = p.getInt();
                        if (p.overread()) break;
                        ids.add(id);
                        teams.add(t);
                        yaws.add(yaw);
                    }
                    listener.dropTokens(ocn, x, y, z, toArray(ids), toArray(teams), toArray(yaws));
                }

                case N.STEALTOKENS -> {
                    int ocn = p.getInt(), t = p.getInt(), basenum = p.getInt(), enemyteam = p.getInt(), score = p.getInt();
                    newClient(ocn);
                    float x = dmf(p.getInt()), y = dmf(p.getInt()), z = dmf(p.getInt());
                    List<Integer> ids = new ArrayList<>(), yaws = new ArrayList<>();
                    for (;;) {
                        int id = p.getInt();
                        if (id < 0) break;
                        int yaw = p.getInt();
                        if (p.overread()) break;
                        ids.add(id);
                        yaws.add(yaw);
                    }
                    listener.stealTokens(ocn, t, basenum, enemyteam, score, x, y, z, toArray(ids), toArray(yaws));
                }

                case N.DEPOSITTOKENS -> {
                    int ocn = p.getInt(), base = p.getInt(), deposited = p.getInt(), t = p.getInt(), score = p.getInt(), flags = p.getInt();
                    RemoteClient o = newClient(ocn);
                    if (o != null) { o.tokens = 0; o.flags = flags; }
                    listener.depositTokens(ocn, base, deposited, t, score, flags);
                }

                // ---------------------------------------------------------- misc
                case N.ANNOUNCE -> listener.announce(p.getInt());

                case N.NEWMAP -> listener.newMap(cn, p.getInt());

                case N.REQAUTH -> listener.reqAuth(p.getString(MAXTRANS));

                case N.AUTHCHAL -> {
                    String desc = p.getString(MAXTRANS);
                    int id = p.getInt();
                    String chal = p.getString(MAXTRANS);
                    listener.authChallenge(desc, id, chal);
                }

                case N.INITAI -> {
                    int bn = p.getInt(), on = p.getInt(), at = p.getInt(), sk = clamp(p.getInt(), 1, 101), pm = p.getInt();
                    String nm = filterText(p.getString(MAXTRANS), false, false, MAXNAMELEN);
                    String tm = filterText(p.getString(MAXTRANS), false, false, MAXTEAMLEN);
                    RemoteClient b = newClient(bn);
                    if (b != null) {
                        b.bot = true;
                        b.ownerNum = on;
                        b.aiType = at;
                        b.skill = sk;
                        b.playerModel = pm;
                        b.name = nm;
                        b.team = tm;
                    }
                    listener.initAi(bn, on, at, sk, pm, nm, tm);
                }

                case N.SERVCMD -> p.getString(MAXTRANS);

                default -> {
                    unknown(channel, type, cn, p);
                    return;
                }
            }
        }
        if (self && LOG.isTraceEnabled()) LOG.trace("parsed own relayed messages");
    }

    /** client.cpp changemapserv + startmap/sendmapinfo + the N_MAPCHANGE item flag handling. */
    private void changeMap(String map, int mode, boolean serverNeedsItems) {
        if (!mMp(mode)) {
            LOG.warn("mode {} ({}) not supported in multiplayer", modeName(mode), mode);
            for (GameMode gm : GAMEMODES) if (mMp(gm.id())) { mode = gm.id(); break; }
        }
        gameMode = mode;
        mapName = map;
        intermission = false;
        mapStartMillis = totalMillis();
        if (ownState == CS_EDITING) ownState = ownEditState;
        if (mDemo(mode)) return;
        synchronized (msgLock) {
            if (status == Status.PLAYING) {
                sendCrc = true;
                sendItems = ownState != CS_SPECTATOR || ownPrivilege != PRIV_NONE;
            }
            if (!serverNeedsItems) sendItems = false;
        }
    }

    private static int[] toArray(List<Integer> l) {
        int[] a = new int[l.size()];
        for (int i = 0; i < a.length; i++) a[i] = l.get(i);
        return a;
    }
}
