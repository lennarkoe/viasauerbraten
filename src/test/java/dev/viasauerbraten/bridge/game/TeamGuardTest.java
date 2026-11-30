package dev.viasauerbraten.bridge.game;

import dev.viasauerbraten.sauer.Game;
import dev.viasauerbraten.sauer.Hit;
import dev.viasauerbraten.sauer.N;
import dev.viasauerbraten.sauer.SauerBuf;
import dev.viasauerbraten.sauer.SauerClient;
import dev.viasauerbraten.sauer.SauerListener;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

import static dev.viasauerbraten.sauer.Game.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Friendly fire protection: no hit list sent by the proxy may ever contain a teammate (the server operator bans the
 * proxy IP for team kills). Covers every weapon path, splash, projectiles with team switches mid-flight, unknown
 * teams, bots and the server-report tripwire.
 */
class TeamGuardTest {
    static final int SELF = 0, INSTA_TEAM = 4, INSTA_FFA = 3;

    /** Mutable fake of the authoritative state. */
    static final class FakeView implements TeamGuard.View {
        int self = SELF, mode = INSTA_TEAM;
        String own = "good";
        final Map<Integer, String> teams = new HashMap<>();

        @Override public int selfCn() { return self; }
        @Override public int mode() { return mode; }
        @Override public String ownTeam() { return own; }
        @Override public String teamOf(int cn) { return teams.get(cn); }
    }

    final FakeView view = new FakeView();
    final AtomicLong clock = new AtomicLong(1_000_000);
    final List<String> warnings = new ArrayList<>();
    final TeamGuard guard = new TeamGuard(view, clock::get, warnings::add);

    static final int ENEMY = 1, MATE = 2, BOT_MATE = 3, BOT_ENEMY = 4, UNKNOWN = 5, NOTEAM = 6;

    {
        view.teams.put(ENEMY, "evil");
        view.teams.put(MATE, "good");
        view.teams.put(BOT_MATE, "good");
        view.teams.put(BOT_ENEMY, "evil");
        view.teams.put(NOTEAM, "");
        // UNKNOWN: no entry (client/team info not received)
    }

    Ballistics.Target t(int cn, double x, double y, double z) { return new Ballistics.Target(cn, 3, new V3(x, y, z), guard.isEnemy(cn)); }

    Ballistics.Target self(double x, double y, double z) { return new Ballistics.Target(SELF, 3, new V3(x, y, z), true); }

    static Set<Integer> cns(List<Hit> hits) {
        Set<Integer> s = new HashSet<>();
        for (Hit h : hits) s.add(h.target());
        return s;
    }

    // ================================================================== classification

    @Test
    void classification() {
        assertTrue(guard.isEnemy(ENEMY));
        assertTrue(guard.isEnemy(BOT_ENEMY));
        assertFalse(guard.isEnemy(MATE));
        assertFalse(guard.isEnemy(BOT_MATE));
        assertFalse(guard.isEnemy(UNKNOWN), "unknown client → teammate");
        assertFalse(guard.isEnemy(NOTEAM), "empty team → teammate");
        assertFalse(guard.isEnemy(SELF));
        assertFalse(guard.isEnemy(-1));
    }

    @Test
    void unknownOwnTeamOrModeMeansNobodyIsAnEnemy() {
        view.own = null;
        assertFalse(guard.isEnemy(ENEMY));
        view.own = "";
        assertFalse(guard.isEnemy(ENEMY));
        view.own = "good";
        view.mode = Integer.MIN_VALUE; // unknown / map change in progress
        assertFalse(guard.isEnemy(ENEMY));
        view.mode = Integer.MAX_VALUE;
        assertFalse(guard.isEnemy(ENEMY));
        view.mode = -1; // demo
        assertFalse(guard.isEnemy(ENEMY));
        view.mode = INSTA_TEAM;
        view.self = -1; // not connected
        assertFalse(guard.isEnemy(ENEMY));
    }

    @Test
    void ffaEveryKnownClientIsAnEnemy() {
        view.mode = INSTA_FFA;
        assertFalse(Game.mTeamMode(INSTA_FFA));
        assertTrue(guard.isEnemy(MATE));
        assertTrue(guard.isEnemy(BOT_MATE));
        assertTrue(guard.isEnemy(NOTEAM));
        assertFalse(guard.isEnemy(UNKNOWN), "still unknown client");
        view.own = null; // own team irrelevant in ffa
        assertTrue(guard.isEnemy(ENEMY));
    }

    @Test
    void everyTeamModeIsGuarded() {
        for (Game.GameMode gm : Game.GAMEMODES) {
            view.mode = gm.id();
            boolean expected = Game.mMp(gm.id()) && !Game.mDemo(gm.id()) && !Game.mTeamMode(gm.id());
            assertEquals(expected, guard.isEnemy(MATE), gm.name());
            assertEquals(Game.mMp(gm.id()) && !Game.mDemo(gm.id()), guard.isEnemy(ENEMY), gm.name());
        }
    }

    // ================================================================== hitscan (all hitscan guns + chainsaw)

    static final int[] HITSCAN = {GUN_FIST, GUN_SG, GUN_CG, GUN_RIFLE, GUN_PISTOL};

    /** Distance at which every pellet/spread ray still passes through a player 1 unit off the aim line. */
    static double near(int gun) { return gun == GUN_FIST ? 10 : 12; }

    @Test
    void teammateInFrontOfEnemyBlocksTheShotCompletely() {
        for (int gun : HITSCAN) {
            double d = near(gun);
            V3 from = new V3(0, 0, 10);
            List<Ballistics.Target> ts = List.of(t(ENEMY, 0, d + 2, 10), t(MATE, 0, d - 4, 10));
            Ballistics.ShotResult r = Ballistics.shoot(gun, from, new V3(0, 500, 10), SauerRay.World.EMPTY, ts, SELF, false, new Random(gun)::nextDouble);
            assertTrue(r.hits().isEmpty(), Game.gun(gun).name() + ": " + r.hits());
            assertTrue(r.victims().isEmpty());
            // the ray is stopped at the teammate (like the real client)
            for (V3 ray : r.rays()) assertTrue(ray.y() < d - 4, Game.gun(gun).name() + " ray " + ray);
            assertTrue(guard.guardShoot(gun, r.hits()).isEmpty());
        }
    }

    @Test
    void enemyInFrontOfTeammateIsHitAndTeammateIsNot() {
        for (int gun : HITSCAN) {
            double d = near(gun);
            List<Ballistics.Target> ts = List.of(t(MATE, 0, d + 6, 10), t(ENEMY, 0, d - 2, 10));
            Ballistics.ShotResult r = Ballistics.shoot(gun, new V3(0, 0, 10), new V3(0, 500, 10), SauerRay.World.EMPTY, ts, SELF, false, new Random(gun)::nextDouble);
            assertEquals(Set.of(ENEMY), cns(r.hits()), Game.gun(gun).name());
            assertEquals(r.hits(), guard.guardShoot(gun, r.hits()), "guard keeps enemy hits");
        }
    }

    @Test
    void botTeammatesAndUnknownPlayersBlockLikeTeammates() {
        for (int blocker : new int[]{BOT_MATE, UNKNOWN, NOTEAM}) {
            for (int gun : HITSCAN) {
                double d = near(gun);
                List<Ballistics.Target> ts = List.of(t(ENEMY, 0, d + 2, 10), t(blocker, 0, d - 4, 10));
                Ballistics.ShotResult r = Ballistics.shoot(gun, new V3(0, 0, 10), new V3(0, 500, 10), SauerRay.World.EMPTY, ts, SELF, false, new Random(gun)::nextDouble);
                assertTrue(r.hits().isEmpty(), "blocker " + blocker + " gun " + gun);
            }
        }
        // a lone bot enemy is hit
        Ballistics.ShotResult r = Ballistics.shoot(GUN_RIFLE, new V3(0, 0, 10), new V3(0, 500, 10), SauerRay.World.EMPTY,
                List.of(t(BOT_ENEMY, 0, 50, 10)), SELF, false, new Random(1)::nextDouble);
        assertEquals(Set.of(BOT_ENEMY), cns(r.hits()));
    }

    @Test
    void shotgunPelletsThatHitATeammateAreDroppedOthersCount() {
        // teammate half covering the enemy: pellets on the teammate are absorbed, the rest may hit the enemy
        Random rnd = new Random(3);
        for (int i = 0; i < 300; i++) {
            List<Ballistics.Target> ts = List.of(t(MATE, 4, 60, 10), t(ENEMY, -3, 90, 10));
            Ballistics.ShotResult r = Ballistics.shoot(GUN_SG, new V3(0, 0, 10), new V3(0, 500, 10), SauerRay.World.EMPTY, ts, SELF, false, rnd::nextDouble);
            assertFalse(cns(r.hits()).contains(MATE));
            int rays = r.hits().stream().mapToInt(Hit::rays).sum();
            assertTrue(rays <= 20);
        }
    }

    @Test
    void shootHardGuardDropsTeammatesSelfAndUnknownEvenIfAnEarlierLayerFailed() {
        List<Hit> forged = List.of(hit(ENEMY), hit(MATE), hit(BOT_MATE), hit(UNKNOWN), hit(SELF), hit(NOTEAM), hit(BOT_ENEMY));
        assertEquals(Set.of(ENEMY, BOT_ENEMY), cns(guard.guardShoot(GUN_RIFLE, forged)));
        view.own = null;
        assertTrue(guard.guardShoot(GUN_RIFLE, forged).isEmpty());
        assertTrue(guard.guardShoot(GUN_RIFLE, null).isEmpty());
    }

    static Hit hit(int cn) { return new Hit(cn, 3, 10, 1, 0, 1, 0); }

    // ================================================================== splash

    @Test
    void splashNeverIncludesTeammatesButKeepsEnemiesAndSelf() {
        for (int gun : new int[]{GUN_RL, GUN_GL}) {
            V3 v = new V3(0, 0, 0);
            List<Ballistics.Target> ts = List.of(self(3, 0, 16.5), t(MATE, 0, 3, 16.5), t(BOT_MATE, -3, 0, 16.5),
                    t(ENEMY, 0, -3, 16.5), t(UNKNOWN, 2, 2, 16.5));
            List<Ballistics.Splash> s = Ballistics.explode(gun, v, ts, -1, SELF, false);
            List<Hit> hits = s.stream().map(Ballistics.Splash::hit).toList();
            assertEquals(Set.of(SELF, ENEMY), cns(hits), Game.gun(gun).name());
            Set<Integer> atFire = guard.enemies(List.of(ENEMY, MATE, BOT_MATE, UNKNOWN));
            assertEquals(Set.of(ENEMY), atFire);
            assertEquals(Set.of(SELF, ENEMY), cns(guard.guardExplode(gun, 1, hits, atFire)));
        }
    }

    @Test
    void explodeHardGuard() {
        List<Hit> forged = List.of(hit(SELF), hit(ENEMY), hit(MATE), hit(UNKNOWN), hit(BOT_ENEMY));
        // enemy at fire and now
        assertEquals(Set.of(SELF, ENEMY, BOT_ENEMY), cns(guard.guardExplode(GUN_RL, 1, forged, Set.of(ENEMY, BOT_ENEMY, MATE, UNKNOWN))));
        // unknown snapshot: only self
        assertEquals(Set.of(SELF), cns(guard.guardExplode(GUN_RL, 1, forged, null)));
        // BOT_ENEMY wasn't an enemy at fire (e.g. joined/switched mid-flight)
        assertEquals(Set.of(SELF, ENEMY), cns(guard.guardExplode(GUN_GL, 1, forged, Set.of(ENEMY))));
    }

    // ================================================================== projectiles

    final List<List<Hit>> exploded = new ArrayList<>();
    final List<Set<Integer>> explodedAtFire = new ArrayList<>();

    Projectiles projectiles() {
        return new Projectiles(null, new Fx(null), () -> SauerRay.World.EMPTY, () -> (x, y, z) -> false);
    }

    /** Ticks until everything exploded; hits go through the hard guard like GameBridge.localExplode. */
    void run(Projectiles p, java.util.function.Supplier<List<Ballistics.Target>> targets, Runnable midFlight) {
        for (int i = 0; i < 400 && p.size() > 0; i++) {
            if (i == 3 && midFlight != null) midFlight.run();
            p.tick(20, targets.get(), SELF, (gun, id, at, hits, self, atFire) -> {
                exploded.add(guard.guardExplode(gun, id, hits, atFire));
                explodedAtFire.add(atFire);
                for (Hit h : hits) assertTrue(h.target() == SELF || guard.isEnemy(h.target()) && atFire.contains(h.target()),
                        "earlier layer let a non-enemy through: " + h);
            });
        }
        assertEquals(0, p.size(), "projectile never exploded");
    }

    @Test
    void rocketStoppedByTeammateDamagesNobodyButNearbyEnemiesAndSelf() {
        Projectiles p = projectiles();
        V3 from = new V3(0, 0, 10);
        p.rocket(true, SELF, 1, from, new V3(0, 300, 10), false, null, guard.enemies(view.teams.keySet()));
        // teammate at y=60, enemy right behind at y=70 (within splash), enemy far away at y=200 on the line
        run(p, () -> List.of(self(0, 0, 10), t(MATE, 0, 60, 10), t(ENEMY, 0, 70, 10), t(BOT_ENEMY, 0, 200, 10)), null);
        assertEquals(1, exploded.size());
        Set<Integer> hit = cns(exploded.getFirst());
        assertFalse(hit.contains(MATE));
        assertFalse(hit.contains(BOT_ENEMY), "rocket must stop at the teammate");
        assertTrue(hit.contains(ENEMY), "enemy in splash radius of the explosion: " + exploded);
    }

    @Test
    void rocketJumpSelfDamageStillReported() {
        Projectiles p = projectiles();
        V3 from = new V3(0, 0, 10);
        p.rocket(true, SELF, 1, from, new V3(0, 0, -2), false, null, guard.enemies(view.teams.keySet()));
        run(p, () -> List.of(self(0, 0, 10), t(MATE, 3, 0, 10)), null);
        assertEquals(Set.of(SELF), cns(exploded.getFirst()));
    }

    @Test
    void grenadeSplashSkipsTeammates() {
        Projectiles p = projectiles();
        p.grenade(true, SELF, 1, new V3(0, 0, 10), new V3(0, 40, 10), false, null, guard.enemies(view.teams.keySet()));
        // grenade lands on/near the cluster: teammates and enemies around the target point
        run(p, () -> List.of(t(MATE, 0, 45, 4), t(BOT_MATE, 4, 42, 4), t(ENEMY, -4, 44, 4), t(UNKNOWN, 0, 38, 4)), null);
        assertEquals(1, exploded.size());
        Set<Integer> hit = cns(exploded.getFirst());
        assertFalse(hit.contains(MATE));
        assertFalse(hit.contains(BOT_MATE));
        assertFalse(hit.contains(UNKNOWN));
    }

    @Test
    void enemyThatBecomesTeammateMidFlightIsNotHit() {
        Projectiles p = projectiles();
        p.rocket(true, SELF, 1, new V3(0, 0, 10), new V3(0, 300, 10), false, null, guard.enemies(view.teams.keySet()));
        run(p, () -> List.of(t(ENEMY, 0, 100, 10)), () -> view.teams.put(ENEMY, "good"));
        assertTrue(cns(exploded.getFirst()).isEmpty());
    }

    @Test
    void weSwitchTeamMidFlight() {
        // we were "good", ENEMY "evil"; we switch to "evil": ENEMY is now a teammate, MATE now an enemy – neither may be hit
        Projectiles p = projectiles();
        p.grenade(true, SELF, 1, new V3(0, 0, 10), new V3(0, 40, 10), false, null, guard.enemies(view.teams.keySet()));
        run(p, () -> List.of(t(ENEMY, -3, 42, 4), t(MATE, 3, 42, 4)), () -> view.own = "evil");
        assertTrue(cns(exploded.getFirst()).isEmpty(), exploded.toString());
    }

    @Test
    void teammateThatBecomesEnemyMidFlightIsStillNotHit() {
        Projectiles p = projectiles();
        p.rocket(true, SELF, 1, new V3(0, 0, 10), new V3(0, 300, 10), false, null, guard.enemies(view.teams.keySet()));
        run(p, () -> List.of(t(MATE, 0, 100, 10)), () -> view.teams.put(MATE, "evil"));
        assertTrue(cns(exploded.getFirst()).isEmpty());
    }

    @Test
    void remoteProjectilesNeverReport() {
        Projectiles p = projectiles();
        p.rocket(false, ENEMY, 1, new V3(0, 0, 10), new V3(0, 100, 10), false, null);
        for (int i = 0; i < 100; i++) p.tick(20, List.of(self(0, 50, 10), t(MATE, 0, 60, 10)), SELF, (g, id, at, h, s, a) -> fail("remote reported"));
    }

    // ================================================================== tripwire

    @Test
    void serverReportedTeamKillBlocksAllHitsForCooldown() {
        assertFalse(guard.onDied(ENEMY, SELF));
        assertFalse(guard.onDamage(ENEMY, SELF, 100, 0));
        assertFalse(guard.onDied(MATE, ENEMY), "someone else's team kill");
        assertFalse(guard.onDied(SELF, SELF), "suicide");
        assertFalse(guard.blocked());
        assertTrue(warnings.isEmpty());

        assertTrue(guard.onDied(MATE, SELF));
        assertTrue(guard.blocked());
        assertEquals(1, warnings.size());
        assertTrue(guard.guardShoot(GUN_RIFLE, List.of(hit(ENEMY))).isEmpty());
        assertEquals(List.of(hit(SELF)), guard.guardExplode(GUN_RL, 1, List.of(hit(SELF), hit(ENEMY)), Set.of(ENEMY)),
                "self damage (rocket jump) still allowed");
        clock.addAndGet(TeamGuard.COOLDOWN_MS - 1);
        assertTrue(guard.blocked());
        clock.addAndGet(2);
        assertFalse(guard.blocked());
        assertEquals(List.of(hit(ENEMY)), guard.guardShoot(GUN_RIFLE, List.of(hit(ENEMY))));
    }

    @Test
    void serverReportedTeamDamageTripsAndUnknownTeamVictimTrips() {
        assertTrue(guard.onDamage(BOT_MATE, SELF, 50, 50));
        assertTrue(guard.blocked());
        clock.addAndGet(TeamGuard.COOLDOWN_MS + 1);
        assertTrue(guard.onDamage(UNKNOWN, SELF, 50, 50), "we should never have hit an unknown-team player");
        assertEquals(2, guard.trips());
    }

    @Test
    void damageFollowedByDiedWarnsOnceButExtendsCooldown() {
        assertTrue(guard.onDamage(MATE, SELF, 100, 0));
        clock.addAndGet(1000);
        assertTrue(guard.onDied(MATE, SELF));
        assertEquals(1, warnings.size());
        assertEquals(2, guard.trips());
        clock.addAndGet(TeamGuard.COOLDOWN_MS - 500);
        assertTrue(guard.blocked(), "cool-down counted from the last report");
    }

    @Test
    void ffaKillsNeverTrip() {
        view.mode = INSTA_FFA;
        assertFalse(guard.onDied(MATE, SELF));
        assertFalse(guard.onDamage(MATE, SELF, 100, 0));
        assertFalse(guard.blocked());
    }

    // ================================================================== property test

    @Test
    void randomizedNoHitListEverContainsATeammate() {
        Random rnd = new Random(20261129);
        String[] teamPool = {"good", "evil", "", null};
        int nonEmpty = 0;
        for (int round = 0; round < 3000; round++) {
            view.teams.clear();
            view.mode = rnd.nextInt(10) == 0 ? INSTA_FFA : rnd.nextInt(20) == 0 ? Integer.MIN_VALUE : INSTA_TEAM;
            view.own = rnd.nextInt(15) == 0 ? null : rnd.nextBoolean() ? "good" : "evil";
            int n = 1 + rnd.nextInt(8);
            List<Ballistics.Target> ts = new ArrayList<>();
            V3 from = new V3(0, 0, 10);
            ts.add(self(0, 0, 10));
            for (int cn = 1; cn <= n; cn++) {
                String team = teamPool[rnd.nextInt(teamPool.length)];
                if (team != null) view.teams.put(cn, team);
                double y = 5 + rnd.nextDouble() * 120, x = (rnd.nextDouble() - 0.5) * 30, z = 10 + (rnd.nextDouble() - 0.5) * 10;
                ts.add(t(cn, x, y, z));
            }
            V3 aim = new V3((rnd.nextDouble() - 0.5) * 40, 200, 10 + (rnd.nextDouble() - 0.5) * 10);
            int gun = rnd.nextInt(GUN_PISTOL + 1);
            Ballistics.ShotResult r = Ballistics.shoot(gun, from, aim, SauerRay.World.EMPTY, ts, SELF, rnd.nextBoolean(), rnd::nextDouble);
            assertNoTeammate(r.hits(), false, "shoot gun " + gun);
            List<Hit> sent = guard.guardShoot(gun, r.hits());
            assertEquals(r.hits(), sent, "earlier layer and hard guard must agree");
            nonEmpty += sent.isEmpty() ? 0 : 1;

            // splash at a random point (incl. ourselves)
            V3 v = new V3((rnd.nextDouble() - 0.5) * 30, rnd.nextDouble() * 120, 10);
            int pg = rnd.nextBoolean() ? GUN_RL : GUN_GL;
            List<Hit> splash = Ballistics.explode(pg, v, ts, -1, SELF, false).stream().map(Ballistics.Splash::hit).toList();
            assertNoTeammate(splash, true, "explode");
            assertNoTeammate(guard.guardExplode(pg, 1, splash, guard.enemies(view.teams.keySet())), true, "explode guard");

            // forged lists straight into the hard guard
            List<Hit> forged = new ArrayList<>();
            for (int cn = 0; cn <= n + 1; cn++) forged.add(hit(cn));
            assertNoTeammate(guard.guardShoot(gun, forged), false, "forged shoot");
            assertNoTeammate(guard.guardExplode(pg, 1, forged, Set.copyOf(view.teams.keySet())), true, "forged explode");
        }
        assertTrue(nonEmpty > 100, "test must also produce real enemy hits: " + nonEmpty);
    }

    /** Independent oracle (deliberately not using TeamGuard.isEnemy). */
    void assertNoTeammate(List<Hit> hits, boolean selfAllowed, String what) {
        for (Hit h : hits) {
            if (h.target() == SELF) { assertTrue(selfAllowed, what + ": self in N_SHOOT"); continue; }
            String theirs = view.teams.get(h.target());
            assertTrue(Game.mMp(view.mode) && theirs != null, what + ": unknown " + h);
            if (Game.mTeamMode(view.mode)) {
                assertNotNull(view.own, what);
                assertFalse(view.own.isEmpty() || theirs.isEmpty() || theirs.equals(view.own), what + ": TEAMMATE " + h + " team " + theirs);
            }
        }
    }

    // ================================================================== with the real protocol state

    static void parse(SauerClient c, SauerBuf p) throws Exception {
        Method m = SauerClient.class.getDeclaredMethod("parseMessages", int.class, SauerBuf.class, int.class);
        m.setAccessible(true);
        m.invoke(c, -1, SauerBuf.wrap(p.toByteArray()), 1);
    }

    @Test
    void authoritativeTeamsFromServerMessages() throws Exception {
        String[] auth = {null};
        int[] bridgeMode = {Integer.MIN_VALUE};
        SauerClient c = new SauerClient(new SauerListener() {
            @Override public void setTeam(int cn, String team, int reason) { if (cn == 7) auth[0] = team; }
            @Override public void mapChange(String map, int mode, boolean items) { bridgeMode[0] = mode; }
        });
        Field f = SauerClient.class.getDeclaredField("clientNum");
        f.setAccessible(true);
        f.setInt(c, 7);
        TeamGuard g = new TeamGuard(TeamGuard.sauerView(c, () -> bridgeMode[0], () -> auth[0]), clock::get, warnings::add);

        // before the welcome nothing is known
        assertFalse(g.isEnemy(1));

        SauerBuf p = new SauerBuf();
        p.putInt(N.WELCOME);
        p.putInt(N.MAPCHANGE).putString("complex").putInt(INSTA_TEAM).putInt(0);
        p.putInt(N.INITCLIENT).putInt(1).putString("enemy").putString("evil").putInt(0);
        p.putInt(N.INITCLIENT).putInt(2).putString("mate").putString("good").putInt(0);
        p.putInt(N.INITAI).putInt(3).putInt(1).putInt(1).putInt(80).putInt(0).putString("botmate").putString("good");
        p.putInt(N.INITAI).putInt(4).putInt(1).putInt(1).putInt(80).putInt(0).putString("botenemy").putString("evil");
        parse(c, p);
        assertFalse(g.isEnemy(1), "own N_SETTEAM not received yet");

        p = new SauerBuf();
        p.putInt(N.SETTEAM).putInt(7).putString("good").putInt(-1);
        parse(c, p);
        assertTrue(g.isEnemy(1));
        assertFalse(g.isEnemy(2));
        assertFalse(g.isEnemy(3), "bot of our team");
        assertTrue(g.isEnemy(4));
        assertFalse(g.isEnemy(9), "unknown cn");

        // a cn known only from another message (no N_INITCLIENT yet) is unknown
        p = new SauerBuf();
        p.putInt(N.SPECTATOR).putInt(9).putInt(0);
        parse(c, p);
        assertNotNull(c.client(9));
        assertFalse(g.isEnemy(9));

        // we switch team (/team evil → server N_SETTEAM reason 0)
        p = new SauerBuf();
        p.putInt(N.SETTEAM).putInt(7).putString("evil").putInt(0);
        parse(c, p);
        assertFalse(g.isEnemy(1));
        assertTrue(g.isEnemy(2));
        assertTrue(g.isEnemy(3));
        assertFalse(g.isEnemy(4));

        // master forces the enemy into our team (reason 1)
        p = new SauerBuf();
        p.putInt(N.SETTEAM).putInt(2).putString("evil").putInt(1);
        parse(c, p);
        assertFalse(g.isEnemy(2));

        // tripwire with real state: we killed cn 2 (now our teammate)
        assertTrue(g.onDied(2, 7));
        assertTrue(g.blocked());
        clock.addAndGet(TeamGuard.COOLDOWN_MS + 1);

        // map change: until the bridge processed it, nobody is an enemy
        p = new SauerBuf();
        p.putInt(N.MAPCHANGE).putString("dust2").putInt(INSTA_FFA).putInt(0);
        int before = bridgeMode[0];
        parse(c, p);
        int after = bridgeMode[0];
        bridgeMode[0] = before;
        assertFalse(g.isEnemy(1), "map change in progress");
        bridgeMode[0] = after;
        assertTrue(g.isEnemy(2), "ffa: everyone is an enemy");

        // client disconnects: unknown again
        p = new SauerBuf();
        p.putInt(N.CDIS).putInt(1);
        parse(c, p);
        assertFalse(g.isEnemy(1));
    }
}
