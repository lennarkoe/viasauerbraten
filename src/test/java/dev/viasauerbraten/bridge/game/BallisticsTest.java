package dev.viasauerbraten.bridge.game;

import dev.viasauerbraten.map.OgzLoader;
import dev.viasauerbraten.map.SauerMap;
import dev.viasauerbraten.sauer.Hit;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.util.List;
import java.util.Random;

import static dev.viasauerbraten.sauer.Game.*;
import static org.junit.jupiter.api.Assertions.*;

/** Hand-computed cases for the weapon.cpp / geom.cpp ports. */
class BallisticsTest {
    static final double EPS = 1e-6;

    // ------------------------------------------------------------------ linecylinderintersect

    @Test
    void segmentThroughCylinderAxisHitsAtRadius() {
        // eye (0,0,10): cylinder z -4..11, radius 4.1; segment along +y at eye height
        double t = SauerRay.intersectPlayer(new V3(0, 0, 10), new V3(0, -20, 10), new V3(0, 20, 10));
        assertEquals((20 - 4.1) / 40, t, 1e-5);
    }

    @Test
    void segmentMissesBesideCylinder() {
        assertEquals(-1, SauerRay.intersectPlayer(new V3(0, 0, 10), new V3(5, -20, 10), new V3(5, 20, 10)));
        // tangent-ish but inside radius: x = 4.0 hits
        assertTrue(SauerRay.intersectPlayer(new V3(0, 0, 10), new V3(4, -20, 10), new V3(4, 20, 10)) > 0);
    }

    @Test
    void aboveHeadAndBelowFeetMiss() {
        V3 eye = new V3(0, 0, 10);
        assertEquals(-1, SauerRay.intersectPlayer(eye, new V3(0, -20, 11.5), new V3(0, 20, 11.5))); // aboveeye = 1
        assertTrue(SauerRay.intersectPlayer(eye, new V3(0, -20, 10.9), new V3(0, 20, 10.9)) > 0);
        assertEquals(-1, SauerRay.intersectPlayer(eye, new V3(0, -20, -4.5), new V3(0, 20, -4.5))); // eyeheight = 14
        assertTrue(SauerRay.intersectPlayer(eye, new V3(0, -20, -3.9), new V3(0, 20, -3.9)) > 0);
    }

    @Test
    void verticalSegmentHitsTopCap() {
        double t = SauerRay.intersectPlayer(new V3(0, 0, 10), new V3(1, 1, 30), new V3(1, 1, -30));
        assertEquals((30 - 11) / 60.0, t, 1e-5);
    }

    @Test
    void segmentStartingInsideHitsAtZeroAndShortSegmentMisses() {
        assertEquals(0, SauerRay.intersectPlayer(new V3(0, 0, 10), new V3(0, 0, 5), new V3(0, 40, 5)), EPS);
        assertEquals(-1, SauerRay.intersectPlayer(new V3(0, 0, 10), new V3(0, -20, 10), new V3(0, -10, 10)));
    }

    // ------------------------------------------------------------------ shoot()

    static Ballistics.Target target(int cn, double x, double y, double z) { return new Ballistics.Target(cn, 3, new V3(x, y, z)); }

    @Test
    void rifleHitDistanceAndDirection() {
        Ballistics.ShotResult r = Ballistics.shoot(GUN_RIFLE, new V3(100, 100, 50), new V3(100, 300, 50), SauerRay.World.EMPTY,
                List.of(target(7, 100, 150, 55)), 0, false, new Random(1)::nextDouble);
        assertEquals(1, r.hits().size());
        Hit h = r.hits().getFirst();
        assertEquals(7, h.target());
        assertEquals(3, h.lifeSequence());
        assertEquals(1, h.rays());
        assertEquals(50 - 4.1, h.dist(), 1e-3);         // distance to the cylinder surface
        assertEquals(1.0, h.dirY(), 1e-6);
        assertEquals(new V3(100, 100 + 45.9, 50).y(), r.to().y(), 1e-3); // to shortened at the victim
        assertEquals(100, r.victims().get(7));
    }

    @Test
    void shooterIsNeverItsOwnTarget() {
        Ballistics.ShotResult r = Ballistics.shoot(GUN_RIFLE, new V3(0, 0, 10), new V3(0, 300, 10), SauerRay.World.EMPTY,
                List.of(target(1, 0, 0, 10)), 1, false, new Random(1)::nextDouble);
        assertTrue(r.hits().isEmpty());
    }

    @Test
    void rangeClipsTarget() {
        Ballistics.ShotResult r = Ballistics.shoot(GUN_RIFLE, new V3(0, 0, 0), new V3(0, 3000, 0), SauerRay.World.EMPTY,
                List.of(), 0, false, new Random(1)::nextDouble);
        assertEquals(2048, r.to().y(), 1e-6); // server rejects from.dist(to) > range + 1
        // fist: range 14
        Ballistics.ShotResult f = Ballistics.shoot(GUN_FIST, new V3(0, 0, 0), new V3(0, 100, 0), SauerRay.World.EMPTY,
                List.of(target(2, 0, 20, 5)), 0, false, new Random(1)::nextDouble);
        assertEquals(14, f.to().y(), 1e-6);
        assertTrue(f.hits().isEmpty());
        Ballistics.ShotResult f2 = Ballistics.shoot(GUN_FIST, new V3(0, 0, 0), new V3(0, 100, 0), SauerRay.World.EMPTY,
                List.of(target(2, 0, 12, 5)), 0, true, new Random(1)::nextDouble);
        assertEquals(1, f2.hits().size());
        assertEquals(200, f2.victims().get(2)); // quad
    }

    @Test
    void geometryBarrierShortensShot() {
        SauerRay.World wall = (o, d, max) -> max > 0 ? Math.min(30, max) : 30; // wall 30 units ahead
        Ballistics.ShotResult r = Ballistics.shoot(GUN_RIFLE, new V3(0, 0, 0), new V3(0, 500, 0), wall,
                List.of(target(2, 0, 100, 5)), 0, false, new Random(1)::nextDouble);
        assertEquals(30, r.to().y(), 1e-6);
        assertTrue(r.hits().isEmpty(), "victim behind the wall");
    }

    @Test
    void shotgunPelletsAreMergedPerVictim() {
        // at 16 units the spread offset is at most 0.5*16/1024*400 = 3.1 (< radius 4.1), z halved
        Ballistics.ShotResult r = Ballistics.shoot(GUN_SG, new V3(0, 0, 0), new V3(0, 16, 0), SauerRay.World.EMPTY,
                List.of(target(4, 0, 16, 4)), 0, false, new Random(42)::nextDouble);
        assertEquals(20, r.rays().size());
        assertEquals(1, r.hits().size());
        Hit h = r.hits().getFirst();
        assertEquals(20, h.rays());
        assertEquals(16, h.dist(), 1e-4); // sg uses the dist to the (unoffset) target point
        assertEquals(200, r.victims().get(4));
    }

    @Test
    void chaingunSpreadStaysNearAimAndWithinRange() {
        Random rnd = new Random(5);
        for (int i = 0; i < 200; i++) {
            Ballistics.ShotResult r = Ballistics.shoot(GUN_CG, new V3(0, 0, 0), new V3(0, 512, 0), SauerRay.World.EMPTY,
                    List.of(), 0, false, rnd::nextDouble);
            // offset ≤ 0.5*512/1024*100 = 25 in x, then re-cast to range 1024
            assertEquals(1024, r.to().len(), 1e-6);
            assertTrue(Math.abs(r.to().x()) <= 1024 * 25.0 / (512 - 25) + 1e-6);
        }
    }

    // ------------------------------------------------------------------ explosions

    @Test
    void grenadeSplashDamageFalloffAndSelfHalving() {
        V3 v = new V3(0, 0, 0);
        // middle of the box = eye - 6.5; put the middle 10 units above v
        Ballistics.Target other = target(5, 0, 0, 16.5), self = target(1, 0, 0, 16.5);
        List<Ballistics.Splash> s = Ballistics.explode(GUN_GL, v, List.of(self, other), -1, 1, false);
        assertEquals(2, s.size());
        // 90 * (1 - 10/1.5/45) = 76.67 → 76, self halved → 38
        assertEquals(38, s.get(0).damage());
        assertEquals(76, s.get(1).damage());
        assertEquals(10, s.get(1).hit().dist(), 1e-6);
        assertEquals(0, s.get(0).hit().dirZ(), EPS, "self push direction not sent");
        assertEquals(1, s.get(1).hit().dirZ(), EPS);
        assertEquals(1, s.get(0).dir().z(), EPS, "local self push direction");
    }

    @Test
    void splashRejectsFarTargetsAndTheDirectVictim() {
        V3 v = new V3(0, 0, 0);
        assertTrue(Ballistics.explode(GUN_RL, v, List.of(target(2, 50, 0, 6.5)), -1, 1, false).isEmpty());
        assertTrue(Ballistics.explode(GUN_RL, v, List.of(target(2, 30, 30, 6.5)), -1, 1, false).isEmpty()); // dist 42 > 40
        assertTrue(Ballistics.explode(GUN_RL, v, List.of(target(2, 5, 0, 6.5)), 2, 1, false).isEmpty());
        Ballistics.Splash d = Ballistics.directHit(GUN_RL, target(2, 5, 0, 6.5), v, true);
        assertEquals(480, d.damage());
        assertEquals(0, d.hit().dist());
    }

    @Test
    void rocketJumpPush() {
        // self rocket at full splash damage 60 (120/2), dir up: 2.5 * 160 * 60 / 100 = 240 units/s
        V3 p = Ballistics.hitPushVelocity(GUN_RL, 60, new V3(0, 0, 1), true);
        assertEquals(240, p.z(), 1e-9);
        V3 q = Ballistics.hitPushVelocity(GUN_RIFLE, 100, new V3(1, 0, 0), false);
        assertEquals(80, q.x(), 1e-9);
    }

    // ------------------------------------------------------------------ octree ray march on venice

    @Test
    void octreeMarchAgreesWithPointSampling() throws Exception {
        SauerMap m;
        try (InputStream in = getClass().getResourceAsStream("/maps/venice.ogz")) {
            assertNotNull(in);
            m = OgzLoader.load(in);
        }
        Random rnd = new Random(7);
        int ws = m.worldSize(), checked = 0, mismatches = 0;
        for (int i = 0; i < 20000 && checked < 300; i++) {
            V3 o = new V3(rnd.nextDouble() * ws, rnd.nextDouble() * ws, rnd.nextDouble() * ws / 2);
            if (m.isSolidAt(o.x(), o.y(), o.z())) continue;
            V3 d = new V3(rnd.nextGaussian(), rnd.nextGaussian(), rnd.nextGaussian()).safeNormalize();
            double fast = SauerRay.raycube(m, o, d, 400);
            double slow = 400;
            for (double t = 0; t < 400; t += 0.05) {
                V3 p = o.add(d.mul(t));
                if (p.x() < 0 || p.y() < 0 || p.z() < 0 || p.x() >= ws || p.y() >= ws || p.z() >= ws) { slow = 400; break; }
                if (m.isSolidAt(p.x(), p.y(), p.z()) || SauerRay.isClipped(m.materialAt(p.x(), p.y(), p.z()))) { slow = t; break; }
            }
            if (slow == 0) continue; // origin inside clip material
            // sub-0.05 slivers of deformed cubes may be sampled differently by the two step phases
            if (Math.abs(slow - fast) > 0.35) mismatches++;
            checked++;
        }
        assertTrue(checked > 100);
        assertTrue(mismatches <= checked / 50, mismatches + " of " + checked + " rays disagree");
        // straight down from the sky reaches some floor
        double down = SauerRay.raycube(m, new V3(ws / 2.0, ws / 2.0, ws - 1), new V3(0, 0, -1), 0);
        assertTrue(down > 0 && down < ws);
    }
}
