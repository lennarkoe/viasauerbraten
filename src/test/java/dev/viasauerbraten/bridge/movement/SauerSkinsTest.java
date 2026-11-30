package dev.viasauerbraten.bridge.movement;

import net.minestom.server.entity.PlayerSkin;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SauerSkinsTest {
    @Test
    void loadsSignedTextures() {
        assertTrue(SauerSkins.available(), "textures.json must be on the classpath");
        for (int model = 0; model < 5; model++) {
            for (String tint : new String[]{"color", "gray", "red", "blue", "green"}) {
                PlayerSkin skin = SauerSkins.skin(model, tint);
                assertNotNull(skin, model + "/" + tint);
                assertFalse(skin.textures().isBlank());
                assertFalse(skin.signature().isBlank());
            }
        }
    }

    @Test
    void localPlayerIsAlwaysBlue() {
        for (int model = 0; model < 5; model++) {
            assertEquals(SauerSkins.skin(model, "blue").textures(), SauerSkins.local(model).textures(),
                    "local model " + model);
        }
    }

    @Test
    void teamTints() {
        // team modes: own team blue, enemy red, never green
        assertEquals("blue", SauerSkins.tint("good", "good", true, "a"));
        assertEquals("red", SauerSkins.tint("evil", "good", true, "enemy"));
        assertEquals("blue", SauerSkins.tint("blue", "blue", true, "a"));
        assertEquals("red", SauerSkins.tint("red", "blue", true, "enemy"));
        assertEquals("red", SauerSkins.tint("", "blue", true, "unknown"));
        // FFA: stable red/blue/green, green is allowed here
        for (String name : new String[]{"a", "b", "c", "d"}) {
            String t = SauerSkins.tint("", "good", false, name);
            assertTrue(t.equals("red") || t.equals("blue") || t.equals("green"), name + " -> " + t);
        }
    }
}
