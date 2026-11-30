package dev.viasauerbraten.bridge.game;

import dev.viasauerbraten.sauer.Game;
import dev.viasauerbraten.sauer.Hit;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.DoubleSupplier;

import static dev.viasauerbraten.sauer.Game.*;

/**
 * weapon.cpp shoot()/raydamage()/explode() as pure functions: computes what the real client would put
 * into N_SHOOT / N_EXPLODE.
 */
public final class Ballistics {
    private Ballistics() {}

    /**
     * A potential victim (alive players only). {@code eye} = sauer eye position.
     *
     * @param hittable false for teammates / players of unknown team: they still physically block rays and
     *                 projectiles exactly like in the real client (a ray stops at the first player it touches,
     *                 a rocket explodes on them), but they never appear in a hit list. A ray stopped by a
     *                 non-hittable player therefore hits nobody at all (the real client would have damaged the
     *                 teammate instead of the player behind it).
     */
    public record Target(int cn, int lifeSequence, V3 eye, boolean hittable) {
        /** Hittable target (non-team modes / tests). */
        public Target(int cn, int lifeSequence, V3 eye) { this(cn, lifeSequence, eye, true); }
    }

    /**
     * Result of a shot.
     *
     * @param to    end point sent in N_SHOOT (clipped to range/geometry, spread applied for CG/pistol)
     * @param rays  visual end points (shotgun pellets, shortened at victims); for single-ray guns one entry
     * @param hits  hit list for N_SHOOT
     * @param victims cn → damage (for local effects)
     */
    public record ShotResult(V3 from, V3 to, List<V3> rays, List<Hit> hits, Map<Integer, Integer> victims) {}

    /**
     * weapon.cpp shoot(d, targ) from the point of view of the local player.
     *
     * @param targ    crosshair world position (worldpos)
     * @param selfCn  shooter (excluded from intersectclosest)
     * @param quad    shooter has quad damage
     */
    public static ShotResult shoot(int gun, V3 from, V3 targ, SauerRay.World world, List<Target> targets, int selfCn,
                                   boolean quad, DoubleSupplier rnd) {
        GunInfo g = Game.gun(gun);
        V3 to = targ;
        V3 dir = to.sub(from).safeNormalize();
        double dist = to.dist(from);
        double shorten = 0;
        if (g.range() > 0 && dist > g.range()) shorten = g.range();
        double barrier = world.raycube(from, dir, dist);
        if (barrier > 0 && barrier < dist && (shorten == 0 || barrier < shorten)) shorten = barrier;
        if (shorten != 0) to = dir.mul(shorten).add(from);

        List<V3> rays = new ArrayList<>();
        if (g.rays() > 1) for (int i = 0; i < g.rays(); i++) rays.add(SauerRay.offsetRay(world, from, to, g.spread(), g.range(), rnd));
        else if (g.spread() > 0) to = SauerRay.offsetRay(world, from, to, g.spread(), g.range(), rnd);

        List<Hit> hits = new ArrayList<>();
        Map<Integer, Integer> victims = new LinkedHashMap<>();
        if (g.projSpeed() == 0) {
            int qdam = g.damage() * (quad ? 4 : 1);
            if (g.rays() > 1) {
                Target[] hit = new Target[rays.size()];
                for (int i = 0; i < rays.size(); i++) {
                    Closest c = intersectClosest(from, rays.get(i), targets, selfCn);
                    if (c != null) {
                        hit[i] = c.target;
                        rays.set(i, shortenTo(from, rays.get(i), c.dist));
                    }
                }
                V3 hdir = to.sub(from).safeNormalize();
                double hdist = from.dist(to);
                for (int i = 0; i < hit.length; i++) {
                    if (hit[i] == null) continue;
                    Target o = hit[i];
                    if (!o.hittable()) { hit[i] = null; continue; } // pellet absorbed by a teammate
                    int num = 1;
                    for (int j = i + 1; j < hit.length; j++) if (hit[j] == o) { hit[j] = null; num++; }
                    hit[i] = null;
                    hits.add(new Hit(o.cn(), o.lifeSequence(), (float) hdist, num, (float) hdir.x(), (float) hdir.y(), (float) hdir.z()));
                    victims.merge(o.cn(), num * qdam, Integer::sum);
                }
            } else {
                Closest c = intersectClosest(from, to, targets, selfCn);
                if (c != null) {
                    to = shortenTo(from, to, c.dist);
                    V3 hdir = to.sub(from).safeNormalize();
                    if (c.target.hittable()) hits.add(new Hit(c.target.cn(), c.target.lifeSequence(), (float) from.dist(to), 1,
                            (float) hdir.x(), (float) hdir.y(), (float) hdir.z()));
                    if (c.target.hittable()) victims.put(c.target.cn(), qdam);
                }
                rays.add(to);
            }
        } else rays.add(to);
        return new ShotResult(from, to, rays, hits, victims);
    }

    record Closest(Target target, double dist) {}

    static Closest intersectClosest(V3 from, V3 to, List<Target> targets, int selfCn) {
        Closest best = null;
        for (Target t : targets) {
            if (t.cn() == selfCn) continue;
            double d = SauerRay.intersectPlayer(t.eye(), from, to);
            if (d < 0) continue;
            if (best == null || d < best.dist) best = new Closest(t, d);
        }
        return best;
    }

    /** weapon.cpp shorten(). */
    static V3 shortenTo(V3 from, V3 target, double dist) {
        return target.sub(from).mul(Math.min(1.0, dist)).add(from);
    }

    // ------------------------------------------------------------------ explosions

    /** Splash entry: hit plus the damage the client computes locally (for self push / effects). */
    public record Splash(Hit hit, int damage, V3 dir) {}

    /**
     * weapon.cpp explode() (local part) + radialeffect(): splash hits around {@code v}.
     *
     * @param safeCn direct-hit victim excluded from the splash (-1 = none)
     * @param ownerCn the shooter (self damage halved, push dir not sent)
     */
    public static List<Splash> explode(int gun, V3 v, List<Target> alive, int safeCn, int ownerCn, boolean quad) {
        GunInfo g = Game.gun(gun);
        int qdam = g.damage() * (quad ? 4 : 1);
        List<Splash> out = new ArrayList<>();
        for (Target o : alive) {
            if (o.eye().reject(v, RADIUS + g.expRad()) || o.cn() == safeCn) continue;
            if (!o.hittable() && o.cn() != ownerCn) continue; // never splash a teammate
            SauerRay.ProjDist pd = SauerRay.projDist(o.eye(), v);
            if (pd.dist() < g.expRad()) {
                int damage = (int) (qdam * (1 - pd.dist() / EXP_DISTSCALE / g.expRad()));
                boolean self = o.cn() == ownerCn;
                if (self) damage /= EXP_SELFDAMDIV;
                V3 d = self ? V3.ZERO : pd.dir();
                out.add(new Splash(new Hit(o.cn(), o.lifeSequence(), (float) pd.dist(), 1, (float) d.x(), (float) d.y(), (float) d.z()),
                        damage, pd.dir()));
            }
        }
        return out;
    }

    /** Direct projectile hit (projdamage): full damage at dist 0, dir from projdist. Null for a non-hittable target. */
    public static Splash directHit(int gun, Target o, V3 v, boolean quad) {
        if (!o.hittable()) return null;
        int qdam = Game.gun(gun).damage() * (quad ? 4 : 1);
        SauerRay.ProjDist pd = SauerRay.projDist(o.eye(), v);
        V3 d = pd.dir();
        return new Splash(new Hit(o.cn(), o.lifeSequence(), 0f, 1, (float) d.x(), (float) d.y(), (float) d.z()), qdam, d);
    }

    /** fpsent::hitpush velocity change in units/s. */
    public static V3 hitPushVelocity(int gun, int damage, V3 dir, boolean selfExplosion) {
        GunInfo g = Game.gun(gun);
        double k = (selfExplosion && g.expRad() > 0 ? EXP_SELFPUSH : 1.0) * g.hitPush() * damage / 100.0;
        return dir.mul(k);
    }
}
