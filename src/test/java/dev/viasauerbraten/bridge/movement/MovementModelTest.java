package dev.viasauerbraten.bridge.movement;

import dev.viasauerbraten.map.LoadedMap;
import dev.viasauerbraten.map.MapEntities;
import dev.viasauerbraten.map.MapRepository;
import dev.viasauerbraten.sauer.Game;
import net.minestom.server.coordinate.Vec;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class MovementModelTest {

    @Test
    void physicsProfileMatchesSauerSpeedsAndJump() {
        double walk = PhysicsProfile.groundSpeed(PhysicsProfile.MOVEMENT_SPEED, PhysicsProfile.AIR_DRAG_MODIFIER, false);
        double sprint = PhysicsProfile.groundSpeed(PhysicsProfile.MOVEMENT_SPEED, PhysicsProfile.AIR_DRAG_MODIFIER, true);
        double[] jump = PhysicsProfile.jump(PhysicsProfile.JUMP_STRENGTH, PhysicsProfile.GRAVITY, PhysicsProfile.AIR_DRAG_MODIFIER);
        double[] vanilla = PhysicsProfile.jump(0.42, 0.08, 1);
        double air = PhysicsProfile.airSpeedAfter(sprint + 4, (int) jump[1], PhysicsProfile.AIR_DRAG_MODIFIER, true);
        double airVanilla = PhysicsProfile.airSpeedAfter(sprint + 4, (int) jump[1], 1, true);
        System.out.printf("walk %.2f b/s (%.0f u/s), sprint %.2f b/s (%.0f u/s), jump apex %.2f blocks in %.0f ticks (vanilla %.2f), "
                        + "air speed after jump %.1f b/s (vanilla drag %.1f)%n",
                walk, walk * 8, sprint, sprint * 8, jump[0], jump[1], vanilla[0], air, airVanilla);
        assertEquals(12.5, walk, 0.2);
        assertEquals(16.25, sprint, 0.3);
        assertEquals(19.76 / 8, jump[0], 0.05, "apex like the real sauer jump (19.8 u, live recording 19.6 u)");
        assertEquals(14, jump[1], 1, "~0.7 s in the air like sauer (720 ms)");
        assertTrue(Math.abs(vanilla[0] - 1.25) < 0.02, "model reproduces the vanilla 1.25 block jump");
    }

    @Test
    void sauerFlightMapping() {
        double[] s = SauerFlight.sauer(0, 125);
        System.out.printf("sauer jump without input: apex %.1f units, %d ms%n", s[0], (int) s[1]);
        assertEquals(20.4, s[0], 0.5);
        Vec v = SauerFlight.toMc(0, 300, 500); // a typical jumppad (attr1 40, attr2 30)
        double[] mc = PhysicsProfile.jump(v.y() / 20, PhysicsProfile.GRAVITY, PhysicsProfile.AIR_DRAG_MODIFIER);
        double[] sj = SauerFlight.sauer(300, 500);
        System.out.printf("jumppad (0,300,500) -> mc %s b/s, apex mc %.2f b vs sauer %.2f b%n", v, mc[0], sj[0] / 8);
        assertEquals(sj[0] / 8, mc[0], 0.1);
        assertTrue(v.z() > 0, "sauer +y is MC +z (same handedness, no mirroring)");
    }

    @Test
    void spawnPickerHonoursTagsAndAvoidsEnemies() throws Exception {
        LoadedMap map = new MapRepository(Path.of("build/tmpcache-offline"), MapRepository.DEFAULT_SVN, false).load("venice");
        MapEntities ents = map.entities();
        int insta = -1;
        for (Game.GameMode m : Game.GAMEMODES) if (m.name().equals("insta team")) insta = m.id();
        assertTrue(insta != -1);
        assertEquals(0, SpawnPicker.spawnTag(insta, "good"));
        Map<Integer, Integer> hist = new HashMap<>();
        Random r = new Random(1);
        // an enemy standing on the first start: that start should (almost) never be picked
        MapEntities.Ent first = ents.playerStarts().getFirst();
        List<SpawnPicker.Other> others = List.of(new SpawnPicker.Other(first.sauerPos().x(), first.sauerPos().y(),
                first.sauerPos().z() + 14, true, "evil"));
        for (int i = 0; i < 2000; i++) hist.merge(SpawnPicker.pick(ents, insta, "good", others, r).index(), 1, Integer::sum);
        System.out.println("playerstarts " + ents.playerStarts().stream().map(e -> e.index() + "/team" + e.attr2()).toList() + " picks " + hist);
        assertNull(hist.get(first.index()), "start occupied by an enemy is avoided");
        assertTrue(hist.size() > 1);
    }

    @Test
    void waterSpeedLikeSauer() {
        // sauer: 100 u/s * 0.5 displacement in water = 50 u/s = 6.25 b/s (live recording: median 48 u/s)
        assertEquals(6.25, PhysicsProfile.waterSpeed(PhysicsProfile.MOVEMENT_SPEED, PhysicsProfile.WATER_EFFICIENCY_SWIMMING, false), 0.1);
        assertEquals(6.25, PhysicsProfile.waterSpeed(PhysicsProfile.MOVEMENT_SPEED, PhysicsProfile.WATER_EFFICIENCY_ON_BOTTOM, true), 0.1);
    }
}
