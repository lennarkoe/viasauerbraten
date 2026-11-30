package dev.viasauerbraten.bridge.game;

import dev.viasauerbraten.map.Cube;
import dev.viasauerbraten.map.Mat;
import dev.viasauerbraten.map.SauerMap;

import java.util.function.DoubleSupplier;

/**
 * Ray / hitbox math of fpsgame/weapon.cpp and shared/geom.cpp, in sauer units.
 * Pure functions (no Minestom), unit tested.
 */
public final class SauerRay {
    private SauerRay() {}

    /** World ray caster (engine raycube with RAY_CLIPMAT|RAY_ALPHAPOLY). */
    @FunctionalInterface
    public interface World {
        /**
         * Distance from {@code o} along unit {@code dir} to the first solid geometry. If {@code maxDist > 0}
         * the result is at most maxDist; with maxDist == 0 a ray leaving the world returns the distance
         * to the world border (engine semantics).
         */
        double raycube(V3 o, V3 dir, double maxDist);

        World EMPTY = (o, d, m) -> m > 0 ? m : 1e6;
    }

    // ------------------------------------------------------------------ octree ray march

    /** {@link World} over a parsed map: walks the octree leaf by leaf, steps finely inside non-empty leaves. */
    public static World of(SauerMap map) {
        return (o, dir, maxDist) -> raycube(map, o, dir, maxDist);
    }

    static final double FINE_STEP = 0.05, EPS = 1e-4;

    public static double raycube(SauerMap map, V3 o, V3 d, double maxDist) {
        if (d.isZero()) return 0;
        int ws = map.worldSize();
        double t = 0;
        // ray origin outside the world: clip into it (CHECKINSIDEWORLD)
        if (!inside(o, ws)) {
            double enter = enterWorld(o, d, ws);
            if (enter < 0) return maxDist > 0 ? maxDist : 0;
            t = enter + EPS;
        }
        for (int guard = 0; guard < 100000; guard++) {
            if (maxDist > 0 && t >= maxDist) return maxDist;
            double px = o.x() + d.x() * t, py = o.y() + d.y() * t, pz = o.z() + d.z() * t;
            if (px < 0 || py < 0 || pz < 0 || px >= ws || py >= ws || pz >= ws) return maxDist > 0 ? maxDist : t;
            SauerMap.Leaf leaf = map.leafAt(px, py, pz);
            if (leaf == null) return maxDist > 0 ? maxDist : t;
            Cube c = leaf.cube();
            double tExit = exitT(o, d, leaf.ox(), leaf.oy(), leaf.oz(), leaf.size());
            if (isClipped(c.material) || c.isEntirelySolid()) return clampHit(t, maxDist);
            if (!c.isEmpty()) {
                double k = 8.0 / leaf.size();
                double step = Math.min(FINE_STEP, leaf.size() / 32.0);
                for (double tt = t; tt < tExit; tt += step) {
                    double qx = o.x() + d.x() * tt, qy = o.y() + d.y() * tt, qz = o.z() + d.z() * tt;
                    if (c.containsLocal((qx - leaf.ox()) * k, (qy - leaf.oy()) * k, (qz - leaf.oz()) * k))
                        return clampHit(tt, maxDist);
                }
            }
            t = Math.max(tExit, t) + EPS;
        }
        return maxDist > 0 ? maxDist : t;
    }

    private static double clampHit(double t, double maxDist) { return maxDist > 0 ? Math.min(t, maxDist) : t; }

    /** RAY_CLIPMAT: isclipped(material & MATF_VOLUME) == glass. */
    static boolean isClipped(int material) { return (material & Mat.VOLUME) == Mat.GLASS; }

    private static boolean inside(V3 p, int ws) {
        return p.x() >= 0 && p.y() >= 0 && p.z() >= 0 && p.x() < ws && p.y() < ws && p.z() < ws;
    }

    private static double exitT(V3 o, V3 d, double lx, double ly, double lz, double size) {
        double t = Double.POSITIVE_INFINITY;
        t = Math.min(t, axisExit(o.x(), d.x(), lx, size));
        t = Math.min(t, axisExit(o.y(), d.y(), ly, size));
        t = Math.min(t, axisExit(o.z(), d.z(), lz, size));
        return t;
    }

    private static double axisExit(double o, double d, double lo, double size) {
        if (d > 0) return (lo + size - o) / d;
        if (d < 0) return (lo - o) / d;
        return Double.POSITIVE_INFINITY;
    }

    private static double enterWorld(V3 o, V3 d, int ws) {
        double tmin = 0, tmax = Double.POSITIVE_INFINITY;
        double[] oo = {o.x(), o.y(), o.z()}, dd = {d.x(), d.y(), d.z()};
        for (int i = 0; i < 3; i++) {
            if (dd[i] == 0) { if (oo[i] < 0 || oo[i] >= ws) return -1; continue; }
            double a = (0 - oo[i]) / dd[i], b = (ws - oo[i]) / dd[i];
            tmin = Math.max(tmin, Math.min(a, b));
            tmax = Math.min(tmax, Math.max(a, b));
        }
        return tmin <= tmax ? tmin : -1;
    }

    // ------------------------------------------------------------------ geom.cpp linecylinderintersect

    /**
     * Segment from→to against the capped cylinder start→end with {@code radius}. Returns the hit parameter
     * in [0,1] along the segment, or -1 for no hit (exact port of geom.cpp).
     */
    public static double lineCylinderIntersect(V3 from, V3 to, V3 start, V3 end, double radius) {
        V3 d = end.sub(start), m = from.sub(start), n = to.sub(from);
        double md = m.dot(d), nd = n.dot(d), dd = d.squaredLen();
        if (md < 0 && md + nd < 0) return -1;
        if (md > dd && md + nd > dd) return -1;
        double nn = n.squaredLen(), mn = m.dot(n), a = dd * nn - nd * nd, k = m.squaredLen() - radius * radius,
                c = dd * k - md * md, dist;
        if (Math.abs(a) < 0.005) {
            if (c > 0) return -1;
            if (md < 0) dist = -mn / nn;
            else if (md > dd) dist = (nd - mn) / nn;
            else dist = 0;
            return dist;
        } else if (c > 0) {
            double b = dd * mn - nd * md, discrim = b * b - a * c;
            if (discrim < 0) return -1;
            dist = (-b - Math.sqrt(discrim)) / a;
        } else dist = 0;
        double offset = md + dist * nd;
        if (offset < 0) {
            if (nd <= 0) return -1;
            dist = -md / nd;
            if (k + dist * (2 * mn + dist * nn) > 0) return -1;
        } else if (offset > dd) {
            if (nd >= 0) return -1;
            dist = (dd - md) / nd;
            if (k + dd - 2 * md + dist * (2 * (mn - nd) + dist * nn) > 0) return -1;
        }
        return dist >= 0 && dist <= 1 ? dist : -1;
    }

    /** weapon.cpp intersect(): segment vs player cylinder (eye - eyeheight .. eye + aboveeye, radius). */
    public static double intersectPlayer(V3 eye, V3 from, V3 to) {
        V3 bottom = eye.withZ(eye.z() - 14.0), top = eye.withZ(eye.z() + 1.0);
        return lineCylinderIntersect(from, to, bottom, top, 4.1);
    }

    // ------------------------------------------------------------------ offsetray

    /** weapon.cpp offsetray(): random spread around {@code to}, then re-cast against the world up to range. */
    public static V3 offsetRay(World w, V3 from, V3 to, int spread, double range, DoubleSupplier rnd) {
        V3 off;
        do off = new V3(rnd.getAsDouble() - 0.5, rnd.getAsDouble() - 0.5, rnd.getAsDouble() - 0.5);
        while (off.squaredLen() > 0.5 * 0.5);
        off = off.mul((to.dist(from) / 1024) * spread);
        off = new V3(off.x(), off.y(), off.z() / 2);
        V3 dest = off.add(to);
        if (!dest.equals(from)) {
            V3 dir = dest.sub(from).safeNormalize();
            dest = dir.mul(w.raycube(from, dir, range)).add(from);
        }
        return dest;
    }

    /** projdist(): distance from the explosion to the middle of the player's box and the push direction. */
    public record ProjDist(double dist, V3 dir) {}

    public static ProjDist projDist(V3 eye, V3 v) {
        V3 middle = eye.withZ(eye.z() + (1.0 - 14.0) / 2);
        V3 dir = middle.sub(v);
        double dist = dir.len();
        dir = dist > 0 ? dir.mul(1 / dist) : V3.ZERO;
        if (dist < 0) dist = 0;
        return new ProjDist(dist, dir);
    }
}
