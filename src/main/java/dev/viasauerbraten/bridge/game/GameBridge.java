package dev.viasauerbraten.bridge.game;

import dev.viasauerbraten.Coords;
import dev.viasauerbraten.bridge.LocalPlayer;
import dev.viasauerbraten.bridge.RemotePlayers;
import dev.viasauerbraten.map.LoadedMap;
import dev.viasauerbraten.map.MapEntities;
import dev.viasauerbraten.proxy.Session;
import dev.viasauerbraten.sauer.Game;
import dev.viasauerbraten.sauer.Hit;
import dev.viasauerbraten.sauer.PlayerState;
import dev.viasauerbraten.sauer.SauerClient;
import dev.viasauerbraten.sauer.SauerListener;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.title.Title;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.coordinate.Vec;
import net.minestom.server.entity.Entity;
import net.minestom.server.entity.GameMode;
import net.minestom.server.entity.Player;
import net.minestom.server.entity.PlayerHand;
import net.minestom.server.entity.attribute.Attribute;
import net.minestom.server.entity.attribute.AttributeInstance;
import net.minestom.server.entity.attribute.AttributeModifier;
import net.minestom.server.entity.attribute.AttributeOperation;
import net.minestom.server.event.inventory.InventoryPreClickEvent;
import net.minestom.server.event.item.ItemDropEvent;
import net.minestom.server.event.player.PlayerBlockInteractEvent;
import net.minestom.server.event.player.PlayerChangeHeldSlotEvent;
import net.minestom.server.event.player.PlayerChatEvent;
import net.minestom.server.event.player.PlayerEntityInteractEvent;
import net.minestom.server.event.player.PlayerHandAnimationEvent;
import net.minestom.server.event.player.PlayerInputEvent;
import net.minestom.server.event.player.PlayerStartDiggingEvent;
import net.minestom.server.event.player.PlayerSwapItemEvent;
import net.minestom.server.event.player.PlayerUseItemEvent;
import net.minestom.server.event.player.PlayerUseItemOnBlockEvent;
import net.minestom.server.item.ItemStack;
import net.minestom.server.network.packet.server.play.HitAnimationPacket;
import net.minestom.server.particle.Particle;
import net.minestom.server.potion.Potion;
import net.minestom.server.potion.PotionEffect;
import net.minestom.server.sound.SoundEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;

import static dev.viasauerbraten.sauer.Game.*;

/**
 * Gameplay bridge: weapons, hit detection, projectiles, damage/death/respawn, items, HUD, chat, game modes.
 *
 * <p>Threading: SauerListener callbacks (ENet thread) and Minecraft input events only enqueue work; everything
 * is executed in {@link #tick(Session)} on the Minestom tick, so no further locking is needed.
 *
 * <p>Input mapping: right click (hold) = fire (vanilla repeats use-item every 4 ticks while held), left click =
 * fire one shot (buffered 250 ms), hotbar slot 1..7 = gun 0..6, F (swap hands) = drop flag, jump/click while
 * dead = respawn. Chat goes to sauer; {@code %text} or {@code !t text} = team chat.
 */
public final class GameBridge implements SauerListener, Session.Bridge {
    private static final Logger LOG = LoggerFactory.getLogger(GameBridge.class);
    static final Map<UUID, GameBridge> BY_PLAYER = new ConcurrentHashMap<>();

    private static final AttributeModifier FREEZE = new AttributeModifier("viasauerbraten:dead", -1.0, AttributeOperation.ADD_MULTIPLIED_TOTAL);
    /** Hold detection: vanilla re-sends use-item every 4 ticks while right click is held. */
    static final long HOLD_MS = 350, CLICK_BUFFER_MS = 250;

    private final Session session;
    private final Player player;
    private final SauerClient sauer;
    private final ConcurrentLinkedQueue<Runnable> queue = new ConcurrentLinkedQueue<>();
    private final Random rnd = new Random();
    final FpsState st = new FpsState();
    private final Fx fx;
    private Hud hud; // created on the first onMapLoaded (player in PLAY state)
    private TabBoard tabBoard;
    private volatile boolean ready;
    private final MapItems items;
    private final Modes modes;
    private final Projectiles projs;
    /** Friendly-fire guard: every hit list passes it right before N_SHOOT / N_EXPLODE. */
    final TeamGuard guard;
    /** Own team from the server (N_SETTEAM for our cn: welcome, /team, setteam, autoteam); null = not known yet. */
    private volatile String authTeam;

    // game
    private volatile int mode = Integer.MIN_VALUE;
    private String mapName = "";
    private boolean attached, pendingSpawnItems;
    private final List<Runnable> modeBacklog = new ArrayList<>();
    private int timeLeft = -1;
    private long timeLeftAt;
    private boolean intermission;
    private int frags, deaths, flagsScored;
    private final Map<String, Integer> teamFrags = new HashMap<>();
    private final Map<Integer, String> names = new HashMap<>();

    // weapon timing (sauer game millis)
    private long lastAction = Long.MIN_VALUE / 2;
    private int gunWait;
    private volatile long rightHeldUntil, leftPendingUntil;
    /** Chainsaw: left click toggles it running (vanilla can't report a held left button on air). */
    private volatile boolean sawRunning;

    // life
    private long deathWall;
    private String killedBy;
    private boolean frozen;
    private int lastSpawnSeq = -1;
    private int respawnedCheckTicks = -1;
    private final ItemStack[] hotbar = new ItemStack[7];
    private int tickNo;
    private long lastTickNanos;

    public GameBridge(Session session) {
        this.session = session;
        this.player = session.player();
        this.sauer = session.sauer();
        this.fx = new Fx(player);
        this.items = new MapItems(player);
        this.modes = new Modes(player, new ModesHost());
        this.projs = new Projectiles(player, fx, this::world, this::solidTest);
        this.guard = new TeamGuard(TeamGuard.sauerView(sauer, () -> mode, () -> authTeam), System::currentTimeMillis, this::teamDamageWarning);
        BY_PLAYER.put(player.getUuid(), this);
        GameCommands.registerOnce();
        registerInput();
    }

    void post(Runnable r) { queue.add(r); }

    int selfCn() { return sauer.clientNum(); }

    SauerClient sauer() { return sauer; }

    Player player() { return player; }

    // =================================================================== lifecycle

    @Override public void onMapLoaded(Session s) {
        if (hud == null) hud = new Hud(player);
        if (tabBoard == null) tabBoard = new TabBoard(player);
        ready = true;
        post(() -> {
            LoadedMap m = session.map();
            if (m != null && m.name().equals(mapName)) attach();
            player.getInventory().clear();
            java.util.Arrays.fill(hotbar, null);
            refreshHotbar();
            applyLifeState();
        });
    }

    private void attach() {
        LoadedMap m = session.map();
        if (m == null) return;
        attached = true;
        items.setMap(Game.mNoItems(mode) ? null : m.entities(), session.instance());
        if (pendingSpawnItems) { items.spawnInitial(mode); pendingSpawnItems = false; }
        modes.setup(mode);
        List<Runnable> backlog = new ArrayList<>(modeBacklog);
        modeBacklog.clear();
        backlog.forEach(Runnable::run);
    }

    private void modeEvent(Runnable r) {
        if (attached) r.run(); else modeBacklog.add(r);
    }

    @Override public void tick(Session s) {
        long nowN = System.nanoTime();
        int ms = lastTickNanos == 0 ? 50 : (int) Math.clamp((nowN - lastTickNanos) / 1_000_000L, 0, 200);
        lastTickNanos = nowN;
        if (!ready) return; // player not in PLAY state yet: keep all UI work queued
        Runnable r;
        int guard = 0;
        while ((r = queue.poll()) != null && guard++ < 10000) {
            try { r.run(); } catch (Exception e) { LOG.error("game event failed", e); }
        }
        tickNo++;
        if (sauer.clientNum() < 0) return;
        boolean alive = sauer.ownState() == CS_ALIVE;
        boolean running = !intermission && !sauer.paused();

        if (running && alive && st.quadMillis > 0 && (st.quadMillis -= ms) <= 0) {
            st.quadMillis = 0;
            fx.sound(SoundEvent.BLOCK_BEACON_DEACTIVATE, 1f, 1f);
            chat("\f2quad damage is over");
            refreshHotbar();
        }
        if (running) projs.tick(ms, targets(true), selfCn(), this::localExplode);
        if (running && alive) {
            tryFire();
            refreshHotbar(); // cheap (only changed slots are sent); keeps the chainsaw look in sync
            V3 eye = ownEye();
            if (respawnedCheckTicks >= 0 && respawnedCheckTicks-- == 0) modes.respawned(eye);
            if (respawnedCheckTicks < 0) {
                items.check(Modes.feet(eye), st, i -> sauer.itemPickup(i));
                if (attached) modes.checkItems(eye, st, new Modes.SauerSink() {
                    @Override public void takeFlag(int flag, int version) { sauer.takeFlag(flag, version); }
                    @Override public void takeToken(int id) { sauer.takeToken(id); }
                    @Override public void depositTokens(int base) { sauer.depositTokens(base); }
                    @Override public void repAmmo() { sauer.repAmmo(); }
                });
            }
        }
        modes.follow();
        if (tickNo % 4 == 0) actionBar();
        if (tickNo % 20 == 0) { sidebar(); tab(); bossBar(); }
        if (tickNo % 20 == 5 && sauer.ownState() == CS_DEAD && !intermission) deadTitle(false);
    }

    @Override public void close(Session s) {
        BY_PLAYER.remove(player.getUuid());
        try {
            projs.clear();
            items.close();
            modes.clear();
            if (hud != null) hud.close();
            if (tabBoard != null) tabBoard.clear();
        } catch (Exception e) { LOG.debug("close", e); }
    }

    // =================================================================== input

    private void registerInput() {
        var node = player.eventNode();
        node.addListener(PlayerUseItemEvent.class, e -> { if (e.getHand() == PlayerHand.MAIN) { e.setCancelled(true); trigger(true); } });
        node.addListener(PlayerUseItemOnBlockEvent.class, e -> { if (e.getHand() == PlayerHand.MAIN) trigger(true); });
        node.addListener(PlayerBlockInteractEvent.class, e -> {
            if (e.getHand() == PlayerHand.MAIN) { e.setBlockingItemUse(false); trigger(true); }
        });
        node.addListener(PlayerEntityInteractEvent.class, e -> { if (e.getHand() == PlayerHand.MAIN) trigger(true); });
        node.addListener(PlayerHandAnimationEvent.class, e -> { if (e.getHand() == PlayerHand.MAIN) trigger(false); });
        node.addListener(PlayerStartDiggingEvent.class, e -> e.setCancelled(true));
        node.addListener(PlayerInputEvent.class, e -> { if (e.hasPressedJumpKey()) post(this::requestRespawn); });
        node.addListener(PlayerChangeHeldSlotEvent.class, this::onHeldSlot);
        node.addListener(PlayerSwapItemEvent.class, e -> { e.setCancelled(true); post(this::dropFlag); });
        node.addListener(ItemDropEvent.class, e -> e.setCancelled(true));
        node.addListener(InventoryPreClickEvent.class, e -> e.setCancelled(true));
        node.addListener(PlayerChatEvent.class, e -> {
            e.setCancelled(true);
            String msg = e.getRawMessage();
            post(() -> say(msg));
        });
    }

    /** @param hold right click (repeats while held) vs left click (single buffered shot). */
    private void trigger(boolean hold) {
        long now = System.currentTimeMillis();
        if (hold) rightHeldUntil = now + HOLD_MS;
        else if (st.gunSelect == GUN_FIST && sauer.ownState() == CS_ALIVE) {
            sawRunning = !sawRunning;
            if (!sawRunning) return;
        } else leftPendingUntil = now + CLICK_BUFFER_MS;
        post(() -> {
            if (sauer.ownState() == CS_DEAD) requestRespawn();
            else tryFire();
        });
    }

    private void onHeldSlot(PlayerChangeHeldSlotEvent e) {
        int ns = e.getNewSlot(), os = e.getOldSlot();
        if (sauer.ownState() != CS_ALIVE) return;
        if (usableGun(ns)) {
            post(() -> gunSelect(ns, false));
            return;
        }
        e.setCancelled(true);
        int dir = Math.floorMod(ns - os, 9) <= 4 ? 1 : -1;
        int g = Math.clamp(ns, 0, 6);
        for (int k = 0; k < 7; k++) {
            g = Math.floorMod(g + (k == 0 && ns <= 6 ? 0 : dir), 7);
            if (usableGun(g) && g != os) {
                int target = g;
                post(() -> gunSelect(target, true));
                return;
            }
        }
        post(() -> fx.sound(SoundEvent.BLOCK_DISPENSER_FAIL, 0.6f, 1.2f));
    }

    private boolean usableGun(int slot) { return slot >= 0 && slot <= GUN_PISTOL && (slot == GUN_FIST || st.ammo[slot] > 0); }

    /** weapon.cpp gunselect(). */
    void gunSelect(int gun, boolean moveSlot) {
        if (gun != GUN_FIST) sawRunning = false;
        if (gun != st.gunSelect) {
            sauer.gunSelect(gun);
            fx.sound(SoundEvent.ITEM_ARMOR_EQUIP_IRON, 0.7f, 1.6f);
        }
        st.gunSelect = gun;
        if (moveSlot || player.getHeldSlot() != gun) player.setHeldItemSlot((byte) gun);
        refreshHotbar();
    }

    // =================================================================== shooting

    SauerRay.World world() {
        LoadedMap m = session.map();
        return m == null ? SauerRay.World.EMPTY : SauerRay.of(m.sauer());
    }

    Projectiles.SolidTest solidTest() {
        LoadedMap m = session.map();
        return m == null ? (x, y, z) -> false : (x, y, z) -> m.sauer().isSolidAt(x, y, z) && !Double.isNaN(x);
    }

    V3 ownEye() {
        LocalPlayer lp = session.get(LocalPlayer.class);
        if (lp != null) { double[] e = lp.eye(); if (e != null) return V3.of(e); }
        return V3.of(Coords.mcFeetToEye(player.getPosition()));
    }

    /** Crosshair ray of the Minecraft camera in sauer units: {origin, unit dir}. */
    private V3[] camera() {
        Pos p = player.getPosition();
        // Minestom's eye height is pose based only; the client's camera also scales with the scale attribute
        double eye = player.getEyeHeight() * player.getAttributeValue(net.minestom.server.entity.attribute.Attribute.SCALE);
        double[] o = Coords.toSauer(p.x(), p.y() + eye, p.z());
        Vec d = p.direction();
        double[] sd = Coords.velToSauer(d.x(), d.y(), d.z());
        return new V3[]{V3.of(o), V3.of(sd).safeNormalize()};
    }

    /** weapon.cpp shoot(player1, worldpos). */
    void tryFire() {
        if (sauer.ownState() != CS_ALIVE || intermission || sauer.paused() || !attachedOrInsta()) return;
        long now = sauer.gameMillis();
        if (now - lastAction < gunWait) return;
        gunWait = 0;
        long wall = System.currentTimeMillis();
        if (sawRunning && (st.gunSelect != GUN_FIST || sauer.ownState() != CS_ALIVE)) sawRunning = false;
        boolean attacking = wall < rightHeldUntil || wall < leftPendingUntil || sawRunning;
        if (!attacking) return;
        lastAction = now;
        leftPendingUntil = 0;
        int gun = st.gunSelect;
        if (st.ammo[gun] <= 0) {
            fx.sound(SoundEvent.BLOCK_DISPENSER_FAIL, 0.8f, 1f);
            gunWait = 600;
            gunSelect(st.weaponSwitch(), true);
            return;
        }
        if (gun != GUN_FIST) st.ammo[gun]--;

        V3[] cam = camera();
        SauerRay.World w = world();
        double reach = w.raycube(cam[0], cam[1], 0);
        if (reach < 1) reach = 2048;
        V3 worldPos = cam[1].mul(reach).add(cam[0]);
        V3 from = ownEye();
        boolean quad = st.quadMillis > 0;
        Ballistics.ShotResult r = Ballistics.shoot(gun, from, worldPos, w, targets(false), selfCn(), quad, rnd::nextDouble);

        // kickback (d->vel += dir * kickamount * -2.5)
        LocalPlayer lp = session.get(LocalPlayer.class);
        int kick = Game.gun(gun).kickAmount();
        if (lp != null && kick > 0) {
            V3 dir = worldPos.sub(from).safeNormalize().mul(kick * -2.5);
            lp.push(dir.x(), dir.y(), dir.z());
        }
        int id = (int) now;
        // hard team guard: last point before the hit list leaves the proxy
        List<Hit> hits = guard.guardShoot(gun, r.hits());
        sauer.shoot(id, gun, (float) from.x(), (float) from.y(), (float) from.z(),
                (float) r.to().x(), (float) r.to().y(), (float) r.to().z(), hits);
        if (gun == GUN_RL || gun == GUN_GL) {
            java.util.Set<Integer> enemies = guard.enemies(knownCns());
            if (gun == GUN_RL) projs.rocket(true, selfCn(), id, from, r.to(), quad, session.instance(), enemies);
            else projs.grenade(true, selfCn(), id, from, r.to(), quad, session.instance(), enemies);
        }
        fx.shot(gun, from, r.to(), r.rays(), true);
        if (quad) fx.sound(SoundEvent.BLOCK_BEACON_POWER_SELECT, 0.4f, 2f);
        gunWait = Game.gun(gun).attackDelay();
        showReload(gun, gunWait);
        refreshHotbar();
    }

    /** Reload time as the vanilla item cooldown sweep (ender pearl style) on that gun's hotbar slot. */
    private void showReload(int gun, int millis) {
        int ticks = Math.round(millis / 50f);
        if (ticks < 4) return; // chaingun (100 ms): a 2-tick flicker is just noise
        player.sendPacket(new net.minestom.server.network.packet.server.play.SetCooldownPacket(GameItems.cooldownGroup(gun), ticks));
    }

    private boolean attachedOrInsta() { return attached || session.map() != null; }

    /** Local projectile exploded: N_EXPLODE plus the self push (rocket jump). */
    private void localExplode(int gun, int id, V3 at, List<Hit> hits, Ballistics.Splash self, java.util.Set<Integer> enemiesAtFire) {
        // hard team guard: last point before the hit list leaves the proxy
        sauer.explode(gun, id, guard.guardExplode(gun, id, hits, enemiesAtFire));
        if (self != null) {
            LocalPlayer lp = session.get(LocalPlayer.class);
            V3 push = Ballistics.hitPushVelocity(gun, self.damage(), self.dir(), true);
            if (lp != null) lp.push(push.x(), push.y(), push.z());
        }
    }

    /** Alive potential victims, sauer units (remote eye extrapolated up to 100 ms like the client's prediction). */
    List<Ballistics.Target> targets(boolean includeSelf) {
        List<Ballistics.Target> out = new ArrayList<>();
        if (includeSelf && sauer.ownState() == CS_ALIVE)
            out.add(new Ballistics.Target(selfCn(), sauer.ownLifeSequence(), ownEye(), true));
        RemotePlayers rp = session.get(RemotePlayers.class);
        if (rp == null) return out;
        long now = System.currentTimeMillis();
        for (RemotePlayers.Remote r : rp.all()) {
            if (r.state() != CS_ALIVE || r.clientNum() == selfCn()) continue;
            double[] e = r.eye();
            if (e == null) continue;
            V3 eye = V3.of(e);
            double[] vel = r.velocity();
            double age = Math.clamp((now - r.lastUpdate()) / 1000.0, 0, 0.1);
            if (vel != null) eye = eye.add(new V3(vel[0], vel[1], 0).mul(age));
            // teammates / unknown team: still block rays and projectiles, never in a hit list
            out.add(new Ballistics.Target(r.clientNum(), r.lifeSequence(), eye, guard.isEnemy(r.clientNum())));
        }
        return out;
    }

    /** All clients the protocol layer knows (for the projectile enemy snapshot). */
    private List<Integer> knownCns() {
        List<Integer> cns = new ArrayList<>();
        for (SauerClient.RemoteClient c : sauer.clients()) cns.add(c.clientNum());
        return cns;
    }

    /** Tripwire hit (any thread): tell the player loudly. */
    private void teamDamageWarning(String sauerText) {
        post(() -> {
            chat(sauerText);
            player.showTitle(Title.title(Component.text("TEAM DAMAGE!", NamedTextColor.RED, TextDecoration.BOLD),
                    Component.text("don't shoot your teammates - hits disabled for " + TeamGuard.COOLDOWN_MS / 1000 + "s", NamedTextColor.GOLD),
                    Title.Times.times(Duration.ZERO, Duration.ofSeconds(4), Duration.ofMillis(500))));
            fx.sound(SoundEvent.BLOCK_ANVIL_LAND, 1f, 0.5f);
        });
    }

    private V3 eyeOf(int cn) {
        if (cn == selfCn()) return ownEye();
        RemotePlayers rp = session.get(RemotePlayers.class);
        RemotePlayers.Remote r = rp == null ? null : rp.get(cn);
        return r == null || r.eye() == null ? null : V3.of(r.eye());
    }

    // =================================================================== HUD helpers

    void chat(String sauerText) { player.sendMessage(SauerText.toComponent(sauerText)); }

    String nameOf(int cn) {
        if (cn == selfCn()) return sauer.name();
        SauerClient.RemoteClient c = sauer.client(cn);
        if (c != null && !c.name().isEmpty()) return c.name();
        return names.getOrDefault(cn, "unnamed");
    }

    String teamOf(int cn) {
        if (cn == selfCn()) return sauer.team();
        SauerClient.RemoteClient c = sauer.client(cn);
        return c == null ? "" : c.team();
    }

    boolean teamMode() { return Game.mTeamMode(mode); }

    boolean sameTeam(int cn) { return teamMode() && teamOf(cn).equals(sauer.team()); }

    /** fps.cpp teamcolorname(): own team blue, enemies red (sauer code string). */
    String teamColorName(int cn, String you) {
        String n = cn == selfCn() && you != null ? you : nameOf(cn);
        if (!teamMode()) return n;
        return (sameTeam(cn) ? "\fs\f1" : "\fs\f3") + n + "\fr";
    }

    TextColor nameColor(int cn) {
        if (!teamMode()) return cn == selfCn() ? SauerText.GREEN : NamedTextColor.WHITE;
        return sameTeam(cn) ? SauerText.BLUE : SauerText.RED;
    }

    private void actionBar() {
        int state = sauer.ownState();
        Component c;
        if (state == CS_SPECTATOR) c = Component.text("Spectating - /spectate to join the game", NamedTextColor.GRAY);
        else if (state == CS_DEAD) {
            int wait = respawnWait();
            c = Component.text(wait > 0 ? "Respawn in " + wait + "s" : "Click or jump to respawn", NamedTextColor.YELLOW);
        } else {
            boolean insta = Game.mInsta(mode);
            var b = Component.text();
            if (!insta) {
                b.append(Component.text("❤ " + st.health, st.health <= 25 ? NamedTextColor.RED : NamedTextColor.WHITE));
                if (st.armour > 0) {
                    TextColor ac = st.armourType == A_YELLOW ? NamedTextColor.YELLOW : st.armourType == A_GREEN ? NamedTextColor.GREEN : SauerText.BLUE;
                    b.append(Component.text("   ⛨ " + st.armour, ac));
                }
                b.append(Component.text("   ", NamedTextColor.WHITE));
            }
            GameItems.GunLook g = GameItems.GUNS.get(st.gunSelect);
            b.append(Component.text(g.name(), g.color()));
            if (st.gunSelect != GUN_FIST) b.append(Component.text(" " + st.ammo[st.gunSelect], NamedTextColor.WHITE));
            if (st.quadMillis > 0) b.append(Component.text("   QUAD " + (st.quadMillis + 999) / 1000 + "s", NamedTextColor.LIGHT_PURPLE));
            if (modes.carriesFlag(selfCn())) b.append(Component.text("   ⚑ you have the flag (F = drop)", NamedTextColor.GOLD));
            if (modes.collect() && modes.ownTokens > 0) b.append(Component.text("   ☠ x" + modes.ownTokens, NamedTextColor.GOLD));
            c = b.build();
        }
        hud.actionBar(c);
    }

    private void sidebar() {
        List<Hud.Row> rows = new ArrayList<>();
        hud.title(Component.text(Game.modeName(mode), NamedTextColor.GOLD).append(Component.text(" · " + mapName, NamedTextColor.GRAY)));
        if (teamMode()) {
            Map<String, Integer> ts = teamScores();
            String unit = teamScoreUnit();
            ts.putIfAbsent(sauer.team(), 0);
            ts.entrySet().stream().sorted(Map.Entry.<String, Integer>comparingByValue().reversed()).forEach(en -> {
                boolean mine = en.getKey().equals(sauer.team());
                rows.add(new Hud.Row(Component.text("Team " + en.getKey(), mine ? SauerText.BLUE : SauerText.RED),
                        Component.text(en.getValue() + unit, NamedTextColor.WHITE)));
            });
            rows.add(new Hud.Row(Component.text(" "), null));
        }
        record P(int cn, String name, int frags, int deaths, int flags) {}
        List<P> ps = new ArrayList<>();
        if (sauer.ownState() != CS_SPECTATOR) ps.add(new P(selfCn(), sauer.name(), frags, deaths, flagsScored));
        for (SauerClient.RemoteClient c : sauer.clients()) {
            if (c.state() == CS_SPECTATOR || c.name().isEmpty()) continue;
            ps.add(new P(c.clientNum(), c.name(), c.frags(), c.deaths(), c.flags()));
        }
        ps.sort(Comparator.comparingInt(P::frags).reversed().thenComparingInt(P::deaths));
        boolean showFlags = modes.ctf() || modes.collect();
        for (P p : ps) {
            if (rows.size() >= 15) break;
            Component name = Component.text(p.name, nameColor(p.cn));
            if (p.cn == selfCn()) name = Component.text("▶ ", NamedTextColor.GOLD).append(name);
            rows.add(new Hud.Row(name, Component.text(p.frags + (showFlags ? " / " + p.flags : "") + " / " + p.deaths, NamedTextColor.GRAY)));
        }
        hud.rows(rows);
    }

    /** Team → score as the sauer scoreboard shows it (flags, skulls, base points or frags). */
    private Map<String, Integer> teamScores() {
        Map<String, Integer> ts = new HashMap<>();
        if (modes.ctf() || modes.collect()) {
            ts.put("good", modes.scores[0]);
            ts.put("evil", modes.scores[1]);
        } else if (modes.capture()) {
            ts.putAll(modes.baseScores);
        } else {
            ts.putAll(teamFrags);
        }
        return ts;
    }

    private String teamScoreUnit() {
        if (modes.ctf()) return " flags";
        if (modes.collect()) return " skulls";
        if (modes.capture()) return " pts";
        return " frags";
    }

    /** Sauer-style tab scoreboard: one column per team, spectators separate. */
    private void tabBoard() {
        if (tabBoard == null) return;
        boolean showFlags = modes.ctf() || modes.collect();
        List<TabBoard.Line> players = new ArrayList<>();
        List<TabBoard.Line> specs = new ArrayList<>();
        Map<Integer, String> teamOf = new HashMap<>();
        int self = selfCn();
        TabBoard.Line me = new TabBoard.Line(self, sauer.name(), privColor(sauer.ownPrivilege(), nameColor(self)), true,
                sauer.ownState() == CS_DEAD, frags, flagsScored, deaths, sauer.ping(), showFlags);
        (sauer.ownState() == CS_SPECTATOR ? specs : players).add(me);
        teamOf.put(self, sauer.team());
        for (SauerClient.RemoteClient c : sauer.clients()) {
            if (c.name().isEmpty()) continue;
            TabBoard.Line l = new TabBoard.Line(c.clientNum(), c.name() + (c.isBot() ? " [bot]" : ""),
                    privColor(c.privilege(), nameColor(c.clientNum())), false, c.state() == CS_DEAD,
                    c.frags(), c.flags(), c.deaths(), c.ping(), showFlags);
            (c.state() == CS_SPECTATOR ? specs : players).add(l);
            teamOf.put(c.clientNum(), c.team());
        }
        Comparator<TabBoard.Line> order = Comparator.comparingInt(TabBoard.Line::flags).reversed()
                .thenComparing(Comparator.comparingInt(TabBoard.Line::frags).reversed())
                .thenComparingInt(TabBoard.Line::deaths);
        if (!showFlags) order = Comparator.comparingInt(TabBoard.Line::frags).reversed().thenComparingInt(TabBoard.Line::deaths);

        List<TabBoard.Group> groups = new ArrayList<>();
        if (teamMode()) {
            Map<String, Integer> ts = teamScores();
            for (TabBoard.Line l : players) ts.putIfAbsent(teamOf.get(l.cn()), 0);
            String unit = teamScoreUnit();
            List<Map.Entry<String, Integer>> teams = new ArrayList<>(ts.entrySet());
            teams.sort(Map.Entry.<String, Integer>comparingByValue().reversed().thenComparing(Map.Entry.comparingByKey()));
            for (Map.Entry<String, Integer> t : teams) {
                List<TabBoard.Line> members = new ArrayList<>();
                for (TabBoard.Line l : players) if (t.getKey().equals(teamOf.get(l.cn()))) members.add(l);
                if (members.isEmpty() && !t.getKey().equals(sauer.team())) continue;
                members.sort(order);
                boolean mine = t.getKey().equals(sauer.team());
                Component header = Component.text(t.getKey(), mine ? SauerText.BLUE : SauerText.RED, TextDecoration.BOLD)
                        .append(Component.text(": " + t.getValue() + unit, NamedTextColor.WHITE).decoration(TextDecoration.BOLD, false));
                groups.add(new TabBoard.Group(header, members));
            }
        } else {
            players.sort(order);
            groups.add(new TabBoard.Group(Component.text("frags", NamedTextColor.GOLD, TextDecoration.BOLD), players));
        }
        if (!specs.isEmpty()) {
            specs.sort(Comparator.comparing(TabBoard.Line::name, String.CASE_INSENSITIVE_ORDER));
            groups.add(new TabBoard.Group(Component.text("spectators", NamedTextColor.GRAY, TextDecoration.BOLD), specs));
        }
        tabBoard.update(groups);
    }

    /** Sauer scoreboard colours privileged players: master green, auth purple, admin orange. */
    private static TextColor privColor(int priv, TextColor normal) {
        return switch (priv) {
            case PRIV_MASTER -> NamedTextColor.GREEN;
            case PRIV_AUTH -> NamedTextColor.LIGHT_PURPLE;
            case PRIV_ADMIN -> NamedTextColor.GOLD;
            default -> normal;
        };
    }

    private void tab() {
        Component header = SauerText.toComponent(sauer.serverDescription().isEmpty() ? "Sauerbraten" : sauer.serverDescription())
                .append(Component.text("\n" + mapName + " · " + Game.modeName(mode), NamedTextColor.GRAY));
        int n = 1;
        for (SauerClient.RemoteClient c : sauer.clients()) if (!c.name().isEmpty()) n++;
        Component footer = Component.text("ping " + sauer.ping() + " ms · " + n + " players · frags " + frags + " deaths " + deaths, NamedTextColor.GRAY);
        hud.tab(header, footer);
        tabBoard();
    }

    private int secondsLeft() {
        if (timeLeft < 0) return -1;
        if (sauer.paused()) return timeLeft;
        return Math.max(0, timeLeft - (int) ((System.currentTimeMillis() - timeLeftAt) / 1000));
    }

    private void bossBar() {
        if (timeLeft < 0 || !Game.mTimed(mode)) return;
        hud.time(secondsLeft(), intermission, Game.modeName(mode));
    }

    /** Sauer health/armour → hearts / armour bar. Never lets the client die. */
    private void updateVitals() {
        boolean insta = Game.mInsta(mode);
        double maxHearts = insta ? 2 : Math.max(2, st.maxHealth / 5.0);
        AttributeInstance mh = player.getAttribute(Attribute.MAX_HEALTH);
        if (mh.getBaseValue() != maxHearts) mh.setBaseValue(maxHearts);
        boolean alive = sauer.ownState() == CS_ALIVE;
        float hp = !alive ? 0.5f : insta ? 2f : (float) Math.clamp(st.health / 5.0, 0.5, maxHearts);
        player.setHealth(Math.max(0.5f, hp));
        player.getAttribute(Attribute.ARMOR).setBaseValue(Math.min(20, st.armour / 10.0));
        // food 6 (3 drumsticks): the vanilla client can't sprint (and therefore can't swim) at <= 6;
        // saturation > 0 keeps the bar from jittering
        if (player.getFood() != 6) player.setFood(6);
        if (player.getFoodSaturation() < 5f) player.setFoodSaturation(5f);
    }

    void refreshHotbar() {
        boolean quad = st.quadMillis > 0;
        boolean alive = sauer.ownState() == CS_ALIVE;
        for (int g = 0; g <= GUN_PISTOL; g++) {
            boolean active = g == GUN_FIST && st.gunSelect == GUN_FIST
                    && (sawRunning || System.currentTimeMillis() < rightHeldUntil);
            ItemStack it = alive && (g == GUN_FIST || st.ammo[g] > 0) ? GameItems.gunItem(g, st.ammo[g], quad && g == st.gunSelect, active) : ItemStack.AIR;
            if (!it.equals(hotbar[g])) {
                player.getInventory().setItemStack(g, it);
                hotbar[g] = it;
            }
        }
        if (alive && player.getHeldSlot() != st.gunSelect && st.gunSelect <= GUN_PISTOL) player.setHeldItemSlot((byte) st.gunSelect);
    }

    // =================================================================== life / death

    private void applyLifeState() {
        int s = sauer.ownState();
        if (s == CS_SPECTATOR) {
            unfreeze();
            player.setGameMode(GameMode.SPECTATOR);
        } else {
            if (player.getGameMode() != GameMode.ADVENTURE) player.setGameMode(GameMode.ADVENTURE);
            if (s == CS_DEAD) freeze(); else unfreeze();
        }
        updateVitals();
        refreshHotbar();
    }

    private void freeze() {
        if (frozen) return;
        frozen = true;
        player.getAttribute(Attribute.MOVEMENT_SPEED).addModifier(FREEZE);
        player.getAttribute(Attribute.JUMP_STRENGTH).addModifier(FREEZE);
    }

    private void unfreeze() {
        if (!frozen) return;
        frozen = false;
        player.getAttribute(Attribute.MOVEMENT_SPEED).removeModifier(FREEZE.id());
        player.getAttribute(Attribute.JUMP_STRENGTH).removeModifier(FREEZE.id());
    }

    private void enterDead(String by) {
        deathWall = System.currentTimeMillis();
        killedBy = by;
        rightHeldUntil = leftPendingUntil = 0; sawRunning = false;
        st.quadMillis = 0;
        player.clearEffects();
        applyLifeState();
        deadTitle(true);
    }

    private void deadTitle(boolean fresh) {
        if (intermission) return;
        Component main = killedBy == null ? Component.text("You died", NamedTextColor.RED)
                : killedBy.isEmpty() ? Component.text("You suicided!", NamedTextColor.RED)
                : Component.text("You were fragged by ", NamedTextColor.RED).append(SauerText.toComponent(killedBy, NamedTextColor.RED));
        int wait = respawnWait();
        Component sub = Component.text(wait > 0 ? "respawn in " + wait + "s" : "click or jump to respawn", NamedTextColor.GRAY);
        player.showTitle(Title.title(main, sub, Title.Times.times(fresh ? Duration.ofMillis(100) : Duration.ZERO, Duration.ofMillis(1500), Duration.ofMillis(300))));
    }

    /** clientmode respawnwait(): seconds to wait before N_TRYSPAWN is accepted. */
    int respawnWait() {
        int secs;
        if (Game.mCtf(mode)) secs = Game.mEfficiency(mode) || !Game.mProtect(mode) ? Modes.CTF_RESPAWNSECS : 0;
        else if (Game.mCapture(mode)) secs = Game.mRegenCapture(mode) ? 0 : 5;
        else if (Game.mCollect(mode)) secs = 5;
        else secs = 0;
        if (secs == 0) return 0;
        return (int) Math.max(0, secs - (System.currentTimeMillis() - deathWall) / 1000);
    }

    /** fps.cpp respawn() / respawnself(). */
    void requestRespawn() {
        if (sauer.ownState() != CS_DEAD || intermission || sauer.paused()) return;
        if (respawnWait() > 0) return;
        int seq = (sauer.ownLifeSequence() << 16) | ((sauer.gameMillis() / 1000) & 0xFFFF);
        if (seq != lastSpawnSeq) {
            sauer.trySpawn();
            lastSpawnSeq = seq;
        }
    }

    void dropFlag() { if (Game.mCtf(mode) && modes.carriesFlag(selfCn())) sauer.tryDropFlag(); }

    // =================================================================== SauerListener: map / game

    private volatile long welcomeAt;

    @Override public void connected(int clientNum, int protocol, int sessionId, boolean hasPassword, String description, String authDomain) {
        authTeam = null; // new connection: wait for the server's N_SETTEAM
    }

    @Override public void disconnected(int discReason, String message) { authTeam = null; }

    @Override public void welcome() {
        welcomeAt = System.currentTimeMillis();
        post(() -> chat("\f2connected to " + sauer.serverDescription()));
    }

    @Override public void mapChange(String map, int mode, boolean hasItems) {
        post(() -> {
            this.mode = mode;
            this.mapName = map;
            intermission = false;
            attached = false;
            modeBacklog.clear();
            projs.clear();
            items.setMap(null, null);
            items.reset();
            modes.clear();
            pendingSpawnItems = hasItems;
            teamFrags.clear();
            frags = deaths = flagsScored = 0;
            timeLeft = -1;
            hud.resetTime();
            lastAction = Long.MIN_VALUE / 2;
            gunWait = 0;
            player.clearTitle();
            chat("\f2game mode is " + Game.modeName(mode) + " on map " + map);
            LoadedMap m = session.map();
            if (m != null && m.name().equals(map)) attach();
        });
    }

    @Override public void itemList(int[] idx, int[] types) {
        post(() -> { for (int i : idx) items.setSpawned(i, true); });
    }

    @Override public void timeUp(int secs) {
        post(() -> {
            if (secs > 0) {
                timeLeft = secs;
                timeLeftAt = System.currentTimeMillis();
                if (secs <= 60 && secs % 60 == 0 || secs == 30) chat("\f2" + (secs >= 60 ? secs / 60 + " minute" + (secs >= 120 ? "s" : "") : secs + " seconds") + " remaining");
            } else {
                intermission = true;
                timeLeft = 0;
                rightHeldUntil = leftPendingUntil = 0; sawRunning = false;
                chat("\f2intermission:");
                chat("\f2game has ended!");
                if (Game.mCtf(mode)) chat("\f2player frags: " + frags + ", flags: " + flagsScored + ", deaths: " + deaths);
                else if (Game.mCollect(mode)) chat("\f2player frags: " + frags + ", skulls: " + flagsScored + ", deaths: " + deaths);
                else chat("\f2player frags: " + frags + ", deaths: " + deaths);
                finalScores();
                player.showTitle(Title.title(Component.text("Intermission", NamedTextColor.GOLD), Component.text("game has ended", NamedTextColor.GRAY),
                        Title.Times.times(Duration.ofMillis(200), Duration.ofSeconds(8), Duration.ofMillis(500))));
                fx.sound(SoundEvent.UI_TOAST_CHALLENGE_COMPLETE, 1f, 1f);
            }
            bossBar();
        });
    }

    private void finalScores() {
        sidebar();
        record P(String name, TextColor color, int frags, int deaths) {}
        List<P> ps = new ArrayList<>();
        if (sauer.ownState() != CS_SPECTATOR) ps.add(new P(sauer.name(), nameColor(selfCn()), frags, deaths));
        for (SauerClient.RemoteClient c : sauer.clients())
            if (c.state() != CS_SPECTATOR && !c.name().isEmpty()) ps.add(new P(c.name(), nameColor(c.clientNum()), c.frags(), c.deaths()));
        ps.sort(Comparator.comparingInt(P::frags).reversed());
        player.sendMessage(Component.text("---- final scores ----", NamedTextColor.GOLD));
        if (teamMode()) {
            String t = modes.ctf() ? "good " + modes.scores[0] + " : " + modes.scores[1] + " evil"
                    : modes.collect() ? "good " + modes.scores[0] + " : " + modes.scores[1] + " evil"
                    : modes.capture() ? modes.baseScores.toString() : teamFrags.toString();
            player.sendMessage(Component.text("teams: " + t, NamedTextColor.YELLOW));
        }
        int rank = 1;
        for (P p : ps) player.sendMessage(Component.text(rank++ + ". ", NamedTextColor.GRAY).append(Component.text(p.name, p.color))
                .append(Component.text("  frags " + p.frags + "  deaths " + p.deaths, NamedTextColor.GRAY)));
    }

    @Override public void pause(boolean paused, int by) {
        post(() -> chat("\f2" + (by >= 0 ? nameOf(by) : "server") + (paused ? " paused" : " resumed") + " the game"));
    }

    @Override public void gameSpeed(int speed, int by) {
        post(() -> chat("\f2" + (by >= 0 ? nameOf(by) : "server") + " set gamespeed to " + speed));
    }

    @Override public void teamInfo(Map<String, Integer> tf) { post(() -> { teamFrags.clear(); teamFrags.putAll(tf); }); }

    @Override public void servMsg(String text) { post(() -> player.sendMessage(SauerText.toComponent(text))); }

    @Override public void announce(int type) {
        post(() -> {
            if (type == I_QUAD) { chat("\f2quad damage will spawn in 10 seconds!"); fx.sound(SoundEvent.BLOCK_BEACON_POWER_SELECT, 1f, 0.8f); }
            else if (type == I_BOOST) { chat("\f2+10 health will spawn in 10 seconds!"); fx.sound(SoundEvent.BLOCK_NOTE_BLOCK_PLING, 1f, 1f); }
        });
    }

    // =================================================================== clients / chat

    @Override public void initClient(int cn, String name, String team, int model, boolean isNew0) {
        // the initial N_INITCLIENT burst right after connecting is not a "join"
        boolean isNew = isNew0 && System.currentTimeMillis() - welcomeAt > 2000;
        post(() -> {
            String old = names.put(cn, name);
            if (isNew) chat("\f0join:\f7 " + name);
            else if (old != null && !old.equals(name)) chat(old + " is now known as " + name);
        });
    }

    @Override public void initAi(int cn, int owner, int type, int skill, int model, String name, String team) {
        post(() -> { if (names.put(cn, name) == null) chat("\f4bot " + name + " (skill " + skill + ") joined team " + team); });
    }

    @Override public void clientDisconnect(int cn) {
        post(() -> {
            String n = names.remove(cn);
            if (n != null) chat("\f4leave:\f7 " + n);
            projs.removeOwner(cn);
        });
    }

    @Override public void switchName(int cn, String name) {
        post(() -> {
            String old = names.put(cn, name);
            chat("\f2" + (old == null ? "someone" : old) + " is now known as " + name);
        });
    }

    @Override public void setTeam(int cn, String team, int reason) {
        if (cn >= 0 && cn == sauer.clientNum()) {
            authTeam = team; // synchronously on the ENet thread: the guard sees team switches immediately
            LOG.info("[{}] own team is now '{}' (reason {})", sauer.name(), team, reason);
        }
        post(() -> {
            if (reason == 0 || reason == 1) chat("\f2" + (cn == selfCn() ? "you" : nameOf(cn)) + (reason == 0 ? " switched to team " : " forced to team ") + team);
        });
    }

    @Override public void spectator(int cn, boolean on) {
        post(() -> {
            if (cn == selfCn()) {
                if (on) { applyLifeState(); chat("\f2you are now a spectator"); }
                else { deathWall = 0; killedBy = null; applyLifeState(); chat("\f2you left spectator mode - click to spawn"); }
            }
        });
    }

    @Override public void text(int cn, String text) {
        post(() -> player.sendMessage(Component.text(nameOf(cn), nameColor(cn)).append(Component.text(": ", NamedTextColor.WHITE))
                .append(Component.text(text, SauerText.GREEN))));
    }

    @Override public void sayTeam(int cn, String text) {
        post(() -> player.sendMessage(Component.text("[team] ", SauerText.COLOR8).append(Component.text(nameOf(cn), nameColor(cn)))
                .append(Component.text(": ", NamedTextColor.WHITE)).append(Component.text(text, SauerText.COLOR8))));
    }

    /** MC chat → N_TEXT / N_SAYTEAM (%text or "!t text" = team chat). */
    void say(String raw) {
        String msg = raw.strip();
        if (msg.isEmpty()) return;
        boolean team = false;
        if (msg.startsWith("%")) { team = true; msg = msg.substring(1).strip(); }
        else if (msg.startsWith("!t ")) { team = true; msg = msg.substring(3).strip(); }
        if (msg.isEmpty()) return;
        if (team) {
            sauer.sayTeam(msg);
            player.sendMessage(Component.text("[" + (sauer.ownState() == CS_SPECTATOR ? "spec" : "team") + "] ", SauerText.COLOR8)
                    .append(Component.text(sauer.name(), nameColor(selfCn()))).append(Component.text(": ", NamedTextColor.WHITE))
                    .append(Component.text(msg, SauerText.COLOR8)));
        } else {
            sauer.say(msg);
            player.sendMessage(Component.text(sauer.name(), nameColor(selfCn())).append(Component.text(": ", NamedTextColor.WHITE))
                    .append(Component.text(msg, SauerText.GREEN)));
        }
    }

    @Override public void taunt(int cn) {
        post(() -> { V3 e = eyeOf(cn); if (e != null) fx.sound(SoundEvent.ENTITY_VILLAGER_NO, e, 1f, 0.8f); });
    }

    @Override public void sound(int cn, int sound) {
        post(() -> {
            V3 e = eyeOf(cn);
            if (e == null) return;
            switch (sound) {
                case 0 -> fx.sound(SoundEvent.ENTITY_PLAYER_SMALL_FALL, e, 0.4f, 1.4f); // S_JUMP
                case 1 -> fx.sound(SoundEvent.ENTITY_PLAYER_SMALL_FALL, e, 0.5f, 0.9f); // S_LAND
                case 15 -> fx.sound(SoundEvent.BLOCK_DISPENSER_FAIL, e, 0.5f, 1f); // S_NOAMMO
                default -> { }
            }
        });
    }

    // =================================================================== combat

    @Override public void shotFx(int cn, int gun, int id, float fx0, float fy0, float fz0, float tx, float ty, float tz) {
        if (cn == selfCn()) return;
        post(() -> {
            V3 from = new V3(fx0, fy0, fz0), to = new V3(tx, ty, tz);
            switch (gun) {
                case GUN_RL -> { projs.rocket(false, cn, id, from, to, false, session.instance()); fx.shot(gun, from, to, List.of(to)); }
                case GUN_GL -> { projs.grenade(false, cn, id, from, to, false, session.instance()); fx.shot(gun, from, to, List.of(to)); }
                case GUN_SG -> {
                    List<V3> rays = new ArrayList<>();
                    SauerRay.World w = world();
                    GunInfo g = Game.gun(GUN_SG);
                    for (int i = 0; i < g.rays(); i++) rays.add(SauerRay.offsetRay(w, from, to, g.spread(), g.range(), rnd::nextDouble));
                    fx.shot(gun, from, to, rays);
                }
                default -> fx.shot(gun, from, to, List.of(to));
            }
        });
    }

    @Override public void explodeFx(int cn, int gun, int id) {
        if (cn == selfCn()) return;
        post(() -> projs.explodeRemote(cn, gun, id));
    }

    @Override public void damage(int target, int actor, int dmg, int armour, int health) {
        guard.onDamage(target, actor, dmg, health); // synchronously: teams as they are right now
        post(() -> {
            if (target == selfCn()) {
                st.armour = armour;
                st.health = health;
                float yaw = 0;
                V3 a = actor != target ? eyeOf(actor) : null;
                if (a != null) {
                    Pos p = player.getPosition();
                    Vec av = Fx.mc(a);
                    yaw = (float) (Math.toDegrees(Math.atan2(av.z() - p.z(), av.x() - p.x())) - p.yaw());
                }
                player.sendPacket(new HitAnimationPacket(player.getEntityId(), yaw));
                fx.sound(SoundEvent.ENTITY_PLAYER_HURT, 1f, 1f);
                updateVitals();
            } else {
                RemotePlayers rp = session.get(RemotePlayers.class);
                RemotePlayers.Remote r = rp == null ? null : rp.get(target);
                Entity e = r == null ? null : r.entity();
                if (e != null) player.sendPacket(new HitAnimationPacket(e.getEntityId(), 0f));
                V3 eye = eyeOf(target);
                if (eye != null) {
                    fx.particle(Particle.DAMAGE_INDICATOR, eye.withZ(eye.z() - 5), 0.2, 0.1f, Math.max(1, dmg / 10));
                    fx.sound(SoundEvent.ENTITY_PLAYER_HURT, eye, 1f, 1f);
                }
                if (actor == selfCn()) fx.sound(SoundEvent.ENTITY_ARROW_HIT_PLAYER, 0.5f, 1.2f);
            }
        });
    }

    @Override public void hitPush(int target, int gun, int dmg, float dx, float dy, float dz) {
        if (target != selfCn()) return;
        post(() -> {
            if (gun < 0 || gun >= NUMGUNS) return;
            LocalPlayer lp = session.get(LocalPlayer.class);
            if (lp == null) return;
            int deadpush = st.health <= 0 ? 2 : 1;
            V3 v = Ballistics.hitPushVelocity(gun, dmg * deadpush, new V3(dx, dy, dz), false);
            lp.push(v.x(), v.y(), v.z());
        });
    }

    @Override public void died(int victim, int actor, int actorFrags, int tf) {
        guard.onDied(victim, actor); // synchronously: teams as they are right now
        boolean interm = sauer.intermission();
        post(() -> {
            int self = selfCn();
            if (actor == self) frags = actorFrags;
            if (teamMode() && actor >= 0) teamFrags.put(teamOf(actor), tf);
            if (interm) return;
            String dname = teamColorName(victim, "you"), aname = teamColorName(actor, "you");
            if (victim == actor) chat("\f2" + dname + " suicided" + (victim == self ? "!" : ""));
            else if (teamMode() && teamOf(victim).equals(teamOf(actor))) {
                if (actor == self) chat("\f6" + aname + " fragged a teammate (" + dname + ")");
                else if (victim == self) chat("\f6" + dname + " got fragged by a teammate (" + aname + ")");
                else chat("\f2" + aname + " fragged a teammate (" + dname + ")");
            } else if (victim == self) chat("\f2" + dname + " got fragged by " + aname);
            else chat("\f2" + aname + " fragged " + dname);

            if (victim == self) {
                deaths++;
                fx.sound(SoundEvent.ENTITY_PLAYER_DEATH, 1f, 1f);
                enterDead(victim == actor ? "" : teamColorName(actor, null));
            } else {
                V3 e = eyeOf(victim);
                if (e != null) {
                    fx.particle(Particle.POOF, e.withZ(e.z() - 6), 0.3, 0.05f, 15);
                    fx.particle(Fx.dust(0xA00000, 1.5f), e.withZ(e.z() - 6), 0.4, 0f, 25);
                    fx.sound(SoundEvent.ENTITY_PLAYER_DEATH, e, 1f, 1f);
                }
                if (actor == self) {
                    player.showTitle(Title.title(Component.empty(), Component.text("you fragged ", NamedTextColor.GRAY).append(SauerText.toComponent(teamColorName(victim, null))),
                            Title.Times.times(Duration.ZERO, Duration.ofMillis(900), Duration.ofMillis(200))));
                }
            }
        });
    }

    @Override public void forceDeath(int cn) {
        if (cn != selfCn()) return;
        post(() -> enterDead(null));
    }

    @Override public void spawnState(int cn, PlayerState s) {
        if (cn != selfCn()) return;
        post(() -> {
            st.apply(s);
            st.quadMillis = 0;
            gunWait = 0;
            lastAction = Long.MIN_VALUE / 2;
            lastSpawnSeq = -1;
            killedBy = null;
            rightHeldUntil = leftPendingUntil = 0; sawRunning = false; // the respawn click must not also fire

            player.clearTitle();
            applyLifeState();
            gunSelectLocal(s.gunSelect());
            respawnedCheckTicks = 3; // after the movement bridge moved us to the spawn point
        });
    }

    private void gunSelectLocal(int gun) {
        st.gunSelect = gun;
        refreshHotbar();
        player.setHeldItemSlot((byte) Math.clamp(gun, 0, 6));
    }

    @Override public void resume(int cn, int csState, int f, int fl, int d, int quad, PlayerState s) {
        if (cn != selfCn()) return;
        post(() -> {
            frags = f;
            flagsScored = fl;
            deaths = d;
            applyLifeState();
        });
    }

    // =================================================================== items

    @Override public void itemSpawn(int i) {
        post(() -> {
            items.setSpawned(i, true);
            LoadedMap m = session.map();
            if (m != null && i >= 0 && i < m.entities().all().size() && attached) {
                MapEntities.Ent e = m.entities().get(i);
                V3 at = Modes.v(e.sauerPos());
                fx.sound(SoundEvent.ENTITY_ITEM_PICKUP, at, 0.6f, 0.6f);
                fx.particle(Particle.HAPPY_VILLAGER, at.withZ(at.z() + 3), 0.3, 0f, 6);
            }
        });
    }

    @Override public void itemAcc(int i, int cn) {
        post(() -> {
            int type = items.typeOf(i);
            items.setSpawned(i, false);
            if (cn != selfCn() || type < I_SHELLS || type > I_QUAD) return;
            st.pickup(type);
            switch (type) {
                case I_HEALTH -> fx.sound(SoundEvent.ENTITY_GENERIC_DRINK, 1f, 1.2f);
                case I_BOOST -> { fx.sound(SoundEvent.ENTITY_GENERIC_DRINK, 1f, 0.8f); chat("\f2you got the health boost!"); }
                case I_GREENARMOUR, I_YELLOWARMOUR -> fx.sound(SoundEvent.ITEM_ARMOR_EQUIP_IRON, 1f, 1f);
                case I_QUAD -> {
                    fx.sound(SoundEvent.BLOCK_BEACON_ACTIVATE, 1f, 1f);
                    chat("\f2you got the quad!");
                    player.addEffect(new Potion(PotionEffect.STRENGTH, 0, Math.max(1, st.quadMillis / 50)));
                }
                default -> fx.sound(SoundEvent.ENTITY_ITEM_PICKUP, 1f, 1f);
            }
            updateVitals();
            refreshHotbar();
        });
    }

    @Override public void repAmmo(int cn, int ammoType) {
        if (cn != selfCn()) return;
        post(() -> {
            st.addAmmo(ammoType - 1 + GUN_SG, 1, 1);
            fx.sound(SoundEvent.ENTITY_ITEM_PICKUP, 1f, 1f);
            refreshHotbar();
        });
    }

    // =================================================================== ctf

    @Override public void initFlags(int[] scores, List<FlagState> flags) { post(() -> modeEvent(() -> modes.initFlags(scores, flags))); }

    private String flagName(int i) {
        Modes.Flag f = modes.flag(i);
        if (f == null || Game.mHold(mode)) return "the flag";
        return f.team == Modes.ctfTeamFlag(sauer.team()) ? "your flag" : "the enemy flag";
    }

    private void teamSound(int cn, SoundEvent own, SoundEvent enemy) {
        fx.sound(cn == selfCn() || sameTeam(cn) ? own : enemy, 1f, 1f);
    }

    @Override public void takeFlag(int cn, int flag, int version) {
        post(() -> modeEvent(() -> {
            Modes.Flag f = modes.flag(flag);
            boolean dropped = f != null && f.dropLoc != null;
            String who = teamColorName(cn, "you");
            if (Game.mHold(mode)) chat("\f2" + who + " picked up the flag for " + (sameTeam(cn) || cn == selfCn() ? "your team" : "the enemy team"));
            else if (Game.mProtect(mode) || dropped) chat("\f2" + who + " picked up " + flagName(flag));
            else chat("\f2" + who + " stole " + flagName(flag));
            modes.takeFlag(cn, flag, version);
            teamSound(cn, SoundEvent.UI_TOAST_IN, SoundEvent.BLOCK_NOTE_BLOCK_BASS);
        }));
    }

    @Override public void returnFlag(int cn, int flag, int version) {
        post(() -> modeEvent(() -> {
            chat("\f2" + teamColorName(cn, "you") + " returned " + flagName(flag));
            modes.returnFlag(cn, flag, version);
            fx.sound(SoundEvent.BLOCK_NOTE_BLOCK_BELL, 1f, 1f);
        }));
    }

    @Override public void resetFlag(int flag, int version, int spawnIndex, int team, int score) {
        post(() -> modeEvent(() -> {
            chat("\f2" + flagName(flag) + " reset");
            modes.resetFlag(flag, version, spawnIndex, team, score);
            fx.sound(SoundEvent.BLOCK_BELL_USE, 1f, 1f);
        }));
    }

    @Override public void dropFlag(int cn, int flag, int version, float x, float y, float z) {
        post(() -> modeEvent(() -> {
            chat("\f2" + teamColorName(cn, "you") + " dropped " + flagName(flag));
            modes.dropFlag(cn, flag, version, new V3(x, y, z));
            teamSound(cn, SoundEvent.UI_TOAST_OUT, SoundEvent.UI_TOAST_OUT);
        }));
    }

    @Override public void scoreFlag(int cn, int relay, int relayVersion, int goal, int goalVersion, int goalSpawn, int team, int score, int ownerFlags) {
        post(() -> modeEvent(() -> {
            modes.scoreFlag(cn, relay, relayVersion, goal, goalVersion, goalSpawn, team, score);
            if (cn == selfCn()) flagsScored = ownerFlags;
            boolean ours = team == Modes.ctfTeamFlag(sauer.team());
            chat("\f2" + teamColorName(cn, "you") + " scored for " + (ours ? "your team" : "the enemy team"));
            fx.sound(ours ? SoundEvent.UI_TOAST_CHALLENGE_COMPLETE : SoundEvent.BLOCK_ANVIL_LAND, 1f, 1f);
            if (score >= 10) chat("\f2" + (ours ? "your team" : "the enemy team") + " captured " + score + " flags");
        }));
    }

    @Override public void invisFlag(int flag, boolean invisible) { post(() -> modeEvent(() -> modes.invisFlag(flag, invisible))); }

    // =================================================================== capture

    @Override public void bases(List<BaseState> list) { post(() -> modeEvent(() -> modes.bases(list))); }

    @Override public void baseInfo(int base, String owner, String enemy, int converted, int ammo) {
        post(() -> modeEvent(() -> {
            Modes.Base b = base >= 0 && base < modes.bases.size() ? modes.bases.get(base) : null;
            String oldOwner = b == null ? "" : b.owner;
            modes.baseInfo(base, owner, enemy, converted, ammo);
            if (b != null && !oldOwner.equals(owner)) {
                String name = b.name.isEmpty() ? "base " + (base + 1) : b.name;
                if (!owner.isEmpty()) {
                    chat("\f2" + (owner.equals(sauer.team()) ? "\f1your team" : "\f3team " + owner) + "\f2 captured " + name);
                    fx.sound(owner.equals(sauer.team()) ? SoundEvent.BLOCK_BEACON_ACTIVATE : SoundEvent.BLOCK_BEACON_DEACTIVATE, 1f, 1f);
                } else if (!oldOwner.isEmpty()) {
                    chat("\f2" + (oldOwner.equals(sauer.team()) ? "\f1your team" : "\f3team " + oldOwner) + "\f2 lost " + name);
                }
            }
        }));
    }

    @Override public void baseScore(int base, String team, int total) { post(() -> modes.baseScores.put(team, total)); }

    @Override public void baseRegen(int cn, int health, int armour, int ammoType, int ammo) {
        if (cn != selfCn()) return;
        post(() -> {
            st.health = health;
            st.armourType = A_GREEN;
            st.armour = armour;
            if (ammoType >= GUN_SG && ammoType <= GUN_PISTOL) st.ammo[ammoType] = ammo;
            updateVitals();
            refreshHotbar();
        });
    }

    // =================================================================== collect

    @Override public void initTokens(int[] scores, List<TokenState> tokens, int[] carriers, int[] carried) {
        post(() -> modeEvent(() -> modes.initTokens(scores, tokens, carriers, carried)));
    }

    @Override public void takeToken(int cn, int id, int total) {
        post(() -> modeEvent(() -> {
            modes.removeToken(id);
            if (cn == selfCn()) { modes.ownTokens = total; fx.sound(SoundEvent.ENTITY_ITEM_PICKUP, 1f, 0.7f); }
        }));
    }

    @Override public void expireTokens(int[] ids) { post(() -> modeEvent(() -> { for (int id : ids) modes.removeToken(id); })); }

    @Override public void dropTokens(int cn, float x, float y, float z, int[] ids, int[] teams, int[] yaws) {
        post(() -> modeEvent(() -> {
            for (int i = 0; i < ids.length; i++) modes.addToken(ids[i], teams[i], new V3(x, y, z), yaws[i]);
            if (cn == selfCn()) modes.ownTokens = 0;
        }));
    }

    @Override public void depositTokens(int cn, int base, int deposited, int team, int score, int flags) {
        post(() -> modeEvent(() -> {
            modes.setScore(team, score);
            if (cn == selfCn()) { modes.ownTokens = 0; flagsScored = flags; }
            boolean ours = team == Modes.ctfTeamFlag(sauer.team());
            chat("\f2" + teamColorName(cn, "you") + " collected " + deposited + (deposited == 1 ? " skull" : " skulls") + " for " + (ours ? "your team" : "the enemy team"));
            fx.sound(ours ? SoundEvent.UI_TOAST_CHALLENGE_COMPLETE : SoundEvent.BLOCK_ANVIL_LAND, 1f, 1f);
        }));
    }

    @Override public void stealTokens(int cn, int team, int base, int enemyTeam, int score, float x, float y, float z, int[] ids, int[] yaws) {
        post(() -> modeEvent(() -> {
            modes.setScore(enemyTeam, score);
            for (int i = 0; i < ids.length; i++) modes.addToken(ids[i], team, new V3(x, y, z), yaws[i]);
            chat("\f2" + teamColorName(cn, "you") + " stole a skull from " + (enemyTeam == Modes.ctfTeamFlag(sauer.team()) ? "your team" : "the enemy team"));
        }));
    }

    // =================================================================== modes host

    private final class ModesHost implements Modes.Host {
        @Override public int selfCn() { return GameBridge.this.selfCn(); }
        @Override public String selfTeam() { return sauer.team(); }
        @Override public String teamOf(int cn) { return GameBridge.this.teamOf(cn); }
        @Override public V3 eyeOf(int cn) { return GameBridge.this.eyeOf(cn); }
        @Override public void send(Runnable r) { r.run(); }
        @Override public net.minestom.server.instance.Instance instance() { return session.instance(); }
        @Override public LoadedMap map() { return session.map(); }
    }

    // =================================================================== commands API (GameCommands)

    int mode() { return mode; }

    Modes modes() { return modes; }
}
