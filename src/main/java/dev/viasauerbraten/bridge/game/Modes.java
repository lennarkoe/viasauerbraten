package dev.viasauerbraten.bridge.game;

import dev.viasauerbraten.map.LoadedMap;
import dev.viasauerbraten.map.MapEntities;
import dev.viasauerbraten.map.Mat;
import dev.viasauerbraten.sauer.Game;
import dev.viasauerbraten.sauer.SauerListener;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.coordinate.Vec;
import net.minestom.server.entity.Entity;
import net.minestom.server.entity.EntityType;
import net.minestom.server.entity.Player;
import net.minestom.server.entity.metadata.display.AbstractDisplayMeta;
import net.minestom.server.entity.metadata.display.ItemDisplayMeta;
import net.minestom.server.entity.metadata.display.TextDisplayMeta;
import net.minestom.server.instance.Instance;
import net.minestom.server.item.ItemStack;
import net.minestom.server.item.Material;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Client side of the game modes ctf.h / capture.h / collect.h: local touch checks (take flag, take/deposit
 * skulls, replenish ammo) and per-player displays of flags, bases and skulls.
 */
final class Modes {
    // ctf.h
    static final int FLAGRADIUS = 16, CTF_RESPAWNSECS = 5;
    // collect.h
    static final int TOKENRADIUS = 16, TOKENLIMIT = 5, COLLECT_BASERADIUS = 16, COLLECT_BASEHEIGHT = 16, TOKENDIST = 16;
    // capture.h
    static final int CAPTURERADIUS = 64, CAPTUREHEIGHT = 24;

    /** Callbacks into the bridge. */
    interface Host {
        int selfCn();
        String selfTeam();
        String teamOf(int cn);
        /** Eye position of a player in sauer units (null if unknown). */
        V3 eyeOf(int cn);
        void send(Runnable sauerCall);
        net.minestom.server.instance.Instance instance();
        LoadedMap map();
    }

    static int ctfTeamFlag(String team) { return "good".equals(team) ? 1 : "evil".equals(team) ? 2 : 0; }

    static String teamName(int t) { return t == 1 ? "good" : t == 2 ? "evil" : null; }

    // ------------------------------------------------------------------ state

    static final class Flag {
        int id, team, version, spawnIndex = -1, owner = -1;
        V3 spawnLoc;
        V3 dropLoc; // null when not dropped; (-1,-1,-1) = dropped but invalid
        boolean invisible;
        Entity display;
    }

    static final class Base {
        int ammoType;
        V3 o;
        String owner = "", enemy = "";
        int converted, ammo;
        String name = "";
        Entity block, label;
    }

    static final class Token {
        int id, team;
        V3 o;
        Entity display;
    }

    private final Player viewer;
    private final Host host;
    int mode = -1;
    final List<Flag> flags = new ArrayList<>();
    final List<V3> holdSpawns = new ArrayList<>();
    final List<Base> bases = new ArrayList<>();          // capture bases
    final List<Base> collectBases = new ArrayList<>();   // collect bases (team = ammoType field reused)
    final Map<Integer, Token> tokens = new HashMap<>();
    final int[] scores = new int[2];                     // ctf / collect team scores
    final Map<String, Integer> baseScores = new HashMap<>(); // capture
    int flagPickup;                                      // ctf.h d->flagpickup bitmask
    int ownTokens;
    V3 lastCollect = new V3(-1e9, -1e9, -1e9);
    int lastRepAmmo = -1;

    Modes(Player viewer, Host host) {
        this.viewer = viewer;
        this.host = host;
    }

    boolean ctf() { return Game.mCtf(mode); }
    boolean capture() { return Game.mCapture(mode); }
    boolean collect() { return Game.mCollect(mode); }

    /** setup() of the active mode for a new map/mode. */
    void setup(int mode) {
        clear();
        this.mode = mode;
        LoadedMap m = host.map();
        if (m == null) return;
        MapEntities ents = m.entities();
        if (ctf()) {
            if (Game.mHold(mode)) {
                for (MapEntities.Ent e : ents.bases()) holdSpawns.add(v(e.sauerPos()));
                if (!holdSpawns.isEmpty()) {
                    Flag f = new Flag();
                    f.id = 0;
                    f.team = 0;
                    flags.add(f);
                }
            } else {
                for (MapEntities.Ent e : ents.ctfFlags()) {
                    Flag f = new Flag();
                    f.id = flags.size();
                    f.team = e.attr2();
                    f.spawnLoc = v(e.sauerPos());
                    f.invisible = Game.mProtect(mode);
                    flags.add(f);
                }
            }
        } else if (capture()) {
            for (MapEntities.Ent e : ents.bases()) {
                Base b = new Base();
                b.ammoType = e.attr1();
                b.o = v(e.sauerPos());
                b.name = m.baseName(e);
                bases.add(b);
            }
        } else if (collect()) {
            for (MapEntities.Ent e : ents.flags()) {
                if (e.attr2() < 1 || e.attr2() > 2) continue;
                Base b = new Base();
                b.ammoType = e.attr2(); // team
                b.o = v(e.sauerPos());
                collectBases.add(b);
            }
        }
        render();
    }

    static V3 v(Vec p) { return new V3(p.x(), p.y(), p.z()); }

    void clear() {
        for (Flag f : flags) kill(f.display);
        for (Base b : bases) { kill(b.block); kill(b.label); }
        for (Base b : collectBases) { kill(b.block); kill(b.label); }
        for (Token t : tokens.values()) kill(t.display);
        flags.clear();
        holdSpawns.clear();
        bases.clear();
        collectBases.clear();
        tokens.clear();
        scores[0] = scores[1] = 0;
        baseScores.clear();
        flagPickup = 0;
        ownTokens = 0;
        lastRepAmmo = -1;
    }

    private static void kill(Entity e) { if (e != null) e.remove(); }

    // ------------------------------------------------------------------ ctf events

    void initFlags(int[] sc, List<SauerListener.FlagState> states) {
        scores[0] = sc.length > 0 ? sc[0] : 0;
        scores[1] = sc.length > 1 ? sc[1] : 0;
        for (int i = 0; i < states.size() && i < flags.size(); i++) {
            SauerListener.FlagState s = states.get(i);
            Flag f = flags.get(i);
            f.version = s.version();
            f.spawnIndex = s.spawnIndex();
            if (Game.mHold(mode)) spawnFlag(f);
            f.owner = s.owner();
            if (Game.mHold(mode)) f.team = s.holdTeam() >= 0 ? s.holdTeam() : 0;
            f.invisible = s.invisible();
            f.dropLoc = s.owner() < 0 && s.dropped() ? dropToFloor(new V3(s.dropX(), s.dropY(), s.dropZ() + 4)) : null;
        }
        render();
    }

    private void spawnFlag(Flag f) {
        if (f.spawnIndex >= 0 && f.spawnIndex < holdSpawns.size()) f.spawnLoc = holdSpawns.get(f.spawnIndex);
    }

    Flag flag(int i) { return i >= 0 && i < flags.size() ? flags.get(i) : null; }

    void takeFlag(int cn, int i, int version) {
        Flag f = flag(i);
        if (f == null) return;
        f.version = version;
        f.owner = cn;
        f.dropLoc = null;
        if (Game.mHold(mode)) f.team = ctfTeamFlag(host.teamOf(cn));
        render();
    }

    void returnFlag(int cn, int i, int version) {
        Flag f = flag(i);
        if (f == null) return;
        f.version = version;
        f.owner = -1;
        f.dropLoc = null;
        render();
    }

    void resetFlag(int i, int version, int spawnIndex, int team, int score) {
        setScore(team, score);
        Flag f = flag(i);
        if (f == null) return;
        f.version = version;
        f.spawnIndex = spawnIndex;
        if (Game.mHold(mode)) { spawnFlag(f); f.team = 0; }
        f.owner = -1;
        f.dropLoc = null;
        render();
    }

    void dropFlag(int cn, int i, int version, V3 at) {
        Flag f = flag(i);
        if (f == null) return;
        f.version = version;
        f.owner = -1;
        f.dropLoc = dropToFloor(at.withZ(at.z() + 4));
        if (cn == host.selfCn()) flagPickup |= 1 << f.id;
        render();
    }

    void scoreFlag(int cn, int relay, int relayVersion, int goal, int goalVersion, int goalSpawn, int team, int score) {
        setScore(team, score);
        Flag g = flag(goal);
        if (g != null) {
            g.version = goalVersion;
            g.spawnIndex = goalSpawn;
            if (Game.mHold(mode)) spawnFlag(g);
            Flag r = flag(relay >= 0 ? relay : goal);
            if (relay >= 0 && r != null) r.version = relayVersion;
            if (r != null) { r.owner = -1; r.dropLoc = null; if (Game.mHold(mode)) r.team = 0; }
            if (cn == host.selfCn()) {
                flagPickup &= ~(1 << g.id);
                V3 eye = host.eyeOf(cn);
                if (eye != null && g.spawnLoc != null && feet(eye).dist(g.spawnLoc) < FLAGRADIUS) flagPickup |= 1 << g.id;
            }
        }
        render();
    }

    void invisFlag(int i, boolean invis) {
        Flag f = flag(i);
        if (f == null) return;
        f.invisible = invis;
        render();
    }

    void setScore(int team, int score) { if (team >= 1 && team <= 2) scores[team - 1] = score; }

    boolean carriesFlag(int cn) {
        for (Flag f : flags) if (f.owner == cn) return true;
        return false;
    }

    /** ctf.h respawned(): flags we spawn on are not taken immediately. */
    void respawned(V3 eye) {
        flagPickup = 0;
        V3 o = feet(eye);
        for (Flag f : flags) {
            if ((Game.mHold(mode) ? f.spawnIndex < 0 : f.team < 1 || f.team > 2) || f.owner >= 0 || invalidDrop(f)) continue;
            V3 loc = f.dropLoc != null ? f.dropLoc : f.spawnLoc;
            if (loc != null && o.dist(loc) < FLAGRADIUS) flagPickup |= 1 << f.id;
        }
        lastCollect = o;
        ownTokens = 0;
    }

    private static boolean invalidDrop(Flag f) { return f.dropLoc != null && f.dropLoc.x() < 0; }

    static V3 feet(V3 eye) { return eye.withZ(eye.z() - Game.EYEHEIGHT); }

    // ------------------------------------------------------------------ local checks (per tick)

    /** clientmode::checkitems(player1) for the active mode. */
    void checkItems(V3 eye, FpsState st, SauerSink out) {
        V3 o = feet(eye);
        if (ctf()) checkFlags(o, out);
        else if (collect()) checkTokens(o, out);
        else if (capture()) checkCapture(o, st, out);
    }

    interface SauerSink {
        void takeFlag(int flag, int version);
        void takeToken(int id);
        void depositTokens(int base);
        void repAmmo();
    }

    private boolean gameClip(V3 p) {
        LoadedMap m = host.map();
        return m != null && (m.materialAtSauer(p.x(), p.y(), p.z()) & Mat.CLIP) == Mat.GAMECLIP;
    }

    private void checkFlags(V3 o, SauerSink out) {
        int myFlag = ctfTeamFlag(host.selfTeam());
        boolean hold = Game.mHold(mode);
        boolean tookFlag = false;
        for (Flag f : flags) {
            if ((hold ? f.spawnIndex < 0 : f.team < 1 || f.team > 2 || f.team == myFlag) || f.owner >= 0 || invalidDrop(f)) continue;
            V3 loc = f.dropLoc != null ? f.dropLoc : f.spawnLoc;
            if (loc == null) continue;
            if (o.dist(loc) < FLAGRADIUS) {
                if ((flagPickup & (1 << f.id)) != 0) continue;
                if (hold || (!gameClip(o) && !gameClip(loc))) {
                    tookFlag = true;
                    out.takeFlag(f.id, f.version);
                }
                flagPickup |= 1 << f.id;
            } else flagPickup &= ~(1 << f.id);
        }
        if (hold) return;
        for (Flag f : flags) {
            if (f.team < 1 || f.team > 2 || f.team != myFlag || f.owner >= 0 || invalidDrop(f)) continue;
            V3 loc = f.dropLoc != null ? f.dropLoc : f.spawnLoc;
            if (loc == null) continue;
            if (o.dist(loc) < FLAGRADIUS) {
                if (!tookFlag && (flagPickup & (1 << f.id)) != 0) continue;
                if (!gameClip(o) && !gameClip(loc)) out.takeFlag(f.id, f.version);
                flagPickup |= 1 << f.id;
            } else flagPickup &= ~(1 << f.id);
        }
    }

    private void checkTokens(V3 o, SauerSink out) {
        if (ownTokens > 0 || !o.equals(lastCollect)) {
            int team = ctfTeamFlag(host.selfTeam());
            for (int i = 0; i < collectBases.size(); i++) {
                Base b = collectBases.get(i);
                if (teamName(b.ammoType) == null || b.ammoType == team) continue;
                if (insideCollectBase(b, o) && (ownTokens > 0 || !insideCollectBase(b, lastCollect))) {
                    out.depositTokens(i);
                    ownTokens = 0;
                }
            }
        }
        if (ownTokens < TOKENLIMIT) for (Token t : tokens.values()) {
            if (o.dist(t.o) < TOKENRADIUS && lastCollect.dist(t.o) >= TOKENRADIUS && !gameClip(o) && !gameClip(t.o))
                out.takeToken(t.id);
        }
        lastCollect = o;
    }

    static boolean insideCollectBase(Base b, V3 o) {
        double dx = b.o.x() - o.x(), dy = b.o.y() - o.y(), dz = b.o.z() - o.z();
        return dx * dx + dy * dy <= COLLECT_BASERADIUS * COLLECT_BASERADIUS && Math.abs(dz) <= COLLECT_BASEHEIGHT;
    }

    static boolean insideCaptureBase(Base b, V3 o) {
        double dx = b.o.x() - o.x(), dy = b.o.y() - o.y(), dz = b.o.z() - o.z();
        return dx * dx + dy * dy <= CAPTURERADIUS * CAPTURERADIUS && Math.abs(dz) <= CAPTUREHEIGHT;
    }

    static boolean validAmmo(int ammoType) { return ammoType > 0 && ammoType <= Game.I_CARTRIDGES - Game.I_SHELLS + 1; }

    private void checkCapture(V3 o, FpsState st, SauerSink out) {
        if (Game.mRegenCapture(mode)) return;
        for (int i = 0; i < bases.size(); i++) {
            Base b = bases.get(i);
            if (validAmmo(b.ammoType) && insideCaptureBase(b, o) && b.owner.equals(host.selfTeam()) && b.o.dist(o) < 12) {
                if (lastRepAmmo != i) {
                    int gun = b.ammoType - 1 + Game.GUN_SG;
                    if (b.ammo > 0 && st.ammo[gun] < Game.ITEMSTATS.get(b.ammoType - 1).max()) out.repAmmo();
                    lastRepAmmo = i;
                }
                return;
            }
        }
        lastRepAmmo = -1;
    }

    // ------------------------------------------------------------------ capture events

    void bases(List<SauerListener.BaseState> list) {
        for (int i = 0; i < list.size() && i < bases.size(); i++) {
            SauerListener.BaseState s = list.get(i);
            Base b = bases.get(i);
            b.ammoType = s.ammoType();
            b.owner = s.owner();
            b.enemy = s.enemy();
            b.converted = s.converted();
            b.ammo = s.ammo();
        }
        render();
    }

    /** @return the base, for messages (owner change) */
    Base baseInfo(int i, String owner, String enemy, int converted, int ammo) {
        if (i < 0 || i >= bases.size()) return null;
        Base b = bases.get(i);
        b.owner = owner;
        b.enemy = enemy;
        b.converted = converted;
        b.ammo = ammo;
        renderBase(b, false);
        return b;
    }

    // ------------------------------------------------------------------ collect events

    void initTokens(int[] sc, List<SauerListener.TokenState> list, int[] carriers, int[] carried) {
        scores[0] = sc.length > 0 ? sc[0] : 0;
        scores[1] = sc.length > 1 ? sc[1] : 0;
        for (Token t : tokens.values()) kill(t.display);
        tokens.clear();
        for (SauerListener.TokenState s : list) addToken(s.id(), s.team(), new V3(s.x(), s.y(), s.z()), s.yaw());
        for (int i = 0; i < carriers.length; i++) if (carriers[i] == host.selfCn()) ownTokens = carried[i];
        render();
    }

    void addToken(int id, int team, V3 o, int yaw) {
        V3 pos = moveToken(o, yaw);
        if (pos == null) return;
        Token t = new Token();
        t.id = id;
        t.team = team;
        t.o = pos;
        Token old = tokens.put(id, t);
        if (old != null) kill(old.display);
        renderToken(t);
    }

    void removeToken(int id) {
        Token t = tokens.remove(id);
        if (t != null) kill(t.display);
    }

    /** collect.h movetoken(): push the dropped skull a bit along the yaw, then drop it to the floor. */
    V3 moveToken(V3 o, int yaw) {
        V3 p = o.withZ(o.z() + 4);
        V3 dir = V3.fromYawPitch(yaw, 0);
        p = p.add(dir.mul(4));
        LoadedMap m = host.map();
        if (m != null) {
            double free = SauerRay.raycube(m.sauer(), p, dir, TOKENDIST - 4);
            p = p.add(dir.mul(Math.max(0, free - 4)));
        }
        return dropToFloor(p);
    }

    /** physics.cpp droptofloor approximation: move down until just above solid geometry (max 4096 units). */
    V3 dropToFloor(V3 p) {
        LoadedMap m = host.map();
        if (m == null) return p;
        double d = SauerRay.raycube(m.sauer(), p, new V3(0, 0, -1), 0);
        if (d >= p.z() - 1e-3) return new V3(-1, -1, -1); // nothing below: fell out of the world
        return p.withZ(p.z() - Math.max(0, d - 1));
    }

    // ------------------------------------------------------------------ rendering (viewer-only entities)

    void render() {
        Instance inst = host.instance();
        if (inst == null) return;
        for (Flag f : flags) renderFlag(f);
        for (Base b : bases) renderBase(b, false);
        for (Base b : collectBases) renderBase(b, true);
        for (Token t : tokens.values()) renderToken(t);
    }

    /** Called every tick: carried flags follow their carrier. */
    void follow() {
        for (Flag f : flags) if (f.owner >= 0 && f.display != null) {
            V3 eye = host.eyeOf(f.owner);
            if (eye == null) continue;
            if (f.owner == host.selfCn()) { kill(f.display); f.display = null; continue; }
            Vec v = Fx.mc(eye.withZ(eye.z() + 3));
            f.display.teleport(new Pos(v.x(), v.y(), v.z()));
        }
    }

    private V3 flagPos(Flag f) {
        if (f.owner >= 0) {
            V3 eye = host.eyeOf(f.owner);
            return eye == null ? null : eye.withZ(eye.z() + 3);
        }
        if (f.dropLoc != null) return f.dropLoc.x() < 0 ? null : f.dropLoc;
        return f.spawnLoc;
    }

    private void renderFlag(Flag f) {
        kill(f.display);
        f.display = null;
        V3 at = flagPos(f);
        if (at == null || (f.invisible && f.owner < 0) || f.owner == host.selfCn()) return;
        Material m = f.team == 1 ? Material.BLUE_BANNER : f.team == 2 ? Material.RED_BANNER : Material.WHITE_BANNER;
        f.display = itemDisplay(m, at.withZ(at.z() + (f.owner >= 0 ? 0 : 8)), 1.6f, f.owner < 0);
    }

    private void renderBase(Base b, boolean collectBase) {
        Instance inst = host.instance();
        if (inst == null) return;
        String myTeam = host.selfTeam();
        Material block;
        Component label;
        if (collectBase) {
            String team = teamName(b.ammoType);
            boolean mine = team != null && team.equals(myTeam);
            block = b.ammoType == 1 ? Material.BLUE_CONCRETE : Material.RED_CONCRETE;
            label = Component.text((mine ? "your base" : "enemy base") + " (" + team + ")", mine ? NamedTextColor.BLUE : NamedTextColor.RED);
        } else {
            boolean owned = !b.owner.isEmpty();
            boolean mine = owned && b.owner.equals(myTeam);
            block = !owned ? Material.WHITE_CONCRETE : mine ? Material.BLUE_CONCRETE : Material.RED_CONCRETE;
            String ammo = validAmmo(b.ammoType) ? GameItems.pickupName(b.ammoType - 1 + Game.I_SHELLS) : "";
            String name = b.name.isEmpty() ? "base" : b.name;
            label = Component.text(name, NamedTextColor.WHITE)
                    .append(Component.text(owned ? " [" + b.owner + "]" : " [neutral]", !owned ? NamedTextColor.GRAY : mine ? NamedTextColor.BLUE : NamedTextColor.RED));
            if (!b.enemy.isEmpty())
                label = label.append(Component.text("\n" + b.enemy + " capturing " + b.converted, NamedTextColor.YELLOW));
            if (!ammo.isEmpty() && !Game.mRegenCapture(mode))
                label = label.append(Component.text("\n" + ammo + " x" + b.ammo, NamedTextColor.GRAY));
        }
        if (b.block == null) b.block = itemDisplay(block, b.o.withZ(b.o.z() + 6), 1.2f, true);
        else b.block.editEntityMeta(ItemDisplayMeta.class, m -> m.setItemStack(ItemStack.of(block)));
        Component lbl = label;
        if (b.label == null) {
            Entity t = new Entity(EntityType.TEXT_DISPLAY);
            t.setNoGravity(true);
            t.editEntityMeta(TextDisplayMeta.class, m -> {
                m.setText(lbl);
                m.setBillboardRenderConstraints(AbstractDisplayMeta.BillboardConstraints.CENTER);
                m.setSeeThrough(true);
            });
            t.updateViewableRule(p -> p == viewer);
            Vec v = Fx.mc(b.o.withZ(b.o.z() + 18));
            t.setInstance(inst, new Pos(v.x(), v.y(), v.z()));
            b.label = t;
        } else b.label.editEntityMeta(TextDisplayMeta.class, m -> m.setText(lbl));
    }

    private void renderToken(Token t) {
        if (t.display != null || host.instance() == null) return;
        String team = teamName(t.team < 0 ? -t.team : t.team);
        boolean mine = team != null && team.equals(host.selfTeam());
        t.display = itemDisplay(mine ? Material.SKELETON_SKULL : Material.WITHER_SKELETON_SKULL, t.o.withZ(t.o.z() + 3), 0.7f, true);
    }

    private Entity itemDisplay(Material m, V3 at, float scale, boolean vertical) {
        Instance inst = host.instance();
        if (inst == null) return null;
        Entity e = new Entity(EntityType.ITEM_DISPLAY);
        e.setNoGravity(true);
        e.editEntityMeta(ItemDisplayMeta.class, meta -> {
            meta.setItemStack(ItemStack.of(m));
            meta.setBillboardRenderConstraints(vertical ? AbstractDisplayMeta.BillboardConstraints.VERTICAL : AbstractDisplayMeta.BillboardConstraints.CENTER);
            meta.setScale(new Vec(scale, scale, scale));
            meta.setPosRotInterpolationDuration(2);
        });
        e.setGlowing(true);
        e.updateViewableRule(p -> p == viewer);
        Vec v = Fx.mc(at);
        e.setInstance(inst, new Pos(v.x(), v.y(), v.z()));
        return e;
    }
}
