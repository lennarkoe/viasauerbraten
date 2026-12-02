package dev.viasauerbraten.bridge.movement;

import dev.viasauerbraten.Coords;
import dev.viasauerbraten.bridge.RemotePlayers;
import dev.viasauerbraten.map.LoadedMap;
import dev.viasauerbraten.map.MapEntities;
import dev.viasauerbraten.proxy.Session;
import dev.viasauerbraten.sauer.Game;
import dev.viasauerbraten.sauer.PlayerPosition;
import dev.viasauerbraten.sauer.SauerClient;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.coordinate.Vec;
import net.minestom.server.entity.Entity;
import net.minestom.server.entity.EntityType;
import net.minestom.server.entity.EquipmentSlot;
import net.minestom.server.entity.LivingEntity;
import net.minestom.server.entity.Player;
import net.minestom.server.entity.PlayerSkin;
import net.minestom.server.color.Color;
import net.minestom.server.component.DataComponents;
import net.minestom.server.item.Material;
import net.minestom.server.entity.metadata.avatar.MannequinMeta;
import net.minestom.server.entity.metadata.display.AbstractDisplayMeta;
import net.minestom.server.entity.metadata.display.TextDisplayMeta;
import net.minestom.server.instance.Instance;
import net.minestom.server.item.ItemStack;
import net.minestom.server.network.player.ResolvableProfile;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiConsumer;

/**
 * Other Sauerbraten clients and bots of one session, rendered as {@link EntityType#MANNEQUIN} entities
 * (player-shaped living entities with a skin and no tab-list entry) that only this session's player sees.
 *
 * <p>Data (names, teams, states) comes from {@link SauerClient#client(int)}; positions from N_POS. The sauer
 * callbacks only update fields; all entity work happens in {@link #tick} on the Minestom thread.
 *
 * <p><b>For gameplay:</b> {@link Remote#entity()} is a {@link LivingEntity} (or null while hidden); equipment
 * set on it with {@link #setEquipment} survives entity re-creation (death/respawn/map change), setting it on the
 * entity directly works until then. {@link #onEntityCreated} notifies about new entities. Death animation:
 * by default played automatically on N_DIED; disable with {@link #setAutoDeathAnimation(boolean)} and call
 * {@link #playDeathAnimation(int)} yourself. Obtain this class via
 * {@code (RemotePlayerTracker) session.get(RemotePlayers.class)}.
 */
public final class RemotePlayerTracker implements RemotePlayers {
    private static final Logger LOG = LoggerFactory.getLogger(RemotePlayerTracker.class);

    /** Mojang default skins (assets minecraft:textures/entity/player/wide/*.png). */
    private static final String[] SKINS = {"steve", "alex", "ari", "efe", "kai", "makena", "noor", "sunny", "zuri"};

    /** Height of the floating name display above the remote player's feet (MC blocks). */
    private static final double NAME_HEIGHT = 3.0;
    /**
     * The display rides the mannequin, so the client positions it at the passenger anchor (entity height
     * 1.8 × scale). Only the difference to the desired name height is added as display translation.
     */
    private static final double NAME_TRANSLATION = NAME_HEIGHT - 1.8 * PhysicsProfile.PLAYER_SCALE;

    /** Positions older than this are not extrapolated further. */
    private static final double MAX_EXTRAPOLATE_S = 0.1;

    private final Session session;
    private final Map<Integer, RemoteImpl> remotes = new ConcurrentHashMap<>();
    private final List<BiConsumer<Remote, LivingEntity>> createdListeners = new CopyOnWriteArrayList<>();
    private volatile boolean autoDeathAnimation = true;
    private Instance currentInstance; // Minestom thread

    RemotePlayerTracker(Session session) { this.session = session; }

    // ================================================================== public API

    @Override public Remote get(int clientNum) { return remotes.get(clientNum); }

    @Override public Collection<? extends Remote> all() { return List.copyOf(remotes.values()); }

    /** If false, N_DIED only hides the entity; call {@link #playDeathAnimation} for an animation. */
    public void setAutoDeathAnimation(boolean on) { autoDeathAnimation = on; }

    /** Plays the MC death animation for {@code cn} (entity tilts over and vanishes after 1 s). Thread-safe. */
    public void playDeathAnimation(int cn) {
        RemoteImpl r = remotes.get(cn);
        if (r != null) r.deathAnim = true;
    }

    /** Persistent equipment (e.g. held weapon) of a remote; applied now and to every re-created entity. Thread-safe. */
    public void setEquipment(int cn, EquipmentSlot slot, ItemStack item) {
        RemoteImpl r = remotes.computeIfAbsent(cn, RemoteImpl::new);
        r.equipment.put(slot, item);
        session.player().scheduleNextTick(p -> {
            LivingEntity e = r.entity;
            if (e != null && !e.isRemoved()) e.setEquipment(slot, item);
        });
    }

    /** Called on the Minestom thread whenever an entity for a remote has been created and spawned. */
    public void onEntityCreated(BiConsumer<Remote, LivingEntity> listener) { createdListeners.add(listener); }

    /** Extrapolated current eye position (sauer units) like the real client's predictplayer. */
    public double[] predictedEye(int cn) {
        RemoteImpl r = remotes.get(cn);
        return r == null ? null : r.predictedEye(System.nanoTime());
    }

    // ================================================================== sauer events (ENet thread)

    void onPosition(PlayerPosition p) {
        RemoteImpl r = remotes.computeIfAbsent(p.clientNum(), RemoteImpl::new);
        r.update(p, System.nanoTime());
    }

    void onSpawn(int cn) {
        RemoteImpl r = remotes.computeIfAbsent(cn, RemoteImpl::new);
        r.hasPos = false; // shown again with the first position of the new life
    }

    void onDied(int cn) {
        RemoteImpl r = remotes.get(cn);
        if (r == null) return;
        r.hasPos = false;
        if (autoDeathAnimation) r.deathAnim = true;
    }

    /** initClient/initAi: a client number may be reused after a disconnect. */
    void onJoin(int cn) {
        RemoteImpl r = remotes.computeIfAbsent(cn, RemoteImpl::new);
        if (r.gone) {
            r.gone = false;
            r.hasPos = false;
            r.pos = null;
            r.equipment.clear();
        }
    }

    void onDisconnect(int cn) {
        RemoteImpl r = remotes.get(cn);
        if (r != null) r.gone = true;
    }

    void onTeleport(int cn, int teledest) {
        RemoteImpl r = remotes.get(cn);
        LoadedMap map = session.map();
        if (r == null || map == null || teledest < 0 || teledest >= map.entities().all().size()) return;
        MapEntities.Ent td = map.entities().get(teledest);
        Pos feet = map.spawnAt(td);
        double[] eye = Coords.mcFeetToEye(feet);
        PlayerPosition old = r.pos;
        PlayerPosition np = new PlayerPosition(cn, (float) eye[0], (float) eye[1], (float) eye[2], td.attr1(),
                old == null ? 0 : old.pitch(), 0, 0, 0, 0, 0, 0, 0, Game.PHYS_FALL,
                old == null ? 0 : old.lifeSequence(), 0, 0, false);
        r.update(np, System.nanoTime());
    }

    void onJumppad(int cn, int jumppad) {
        RemoteImpl r = remotes.get(cn);
        LoadedMap map = session.map();
        PlayerPosition old = r == null ? null : r.pos;
        if (old == null || map == null || jumppad < 0 || jumppad >= map.entities().all().size()) return;
        Vec v = map.entities().get(jumppad).jumppadVelocitySauer();
        r.update(new PlayerPosition(cn, old.x(), old.y(), old.z(), old.yaw(), old.pitch(), old.roll(),
                (float) v.x(), (float) v.y(), (float) v.z(), 0, 0, 0, Game.PHYS_FALL, old.lifeSequence(),
                old.move(), old.strafe(), old.gameClip()), System.nanoTime());
    }

    /** Map change: positions of the old map are meaningless. */
    void onMapChange() {
        for (RemoteImpl r : remotes.values()) { r.hasPos = false; r.pos = null; }
    }

    // ================================================================== Minestom thread

    void tick() {
        Instance inst = session.instance();
        Player viewer = session.player();
        SauerClient sauer = session.sauer();
        if (inst != currentInstance) {
            for (RemoteImpl r : remotes.values()) r.despawn(false);
            currentInstance = inst;
        }
        // pick up clients we have no events for yet (initClient/initAi/resume are tracked by SauerClient)
        for (SauerClient.RemoteClient rc : sauer.clients()) remotes.computeIfAbsent(rc.clientNum(), RemoteImpl::new);
        long now = System.nanoTime();
        for (RemoteImpl r : new ArrayList<>(remotes.values())) {
            SauerClient.RemoteClient rc = sauer.client(r.cn);
            if (r.gone || rc == null) {
                if (r.gone || r.lastUpdate == 0 || now - r.recvNanos > 5_000_000_000L) {
                    r.despawn(false);
                    remotes.remove(r.cn, r);
                    continue;
                }
            }
            if (r.deathAnim) {
                r.deathAnim = false;
                r.despawn(true);
            }
            int st = r.state();
            boolean visible = r.hasPos && r.pos != null && inst != null
                    && (st == Game.CS_ALIVE || st == Game.CS_LAGGED || st == Game.CS_EDITING);
            if (!visible) { r.despawn(false); continue; }
            Pos target = r.renderPos(now);
            if (r.entity == null) r.spawn(inst, viewer, target);
            else {
                r.refreshName();
                r.entity.teleport(target);
            }
        }
    }

    void close() {
        for (RemoteImpl r : remotes.values()) r.despawn(false);
        remotes.clear();
    }

    private NamedTextColor colorFor(String team) {
        SauerClient s = session.sauer();
        if (!Game.mTeamMode(s.gameMode())) return NamedTextColor.WHITE;
        return team != null && team.equals(s.team()) ? NamedTextColor.BLUE : NamedTextColor.RED;
    }

    // ================================================================== team look

    private static final int MATE_RGB = 0x2E6BFF, FOE_RGB = 0xE02424;

    /**
     * Team colours on the body: full leather armour dyed blue (own team) / red (enemy team); in FFA every player
     * gets a stable colour of their own.
     */
    private void applyLook(LivingEntity e, String name, NamedTextColor teamColor) {
        boolean team = Game.mTeamMode(session.sauer().gameMode());
        boolean mate = team && teamColor == NamedTextColor.BLUE;
        int rgb = !team ? java.awt.Color.HSBtoRGB(Math.floorMod(name.hashCode(), 360) / 360f, 0.75f, 0.95f) & 0xFFFFFF
                : mate ? MATE_RGB : FOE_RGB;
        Color dye = new Color(rgb);
        e.setEquipment(EquipmentSlot.HELMET, dyed(Material.LEATHER_HELMET, dye));
        e.setEquipment(EquipmentSlot.CHESTPLATE, dyed(Material.LEATHER_CHESTPLATE, dye));
        e.setEquipment(EquipmentSlot.LEGGINGS, dyed(Material.LEATHER_LEGGINGS, dye));
        e.setEquipment(EquipmentSlot.BOOTS, dyed(Material.LEATHER_BOOTS, dye));
    }

    private static ItemStack dyed(Material m, Color c) {
        return ItemStack.builder(m).set(DataComponents.DYED_COLOR, c).build();
    }

    /**
     * Floating name above a remote player. A text display is a normal world entity, so the client clips it
     * against terrain (unlike a nametag). The vertical billboard makes it turn with the viewer like a nametag.
     */
    private static Entity createNameDisplay(Component text) {
        Entity display = new Entity(EntityType.TEXT_DISPLAY);
        TextDisplayMeta meta = (TextDisplayMeta) display.getEntityMeta();
        meta.setText(text);
        meta.setAlignment(TextDisplayMeta.Alignment.CENTER);
        meta.setBillboardRenderConstraints(AbstractDisplayMeta.BillboardConstraints.VERTICAL);
        meta.setSeeThrough(false);
        meta.setShadow(true);
        meta.setUseDefaultBackground(false);
        meta.setBackgroundColor(0);
        meta.setTranslation(new Vec(0, NAME_TRANSLATION, 0));
        meta.setLineWidth(200);
        meta.setViewRange(4f);
        display.setNoGravity(true);
        display.setHasPhysics(false);
        display.setAutoViewable(false);
        return display;
    }

    // ================================================================== one remote

    final class RemoteImpl implements Remote {
        final int cn;
        volatile PlayerPosition pos;
        volatile long recvNanos;
        volatile long lastUpdate;
        volatile boolean hasPos, deathAnim, gone;
        final Map<EquipmentSlot, ItemStack> equipment = new ConcurrentHashMap<>();
        // Minestom thread only
        LivingEntity entity;
        /** World-space text display above the remote; unlike a nametag it is occluded by terrain. */
        Entity nameDisplay;
        String shownName;
        NamedTextColor shownColor;

        RemoteImpl(int cn) { this.cn = cn; }

        void update(PlayerPosition p, long nanos) {
            pos = p;
            recvNanos = nanos;
            lastUpdate = System.currentTimeMillis();
            hasPos = true;
        }

        private SauerClient.RemoteClient rc() { return session.sauer().client(cn); }

        @Override public int clientNum() { return cn; }
        @Override public String name() { var c = rc(); return c == null ? "" : c.name(); }
        @Override public String team() { var c = rc(); return c == null ? "" : c.team(); }
        int playerModel() { var c = rc(); return c == null ? 0 : c.playerModel(); }
        @Override public int state() { var c = rc(); return c == null ? Game.CS_SPECTATOR : c.state(); }
        @Override public int lifeSequence() { var c = rc(); return c == null ? 0 : c.lifeSequence(); }

        @Override public double[] eye() {
            PlayerPosition p = pos;
            return p == null ? null : new double[]{p.x(), p.y(), p.z()};
        }

        @Override public double[] velocity() {
            PlayerPosition p = pos;
            return p == null ? new double[3] : new double[]{p.velX() + p.fallX(), p.velY() + p.fallY(), p.velZ() + p.fallZ()};
        }

        @Override public float yaw() { PlayerPosition p = pos; return p == null ? 0 : p.yaw(); }
        @Override public float pitch() { PlayerPosition p = pos; return p == null ? 0 : p.pitch(); }
        @Override public long lastUpdate() { return lastUpdate; }
        @Override public Entity entity() { return entity; }

        double[] predictedEye(long now) {
            PlayerPosition p = pos;
            if (p == null) return null;
            double dt = Math.min((now - recvNanos) / 1e9, MAX_EXTRAPOLATE_S);
            double vz = p.velZ() + p.fallZ();
            boolean floor = p.physState() >= Game.PHYS_SLOPE;
            if (floor) vz = 0;
            return new double[]{p.x() + (p.velX() + p.fallX()) * dt, p.y() + (p.velY() + p.fallY()) * dt, p.z() + vz * dt};
        }

        Pos renderPos(long now) {
            PlayerPosition p = pos;
            double[] e = predictedEye(now);
            return Coords.eyeToMcFeet(e[0], e[1], e[2], p.yaw(), p.pitch());
        }

        void refreshName() {
            String n = name();
            NamedTextColor c = colorFor(team());
            if (!n.equals(shownName) || c != shownColor) {
                shownName = n;
                shownColor = c;
                if (nameDisplay != null) {
                    TextDisplayMeta meta = (TextDisplayMeta) nameDisplay.getEntityMeta();
                    meta.setText(Component.text(n, c));
                }
                if (!SauerSkins.available()) applyLook(entity, n, c);
            }
        }

        void spawn(Instance inst, Player viewer, Pos at) {
            LivingEntity e = new LivingEntity(EntityType.MANNEQUIN);
            MannequinMeta meta = (MannequinMeta) e.getEntityMeta();
            String n = name();
            PlayerSkin skin = SauerSkins.available()
                    ? SauerSkins.skin(playerModel(), SauerSkins.tint(team(), session.sauer().team(),
                            Game.mTeamMode(session.sauer().gameMode()), n))
                    : null;
            if (skin != null) {
                meta.setProfile(new ResolvableProfile(skin));
            } else {
                String fallback = SKINS[Math.floorMod(n.hashCode(), SKINS.length)];
                meta.setProfile(new ResolvableProfile(ResolvableProfile.Partial.EMPTY,
                        new PlayerSkin.Patch(Key.key("minecraft", "entity/player/wide/" + fallback))));
            }
            meta.setImmovable(true);
            try { meta.setDescription(null); } catch (RuntimeException ex) { meta.setDescription(Component.empty()); }
            e.getAttribute(net.minestom.server.entity.attribute.Attribute.SCALE).setBaseValue(PhysicsProfile.PLAYER_SCALE);
            e.setNoGravity(true);
            e.setHasPhysics(false);
            e.setCustomNameVisible(false);
            e.setAutoViewable(false);
            entity = e;
            // Text displays are depth-tested by the client, so the name disappears behind walls on its own.
            Entity display = createNameDisplay(Component.text(n, colorFor(team())));
            nameDisplay = display;
            shownName = null;
            refreshName();
            for (var en : equipment.entrySet()) e.setEquipment(en.getKey(), en.getValue());
            e.setInstance(inst, at).thenRun(() -> {
                if (e.isRemoved()) return;
                e.addViewer(viewer);
                display.setInstance(inst, new Pos(at.x(), at.y() + NAME_HEIGHT, at.z())).thenRun(() -> {
                    if (display.isRemoved()) return;
                    display.addViewer(viewer);
                    // Ride the mannequin: the client moves the display with the vehicle, no position lag.
                    e.addPassenger(display);
                });
                for (BiConsumer<Remote, LivingEntity> l : createdListeners) {
                    try { l.accept(this, e); } catch (RuntimeException ex) { LOG.error("entity listener failed", ex); }
                }
            });
        }

        void despawn(boolean animate) {
            Entity d = nameDisplay;
            nameDisplay = null;
            if (d != null && !d.isRemoved()) d.remove();
            LivingEntity e = entity;
            if (e == null) return;
            entity = null;
            if (e.isRemoved()) return;
            if (animate) {
                try { e.kill(); } catch (RuntimeException ex) { LOG.debug("kill failed", ex); }
                e.scheduleRemove(Duration.ofMillis(1000));
            } else e.remove();
        }
    }

    /** For tests: currently spawned entities. */
    List<LivingEntity> entities() {
        List<LivingEntity> out = new ArrayList<>();
        for (RemoteImpl r : remotes.values()) if (r.entity != null) out.add(r.entity);
        return out;
    }
}
