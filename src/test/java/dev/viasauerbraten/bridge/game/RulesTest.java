package dev.viasauerbraten.bridge.game;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.format.NamedTextColor;
import org.junit.jupiter.api.Test;

import java.util.List;

import static dev.viasauerbraten.sauer.Game.*;
import static org.junit.jupiter.api.Assertions.*;

/** fpsstate pickup rules, mode helpers and colour code conversion. */
class RulesTest {

    @Test
    void healthAndBoost() {
        FpsState s = new FpsState();
        s.respawn();
        assertFalse(s.canPickup(I_HEALTH), "full health");
        assertTrue(s.canPickup(I_BOOST), "boost raises max health");
        s.health = 60;
        assertTrue(s.canPickup(I_HEALTH));
        s.pickup(I_HEALTH);
        assertEquals(85, s.health);
        s.pickup(I_BOOST);
        assertEquals(150, s.maxHealth);
        assertEquals(150, s.health);
        s.pickup(I_BOOST);
        s.pickup(I_BOOST);
        assertEquals(200, s.maxHealth);
        assertFalse(s.canPickup(I_BOOST));
    }

    @Test
    void armourRules() {
        FpsState s = new FpsState();
        s.respawn();
        assertTrue(s.canPickup(I_GREENARMOUR));
        s.pickup(I_GREENARMOUR);
        assertEquals(100, s.armour);
        assertEquals(A_GREEN, s.armourType);
        assertFalse(s.canPickup(I_GREENARMOUR), "green full");
        assertTrue(s.canPickup(I_YELLOWARMOUR));
        s.pickup(I_YELLOWARMOUR);
        assertEquals(200, s.armour);
        assertEquals(A_YELLOW, s.armourType);
        assertFalse(s.canPickup(I_YELLOWARMOUR));
        assertFalse(s.canPickup(I_GREENARMOUR), "100+ yellow never takes green");
        s.armour = 99;
        assertTrue(s.canPickup(I_GREENARMOUR));
        s.pickup(I_GREENARMOUR);
        assertEquals(A_GREEN, s.armourType);
        assertEquals(100, s.armour); // min(99+100, 100)
    }

    @Test
    void ammoQuadAndWeaponSwitch() {
        FpsState s = new FpsState();
        s.respawn();
        s.ammo[GUN_SG] = 25;
        assertTrue(s.canPickup(I_SHELLS));
        s.pickup(I_SHELLS);
        assertEquals(30, s.ammo[GUN_SG]);
        assertFalse(s.canPickup(I_SHELLS));
        assertTrue(s.canPickup(I_QUAD));
        s.pickup(I_QUAD);
        s.pickup(I_QUAD);
        assertEquals(30000, s.quadMillis);
        assertFalse(s.canPickup(I_QUAD));
        assertFalse(s.canPickup(I_QUAD + 1), "not an item");
        // weaponswitch order CG, RL, SG, RIFLE, GL, PISTOL, FIST
        s.gunSelect = GUN_SG;
        assertEquals(GUN_FIST, s.weaponSwitch(), "only the selected SG has ammo");
        s.ammo[GUN_RIFLE] = 3;
        assertEquals(GUN_RIFLE, s.weaponSwitch());
        s.ammo[GUN_CG] = 1;
        assertEquals(GUN_CG, s.weaponSwitch());
        s.gunSelect = GUN_CG;
        assertEquals(GUN_SG, s.weaponSwitch());
    }

    @Test
    void pickupDistanceIsFromFeet() {
        V3 item = new V3(100, 100, 10);
        assertTrue(MapItems.inReach(item, new V3(100, 111.9, 10)));
        assertFalse(MapItems.inReach(item, new V3(100, 112, 10)));
        assertTrue(Modes.feet(new V3(0, 0, 24)).z() == 10);
    }

    @Test
    void delayedSpawnItems() {
        assertTrue(MapItems.delaySpawn(I_QUAD));
        assertTrue(MapItems.delaySpawn(I_BOOST));
        assertTrue(MapItems.delaySpawn(I_YELLOWARMOUR));
        assertFalse(MapItems.delaySpawn(I_HEALTH));
        assertFalse(MapItems.delaySpawn(I_ROCKETS));
    }

    @Test
    void modeParsing() {
        assertEquals(4, GameCommands.parseMode("insta team"));
        assertEquals(4, GameCommands.parseMode("instateam"));
        assertEquals(11, GameCommands.parseMode("ctf"));
        assertEquals(12, GameCommands.parseMode("12"));
        assertEquals(Integer.MIN_VALUE, GameCommands.parseMode("nonsense"));
        assertEquals(1, Modes.ctfTeamFlag("good"));
        assertEquals(2, Modes.ctfTeamFlag("evil"));
        assertEquals(0, Modes.ctfTeamFlag("red"));
    }

    // ------------------------------------------------------------------ colour codes

    static List<Component> parts(Component c) { return c.children(); }

    static String text(Component c) { return ((TextComponent) c).content(); }

    @Test
    void colourCodesBecomeColouredRuns() {
        Component c = SauerText.toComponent("\f2hello \f3world");
        List<Component> p = parts(c);
        assertEquals(2, p.size());
        assertEquals("hello ", text(p.get(0)));
        assertEquals(SauerText.YELLOW, p.get(0).color());
        assertEquals("world", text(p.get(1)));
        assertEquals(SauerText.RED, p.get(1).color());
    }

    @Test
    void saveRestoreAndUnknownCodes() {
        Component c = SauerText.toComponent("\f2a \fs\f1bob\fr b\fXc", NamedTextColor.WHITE);
        List<Component> p = parts(c);
        assertEquals("a ", text(p.get(0)));
        assertEquals(SauerText.YELLOW, p.get(0).color());
        assertEquals("bob", text(p.get(1)));
        assertEquals(SauerText.BLUE, p.get(1).color());
        assertEquals(" bc", text(p.get(2)), "unknown code dropped");
        assertEquals(SauerText.YELLOW, p.get(2).color(), "restored");
        assertEquals("plain", SauerText.strip("\f0pl\f7ain"));
        assertEquals("", ((TextComponent) SauerText.toComponent("")).content());
        assertEquals("x", text(parts(SauerText.toComponent("x\f")).getFirst()), "dangling \\f");
    }
}
