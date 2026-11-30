package dev.viasauerbraten.bridge.game;

import dev.viasauerbraten.sauer.Game;
import dev.viasauerbraten.sauer.Hit;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.coordinate.Vec;
import net.minestom.server.entity.Entity;
import net.minestom.server.entity.EntityType;
import net.minestom.server.entity.Player;
import net.minestom.server.entity.metadata.display.AbstractDisplayMeta;
import net.minestom.server.entity.metadata.display.ItemDisplayMeta;
import net.minestom.server.instance.Instance;
import net.minestom.server.item.ItemStack;
import net.minestom.server.item.Material;
import net.minestom.server.particle.Particle;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;

import static dev.viasauerbraten.sauer.Game.*;

/**
 * Rockets (weapon.cpp projectile) and grenades (bouncer, BNC_GRENADE). Local ones are simulated like the
 * real client and report N_EXPLODE; remote ones are visual only and explode on N_EXPLODEFX.
 */
final class Projectiles {
    /**
     * Callback for a local explosion: gun, shot id, hits (in client order), local self splash (or null) and the
     * cns that were enemies when the projectile was fired (for the final team guard).
     */
    interface ExplodeSink {
        void exploded(int gun, int id, V3 at, List<Hit> hits, Ballistics.Splash self, Set<Integer> enemiesAtFire);
    }

    static final class Proj {
        final boolean local;
        final int owner, gun, id;
        V3 o, to, dir, vel;
        final double speed;
        int lifetime;
        boolean bounce; // physstate PHYS_BOUNCE reached (grenade left the muzzle)
        int age;
        Entity display;
        boolean quad;
        /** Local projectiles: cns that were enemies at fire time (a team change mid-flight never makes a teammate hittable). */
        Set<Integer> enemiesAtFire = Set.of();

        Proj(boolean local, int owner, int gun, int id, V3 o, double speed) {
            this.local = local;
            this.owner = owner;
            this.gun = gun;
            this.id = id;
            this.o = o;
            this.speed = speed;
        }
    }

    private final Player viewer;
    private final Fx fx;
    private final Supplier<SauerRay.World> world;
    private final Supplier<SolidTest> solid;
    private final List<Proj> projs = new ArrayList<>();

    interface SolidTest { boolean solid(double x, double y, double z); }

    Projectiles(Player viewer, Fx fx, Supplier<SauerRay.World> world, Supplier<SolidTest> solid) {
        this.viewer = viewer;
        this.fx = fx;
        this.world = world;
        this.solid = solid;
    }

    // ------------------------------------------------------------------ spawning

    void rocket(boolean local, int owner, int id, V3 from, V3 to, boolean quad, Instance inst) {
        rocket(local, owner, id, from, to, quad, inst, Set.of());
    }

    void rocket(boolean local, int owner, int id, V3 from, V3 to, boolean quad, Instance inst, Set<Integer> enemiesAtFire) {
        Proj p = new Proj(local, owner, GUN_RL, id, from, Game.gun(GUN_RL).projSpeed());
        p.to = to;
        p.dir = to.sub(from).safeNormalize();
        p.quad = quad;
        p.enemiesAtFire = enemiesAtFire == null ? Set.of() : Set.copyOf(enemiesAtFire);
        p.display = display(inst, Material.FIREWORK_ROCKET, from, 0.6f);
        projs.add(p);
    }

    void grenade(boolean local, int owner, int id, V3 from, V3 to, boolean quad, Instance inst) {
        grenade(local, owner, id, from, to, quad, inst, Set.of());
    }

    void grenade(boolean local, int owner, int id, V3 from, V3 to, boolean quad, Instance inst, Set<Integer> enemiesAtFire) {
        double dist = from.dist(to);
        V3 up = to.withZ(to.z() + dist / 8);
        Proj p = new Proj(local, owner, GUN_GL, id, from, Game.gun(GUN_GL).projSpeed());
        p.vel = up.sub(from).safeNormalize().mul(p.speed);
        p.lifetime = Game.gun(GUN_GL).ttl();
        p.quad = quad;
        p.enemiesAtFire = enemiesAtFire == null ? Set.of() : Set.copyOf(enemiesAtFire);
        p.display = display(inst, Material.FIRE_CHARGE, from, 0.45f);
        projs.add(p);
    }

    private Entity display(Instance inst, Material m, V3 at, float scale) {
        if (inst == null) return null;
        Entity e = new Entity(EntityType.ITEM_DISPLAY);
        e.setNoGravity(true);
        e.editEntityMeta(ItemDisplayMeta.class, meta -> {
            meta.setItemStack(ItemStack.of(m));
            meta.setBillboardRenderConstraints(AbstractDisplayMeta.BillboardConstraints.CENTER);
            meta.setScale(new Vec(scale, scale, scale));
            meta.setPosRotInterpolationDuration(1);
        });
        e.updateViewableRule(p -> p == viewer);
        Vec v = Fx.mc(at);
        e.setInstance(inst, new Pos(v.x(), v.y(), v.z()));
        return e;
    }

    // ------------------------------------------------------------------ simulation

    /**
     * Advance all projectiles by {@code ms}.
     *
     * @param targets alive players incl. ourselves (for local hit tests)
     */
    void tick(int ms, List<Ballistics.Target> targets, int selfCn, ExplodeSink sink) {
        for (Iterator<Proj> it = projs.iterator(); it.hasNext(); ) {
            Proj p = it.next();
            p.age += ms;
            boolean done = p.gun == GUN_RL ? tickRocket(p, ms, targets, selfCn, sink) : tickGrenade(p, ms, targets, selfCn, sink);
            if (done) {
                remove(p);
                it.remove();
            } else if (p.display != null) {
                Vec v = Fx.mc(p.o);
                p.display.teleport(new Pos(v.x(), v.y(), v.z()));
            }
        }
    }

    private boolean tickRocket(Proj p, int time, List<Ballistics.Target> targets, int selfCn, ExplodeSink sink) {
        V3 delta = p.to.sub(p.o);
        double dist = delta.len();
        V3 dv = dist > 0 ? delta.mul(1 / dist) : V3.ZERO;
        dv = dv.mul(dist).mul(time / Math.max(dist * 1000 / p.speed, time));
        V3 v = p.o.add(dv);
        if (p.local) {
            V3 halfdv = dv.mul(0.5), bo = p.o.add(halfdv);
            double br = Math.max(Math.abs(halfdv.x()), Math.abs(halfdv.y())) + 1;
            List<Ballistics.Target> ts = atFire(p, targets);
            for (Ballistics.Target t : ts) {
                if (t.cn() == p.owner || t.eye().reject(bo, RADIUS + br)) continue;
                if (SauerRay.intersectPlayer(t.eye(), p.o, v) < 0) continue;
                // projdamage: splash for everybody else, then the direct hit (a teammate stops the rocket
                // like in the real client, but takes no damage)
                List<Ballistics.Splash> splash = Ballistics.explode(GUN_RL, v, ts, t.cn(), p.owner, p.quad);
                List<Hit> hits = new ArrayList<>();
                Ballistics.Splash self = null;
                for (Ballistics.Splash s : splash) { hits.add(s.hit()); if (s.hit().target() == selfCn) self = s; }
                Ballistics.Splash direct = Ballistics.directHit(GUN_RL, t, v, p.quad);
                if (direct != null) hits.add(direct.hit());
                fx.explosion(GUN_RL, v);
                sink.exploded(GUN_RL, p.id, v, hits, self, p.enemiesAtFire);
                return true;
            }
        }
        if (dist < 4) {
            if (p.local) {
                List<Hit> hits = new ArrayList<>();
                Ballistics.Splash self = null;
                for (Ballistics.Splash s : Ballistics.explode(GUN_RL, v, atFire(p, targets), -1, p.owner, p.quad)) {
                    hits.add(s.hit());
                    if (s.hit().target() == selfCn) self = s;
                }
                sink.exploded(GUN_RL, p.id, v, hits, self, p.enemiesAtFire);
            }
            fx.explosion(GUN_RL, v);
            return true;
        }
        fx.particle(Particle.SMOKE, v, 0.05, 0.01f, 2);
        fx.particle(Particle.FLAME, v, 0.02, 0.0f, 1);
        p.o = v;
        return false;
    }

    /**
     * Targets as seen by a local projectile: hittable only if hittable now (enemy now) and an enemy when the
     * projectile was fired; the owner (self damage / rocket jump) stays hittable. Same order as {@code targets}.
     */
    static List<Ballistics.Target> atFire(Proj p, List<Ballistics.Target> targets) {
        List<Ballistics.Target> out = new ArrayList<>(targets.size());
        for (Ballistics.Target t : targets) {
            boolean h = t.cn() == p.owner ? t.hittable() : t.hittable() && p.enemiesAtFire.contains(t.cn());
            out.add(h == t.hittable() ? t : new Ballistics.Target(t.cn(), t.lifeSequence(), t.eye(), h));
        }
        return out;
    }

    static final double GRAVITY = 200, GRENADE_RADIUS = 1.5;

    private boolean tickGrenade(Proj p, int time, List<Ballistics.Target> targets, int selfCn, ExplodeSink sink) {
        if (p.vel.len() > 50) fx.particle(Particle.SMOKE, p.o, 0.03, 0.01f, 1);
        boolean stopped = false;
        int steps = Math.max(1, time / 5);
        double secs = time / 1000.0 / steps;
        for (int i = 0; i < steps && !stopped; i++) {
            stopped = bounce(p, secs, 0.6, 0.8, targets);
        }
        p.lifetime -= time;
        if (stopped || p.lifetime < 0) {
            if (p.local) {
                List<Hit> hits = new ArrayList<>();
                Ballistics.Splash self = null;
                for (Ballistics.Splash s : Ballistics.explode(GUN_GL, p.o, atFire(p, targets), -1, p.owner, p.quad)) {
                    hits.add(s.hit());
                    if (s.hit().target() == selfCn) self = s;
                }
                sink.exploded(GUN_GL, p.id, p.o, hits, self, p.enemiesAtFire);
            }
            fx.explosion(GUN_GL, p.o);
            return true;
        }
        return false;
    }

    /** physics.cpp bounce(): returns true when the grenade touched a player. */
    private boolean bounce(Proj p, double secs, double elasticity, double grav, List<Ballistics.Target> targets) {
        SolidTest s = solid.get();
        if (!p.bounce && collides(s, p.o)) return true; // started inside geometry
        p.vel = p.vel.withZ(p.vel.z() - grav * GRAVITY * secs);
        V3 old = p.o;
        for (int i = 0; i < 2; i++) {
            V3 d = p.vel.mul(secs);
            V3 np = old.add(d);
            if (touchesPlayer(p, np, targets)) { p.o = np; return true; }
            if (!collides(s, np)) { p.o = np; break; }
            V3 wall = wallNormal(s, old, d);
            p.o = old;
            double c = wall.dot(p.vel), m = p.vel.len();
            double k = 1.0 + (1.0 - elasticity) * c / (m > 0 ? m : 1);
            p.vel = p.vel.mul(k).sub(wall.mul(elasticity * 2.0 * c));
            if (m > 20) fx.sound(net.minestom.server.sound.SoundEvent.BLOCK_CHAIN_HIT, p.o, 0.6f, 1.3f); // grenade clink
        }
        p.bounce = true;
        return false;
    }

    private boolean touchesPlayer(Proj p, V3 np, List<Ballistics.Target> targets) {
        for (Ballistics.Target t : targets) {
            if (t.cn() == p.owner && p.age < 250) continue;
            V3 e = t.eye();
            double dx = e.x() - np.x(), dy = e.y() - np.y();
            if (dx * dx + dy * dy > (RADIUS + GRENADE_RADIUS) * (RADIUS + GRENADE_RADIUS)) continue;
            if (np.z() + GRENADE_RADIUS < e.z() - EYEHEIGHT || np.z() - GRENADE_RADIUS > e.z() + ABOVEEYE) continue;
            return true;
        }
        return false;
    }

    private static boolean collides(SolidTest s, V3 c) {
        double r = GRENADE_RADIUS;
        return s.solid(c.x(), c.y(), c.z()) || s.solid(c.x() + r, c.y(), c.z()) || s.solid(c.x() - r, c.y(), c.z())
                || s.solid(c.x(), c.y() + r, c.z()) || s.solid(c.x(), c.y() - r, c.z())
                || s.solid(c.x(), c.y(), c.z() + r) || s.solid(c.x(), c.y(), c.z() - r);
    }

    /** Axis-separated probe for the collision normal (pointing out of the wall). */
    static V3 wallNormal(SolidTest s, V3 old, V3 d) {
        double nx = 0, ny = 0, nz = 0;
        if (d.x() != 0 && collides(s, new V3(old.x() + d.x(), old.y(), old.z()))) nx = -Math.signum(d.x());
        if (d.y() != 0 && collides(s, new V3(old.x(), old.y() + d.y(), old.z()))) ny = -Math.signum(d.y());
        if (d.z() != 0 && collides(s, new V3(old.x(), old.y(), old.z() + d.z()))) nz = -Math.signum(d.z());
        V3 n = new V3(nx, ny, nz);
        if (n.isZero()) n = d.mul(-1);
        return n.safeNormalize();
    }

    // ------------------------------------------------------------------ remote events

    /** N_EXPLODEFX for a remote projectile: explode where we simulated it. */
    void explodeRemote(int owner, int gun, int id) {
        for (Iterator<Proj> it = projs.iterator(); it.hasNext(); ) {
            Proj p = it.next();
            if (!p.local && p.owner == owner && p.gun == gun && p.id == id) {
                fx.explosion(gun, p.o);
                remove(p);
                it.remove();
                return;
            }
        }
    }

    void removeOwner(int owner) {
        projs.removeIf(p -> {
            if (p.owner != owner) return false;
            remove(p);
            return true;
        });
    }

    void clear() {
        for (Proj p : projs) remove(p);
        projs.clear();
    }

    private static void remove(Proj p) {
        if (p.display != null) p.display.remove();
        p.display = null;
    }

    int size() { return projs.size(); }
}
