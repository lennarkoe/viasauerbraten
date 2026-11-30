package dev.viasauerbraten.bridge.movement;

import dev.viasauerbraten.Coords;
import dev.viasauerbraten.bridge.LocalPlayer;
import dev.viasauerbraten.bridge.RemotePlayers;
import dev.viasauerbraten.map.LoadedMap;
import dev.viasauerbraten.map.MapEntities;
import dev.viasauerbraten.map.Mat;
import dev.viasauerbraten.proxy.Session;
import dev.viasauerbraten.sauer.Game;
import dev.viasauerbraten.sauer.PlayerPosition;
import dev.viasauerbraten.sauer.SauerClient;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.coordinate.Vec;
import net.minestom.server.entity.Player;
import net.minestom.server.entity.RelativeFlags;
import net.minestom.server.entity.vehicle.PlayerInputs;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

/**
 * The proxied MC player as a Sauerbraten client: samples the MC position every tick, sends N_POS at 30 Hz
 * (extrapolated between the 20 Hz MC samples), places the player at a client-chosen spawn point, handles
 * teleporters, jumppads, death material / falling out of the world and velocity kicks.
 */
public final class LocalMovement implements LocalPlayer {
    private static final Logger LOG = LoggerFactory.getLogger(LocalMovement.class);

    /** Immutable snapshot shared with the sender thread. Sauer units, eye position. */
    record Snapshot(double x, double y, double z, double vx, double vy, double vz, float yaw, float pitch,
                    boolean onGround, int move, int strafe, boolean gameClip, long nanos) {}

    private final Session session;
    private volatile Snapshot snap = new Snapshot(0, 0, 0, 0, 0, 0, 0, 0, true, 0, 0, false, System.nanoTime());

    /** Set when we have placed the player at a spawn point for the current life (positions are sent only then). */
    private volatile boolean placed;
    private volatile boolean pendingSpawn;
    private volatile boolean suicided;

    // Minestom thread only
    private Pos lastPos;
    private long lastNanos;
    private double svx, svy, svz; // smoothed velocity, sauer units/s
    /** Sauer water state of the local player (sauer moves at vel * 0.5 in water). */
    private volatile boolean inWater;
    private int lastPickupType = -1;
    private long lastPickupMillis;
    private long sentCount;

    LocalMovement(Session session) { this.session = session; }

    // ================================================================== LocalPlayer

    @Override public double[] eye() { Snapshot s = snap; return new double[]{s.x, s.y, s.z}; }

    @Override public double[] velocity() { Snapshot s = snap; return new double[]{s.vx, s.vy, s.vz}; }

    @Override public float yaw() { return snap.yaw; }

    @Override public float pitch() { return snap.pitch; }

    @Override public double[] aimDir() {
        Snapshot s = snap;
        double y = Math.toRadians(s.yaw), p = Math.toRadians(s.pitch);
        return new double[]{-Math.sin(y) * Math.cos(p), Math.cos(y) * Math.cos(p), Math.sin(p)};
    }

    @Override public void push(double vx, double vy, double vz) {
        Vec add = SauerFlight.toMc(vx, vy, vz); // blocks/second
        session.player().scheduleNextTick(e -> {
            Player p = (Player) e;
            // relative position/rotation (unchanged) + relative delta: the client ADDS the velocity
            p.teleport(new Pos(0, 0, 0, 0, 0), add.div(20.0), null,
                    RelativeFlags.COORD | RelativeFlags.VIEW | RelativeFlags.DELTA_COORD, false);
            svx += vx; svy += vy; svz += vz;
        });
    }

    /** True while N_POS updates are being sent (alive and placed at a spawn point). */
    public boolean active() { return placed && session.sauer().ownState() == Game.CS_ALIVE; }

    long sentCount() { return sentCount; }

    // ================================================================== sauer events (ENet thread)

    void onSpawnState() { placed = false; suicided = false; pendingSpawn = true; }

    void onOwnDeath() { placed = false; }

    void onMapChange() { placed = false; pendingSpawn = false; }

    void onMapLoaded() {
        PhysicsProfile.apply(session.player());
        lastPos = null;
        // the real client spawns locally at map start; the server's N_SPAWNSTATE normally follows anyway
        if (!placed && session.sauer().ownState() == Game.CS_ALIVE) pendingSpawn = true;
    }

    // ================================================================== Minestom tick

    void tick() {
        Player player = session.player();
        LoadedMap map = session.map();
        SauerClient sauer = session.sauer();
        if (map == null || player.getInstance() != session.instance()) return;
        if (pendingSpawn && map.name().equals(sauer.mapName())) {
            pendingSpawn = false;
            spawn(player, map, sauer);
        }
        sample(player, map, System.nanoTime());
        adjustHeight(player, map);
        climbLadder(player, map);
        Pos fp = player.getPosition();
        if (fp.y() < -48) place(player, fp.withY(-40), Vec.ZERO); // don't fall through the void forever
        if (!placed || sauer.ownState() != Game.CS_ALIVE) return;
        checkTriggers(player, map, sauer);
        checkDeath(map, sauer);
        keepInWorld(player, map);
    }

    /** Shrinks the 2.6-block player to the headroom of stairwells (never below sauer height), see StairHeadroom. */
    private void adjustHeight(Player player, LoadedMap map) {
        var scale = player.getAttribute(net.minestom.server.entity.attribute.Attribute.SCALE);
        double current = scale.getBaseValue() * 1.8;
        double want = StairHeadroom.desiredHeight(map.blocks(), player.getPosition(), current);
        if (Math.abs(want - current) > 0.03) scale.setBaseValue(want / 1.8);
    }

    /** Vanilla ladders climb at a fixed 4 b/s; sauer players walk up rung ladders almost at run speed. */
    static final double LADDER_CLIMB_BPS = 7.0;

    private void climbLadder(Player player, LoadedMap map) {
        Pos p = player.getPosition();
        int x = (int) Math.floor(p.x()), y = (int) Math.floor(p.y()), z = (int) Math.floor(p.z());
        var g = map.blocks();
        boolean onLadder = g.get(x, y, z).compare(net.minestom.server.instance.block.Block.LADDER)
                || g.get(x, y + 1, z).compare(net.minestom.server.instance.block.Block.LADDER);
        if (!onLadder) return;
        PlayerInputs in = player.inputs();
        if (!in.forward() && !in.jump()) return;
        Vec v = player.getVelocity();
        if (v.y() < LADDER_CLIMB_BPS) player.setVelocity(new Vec(v.x(), LADDER_CLIMB_BPS, v.z()));
    }

    private void sample(Player player, LoadedMap map, long now) {
        Pos p = player.getPosition();
        double[] eye = Coords.mcFeetToEye(p);
        if (lastPos != null) {
            double dt = (now - lastNanos) / 1e9;
            if (dt > 0.005) {
                double[] prev = Coords.mcFeetToEye(lastPos);
                double rx = (eye[0] - prev[0]) / dt, ry = (eye[1] - prev[1]) / dt, rz = (eye[2] - prev[2]) / dt;
                if (Math.abs(rx) > 2000 || Math.abs(ry) > 2000 || Math.abs(rz) > 2000) { rx = ry = rz = 0; svx = svy = svz = 0; }
                final double a = 0.6;
                svx += (rx - svx) * a; svy += (ry - svy) * a; svz += (rz - svz) * a;
                lastPos = p;
                lastNanos = now;
            }
        } else {
            lastPos = p;
            lastNanos = now;
            svx = svy = svz = 0;
        }
        PlayerInputs in = player.inputs();
        int move = (in.forward() ? 1 : 0) - (in.backward() ? 1 : 0);
        int strafe = (in.left() ? 1 : 0) - (in.right() ? 1 : 0);
        // physics.cpp moveplayer: water is looked up at o.z + (3*aboveeye - eyeheight)/4
        int mat = map.materialAtSauer(eye[0], eye[1], eye[2] + (3 * Coords.SAUER_ABOVEEYE - Coords.SAUER_EYEHEIGHT) / 4);
        inWater = (mat & Mat.VOLUME) == Mat.WATER;
        PhysicsProfile.applyInputSpeed(player, move, strafe, inWater, player.isOnGround());
        if (player.isSprinting()) player.setSprinting(false); // belt and braces: food level 6 already blocks it
        double fx = eye[0], fy = eye[1], fz = eye[2] - Coords.SAUER_EYEHEIGHT;
        boolean clip = (map.materialAtSauer(fx, fy, fz) & Mat.CLIP) == Mat.GAMECLIP;
        snap = new Snapshot(eye[0], eye[1], eye[2], svx, svy, svz,
                (float) Coords.toSauerYaw(p.yaw()), (float) Coords.toSauerPitch(p.pitch()),
                player.isOnGround(), move, strafe, clip, now);
    }

    /** Builds the N_POS state from the latest snapshot, extrapolated to {@code now} (max 50 ms). */
    PlayerPosition position(long now) {
        Snapshot s = snap;
        double dt = Math.clamp((now - s.nanos) / 1e9, 0, 0.05);
        double x = s.x + s.vx * dt, y = s.y + s.vy * dt, z = s.z + (s.onGround ? 0 : s.vz * dt);
        int phys = s.onGround ? Game.PHYS_FLOOR : Game.PHYS_FALL;
        // like sauer: on the floor everything is in vel; in the air the vertical part is "falling"
        float vz = s.onGround ? (float) s.vz : 0f, fallZ = s.onGround ? 0f : (float) s.vz;
        // in water sauer only moves by vel * 0.5 (moveplayer: d.mul(0.5f)), so a real swimmer reports twice its
        // actual displacement speed; do the same so other clients' prediction matches
        double k = inWater ? 2.0 : 1.0;
        return new PlayerPosition(session.sauer().clientNum(), (float) x, (float) y, (float) z, s.yaw, s.pitch, 0,
                (float) (s.vx * k), (float) (s.vy * k), (float) (vz * k), 0, 0, fallZ, phys, session.sauer().ownLifeSequence(),
                s.move, s.strafe, s.gameClip);
    }

    /** Called by the 30 Hz sender (any thread). */
    void sendTick() {
        if (!placed) return;
        SauerClient sauer = session.sauer();
        if (sauer.ownState() != Game.CS_ALIVE && sauer.ownState() != Game.CS_EDITING) return;
        if (sauer.sendPosition(position(System.nanoTime()))) sentCount++;
    }

    // ================================================================== spawn

    private void spawn(Player player, LoadedMap map, SauerClient sauer) {
        List<SpawnPicker.Other> others = new ArrayList<>();
        RemotePlayers rp = session.get(RemotePlayers.class);
        if (rp != null) for (RemotePlayers.Remote r : rp.all()) {
            double[] e = r.eye();
            if (e != null) others.add(new SpawnPicker.Other(e[0], e[1], e[2], r.state() == Game.CS_ALIVE, r.team()));
        }
        MapEntities.Ent start = SpawnPicker.pick(map.entities(), sauer.gameMode(), sauer.team(), others, ThreadLocalRandom.current());
        Pos target = start != null ? map.spawnAt(start) : map.defaultSpawn();
        LOG.debug("{} spawns at {} ({})", sauer.name(), start == null ? "default" : "playerstart #" + start.index(), target);
        place(player, target, Vec.ZERO);
        placed = true;
        suicided = false;
        sendTick();
    }

    /** Absolute teleport with an absolute velocity (blocks/second); resets the velocity estimate. */
    private void place(Player player, Pos target, Vec velocityBps) {
        player.teleport(target, velocityBps.div(20.0), null, RelativeFlags.NONE, true);
        lastPos = target;
        lastNanos = System.nanoTime();
        double[] sv = Coords.velToSauer(velocityBps.x(), velocityBps.y(), velocityBps.z());
        svx = sv[0]; svy = sv[1]; svz = sv[2];
        double[] eye = Coords.mcFeetToEye(target);
        Snapshot s = snap;
        snap = new Snapshot(eye[0], eye[1], eye[2], svx, svy, svz, (float) Coords.toSauerYaw(target.yaw()),
                (float) Coords.toSauerPitch(target.pitch()), velocityBps.y() == 0, s.move, s.strafe, s.gameClip,
                System.nanoTime());
    }

    // ================================================================== teleporters / jumppads (entities.cpp checkitems)

    private void checkTriggers(Player player, LoadedMap map, SauerClient sauer) {
        Snapshot s = snap;
        double fx = s.x, fy = s.y, fz = s.z - Coords.SAUER_EYEHEIGHT;
        long now = System.currentTimeMillis();
        MapEntities ents = map.entities();
        for (MapEntities.Ent e : ents.teleports()) {
            if (dist(e, fx, fy, fz) >= 16) continue;
            if (lastPickupType == MapEntities.TELEPORT && now - lastPickupMillis < 500) break;
            lastPickupType = MapEntities.TELEPORT;
            lastPickupMillis = now;
            teleport(player, map, sauer, e, s);
            return;
        }
        for (MapEntities.Ent e : ents.jumppads()) {
            if (dist(e, fx, fy, fz) >= 12) continue;
            if (lastPickupType == MapEntities.JUMPPAD && now - lastPickupMillis < 300) break;
            lastPickupType = MapEntities.JUMPPAD;
            lastPickupMillis = now;
            jumppad(player, sauer, e, s);
            return;
        }
    }

    private static double dist(MapEntities.Ent e, double x, double y, double z) {
        Vec o = e.sauerPos();
        double dx = o.x() - x, dy = o.y() - y, dz = o.z() - z;
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    private void teleport(Player player, LoadedMap map, SauerClient sauer, MapEntities.Ent tp, Snapshot s) {
        MapEntities.Ent td = map.entities().teledestFor(tp).orElse(null);
        if (td == null) { LOG.debug("no teleport destination for tag {}", tp.attr1()); return; }
        Pos feet = map.spawnAt(td).withPitch(player.getPosition().pitch());
        Vec vel = Vec.ZERO;
        if (td.teledestKeepsSpeed()) {
            double speed = Math.hypot(s.vx, s.vy);
            double yaw = Math.toRadians(td.attr1());
            vel = Coords.velToMc(-Math.sin(yaw) * speed, Math.cos(yaw) * speed, 0);
        }
        place(player, feet, vel);
        sauer.teleport(tp.index(), td.index(), position(System.nanoTime()));
    }

    private void jumppad(Player player, SauerClient sauer, MapEntities.Ent jp, Snapshot s) {
        Vec v = jp.jumppadVelocitySauer();
        Vec mc = SauerFlight.toMc(v.x(), v.y(), v.z());
        // relative position/rotation, absolute velocity (sauer: d->vel = v; falling = 0)
        player.teleport(new Pos(0, 0, 0, 0, 0), mc.div(20.0), null, RelativeFlags.COORD | RelativeFlags.VIEW, false);
        svx = v.x(); svy = v.y(); svz = v.z();
        snap = new Snapshot(s.x, s.y, s.z, svx, svy, svz, s.yaw, s.pitch, false, s.move, s.strafe, s.gameClip, System.nanoTime());
        sauer.jumppad(jp.index(), position(System.nanoTime()));
    }

    // ================================================================== death zones / world bounds

    private void checkDeath(LoadedMap map, SauerClient sauer) {
        if (suicided) return;
        Snapshot s = snap;
        // physics.cpp moveplayer: material at o.z + (3*aboveeye - eyeheight)/4; suicide if o.z < 0 or MAT_DEATH
        double mz = s.z + (3 * Coords.SAUER_ABOVEEYE - Coords.SAUER_EYEHEIGHT) / 4;
        if (s.z < 0 || map.isDeathAtSauer(s.x, s.y, mz)) {
            suicided = true;
            LOG.debug("{} entered death material / fell out of the world -> suicide", sauer.name());
            sauer.suicide();
        }
    }

    private void keepInWorld(Player player, LoadedMap map) {
        Pos p = player.getPosition();
        double size = map.worldSize() / Coords.SCALE;
        double x = Math.clamp(p.x(), 0.31, size - 0.31), z = Math.clamp(p.z(), 0.31, size - 0.31);
        if (x != p.x() || z != p.z()) place(player, p.withX(x).withZ(z), Vec.ZERO);
    }
}
