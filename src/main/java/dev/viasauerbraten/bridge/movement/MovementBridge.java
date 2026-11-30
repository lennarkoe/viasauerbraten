package dev.viasauerbraten.bridge.movement;

import dev.viasauerbraten.bridge.LocalPlayer;
import dev.viasauerbraten.bridge.RemotePlayers;
import dev.viasauerbraten.proxy.Session;
import dev.viasauerbraten.sauer.PlayerPosition;
import dev.viasauerbraten.sauer.PlayerState;
import dev.viasauerbraten.sauer.SauerListener;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Movement layer of one session (instantiated by the lead via reflection with {@code (Session)}).
 * Registers {@link LocalPlayer} ({@link LocalMovement}) and {@link RemotePlayers} ({@link RemotePlayerTracker}).
 */
public final class MovementBridge implements SauerListener, Session.Bridge {
    /** One shared sender thread for all sessions: N_POS every 33 ms like client.cpp c2sinfo. */
    private static final ScheduledExecutorService SENDER = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "sauer-position-sender");
        t.setDaemon(true);
        return t;
    });

    private final Session session;
    private final LocalMovement local;
    private final RemotePlayerTracker remotes;
    private final ScheduledFuture<?> sender;

    public MovementBridge(Session session) {
        this.session = session;
        this.local = new LocalMovement(session);
        this.remotes = new RemotePlayerTracker(session);
        session.register(LocalPlayer.class, local);
        session.register(RemotePlayers.class, remotes);
        sender = SENDER.scheduleAtFixedRate(() -> {
            try { local.sendTick(); } catch (RuntimeException ignored) { }
        }, 33, 33, TimeUnit.MILLISECONDS);
    }

    public LocalMovement local() { return local; }

    public RemotePlayerTracker remotes() { return remotes; }

    private boolean own(int cn) { return cn == session.sauer().clientNum(); }

    // ================================================================== Session.Bridge

    @Override public void onMapLoaded(Session s) { local.onMapLoaded(); }

    @Override public void tick(Session s) {
        local.tick();
        remotes.tick();
    }

    @Override public void close(Session s) {
        sender.cancel(false);
        s.player().scheduleNextTick(e -> remotes.close());
    }

    // ================================================================== SauerListener

    @Override public void mapChange(String map, int mode, boolean hasItems) {
        local.onMapChange();
        remotes.onMapChange();
    }

    @Override public void spawnState(int clientNum, PlayerState state) {
        if (own(clientNum)) local.onSpawnState();
    }

    @Override public void spawn(int clientNum, PlayerState state) {
        if (!own(clientNum)) remotes.onSpawn(clientNum);
    }

    @Override public void position(PlayerPosition pos) { remotes.onPosition(pos); }

    @Override public void teleport(int clientNum, int teleport, int teledest) {
        if (!own(clientNum)) remotes.onTeleport(clientNum, teledest);
    }

    @Override public void jumppad(int clientNum, int jumppad) {
        if (!own(clientNum)) remotes.onJumppad(clientNum, jumppad);
    }

    @Override public void died(int victim, int actor, int actorFrags, int teamFrags) {
        if (own(victim)) local.onOwnDeath();
        else remotes.onDied(victim);
    }

    @Override public void forceDeath(int clientNum) {
        if (own(clientNum)) local.onOwnDeath();
        else remotes.onDied(clientNum);
    }

    @Override public void spectator(int clientNum, boolean spectating) {
        if (own(clientNum) && spectating) local.onOwnDeath();
    }

    @Override public void initClient(int clientNum, String name, String team, int playerModel, boolean isNew) {
        if (!own(clientNum)) remotes.onJoin(clientNum);
    }

    @Override public void initAi(int clientNum, int owner, int aiType, int skill, int playerModel, String name, String team) {
        remotes.onJoin(clientNum);
    }

    @Override public void clientDisconnect(int clientNum) { remotes.onDisconnect(clientNum); }

    @Override public void disconnected(int discReason, String message) { sender.cancel(false); }
}
