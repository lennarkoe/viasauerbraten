package dev.viasauerbraten.bridge.movement;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minestom.server.entity.PlayerSkin;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Mojang-signed skin textures for the Sauerbraten player models.
 *
 * <p>The textures were generated with MineSkin from the skins in
 * {@code skins/sauerbraten/} and are hosted on {@code textures.minecraft.net}.
 * Because the value/signature pair is signed, clients load the skin directly —
 * no server resource pack is needed.
 *
 * <p>Model indices are Sauerbraten's: 0 = Mr. Fixit (default), 1 = Snout x10k,
 * 2 = Ogro 2, 3 = Inky, 4 = Captain Cannon.
 */
public final class SauerSkins {
    private static final Logger LOG = LoggerFactory.getLogger(SauerSkins.class);

    private static final String[] MODELS = {"mrfixit", "snoutx10k", "ogro2", "inky", "captaincannon"};
    private static final Map<String, PlayerSkin> SKINS = load();

    private SauerSkins() {}

    /** True when the signed texture data was found on the classpath. */
    public static boolean available() { return !SKINS.isEmpty(); }

    /** The signed skin for a model/variant (falling back to Mr. Fixit). */
    public static PlayerSkin skin(int model, String tint) {
        int m = model < 0 || model >= MODELS.length ? 0 : model;
        String t = tint == null ? "color" : tint.toLowerCase(Locale.ROOT);
        PlayerSkin s = SKINS.get(MODELS[m] + "_" + t);
        if (s == null) s = SKINS.get("mrfixit_" + t);
        if (s == null) s = SKINS.get("mrfixit_color");
        return s;
    }

    /** The local player always wears the blue team tint of their model. */
    public static PlayerSkin local(int model) { return skin(model, "blue"); }

    /**
     * Team tint for a remote player.
     *
     * <p>In a team mode the local player's team is always blue and the enemy is
     * always red. Green is reserved for FFA / no-team modes, where every player
     * gets a stable colour of their own.
     */
    public static String tint(String team, String ownTeam, boolean teamMode, String name) {
        if (teamMode) {
            boolean mate = team != null && ownTeam != null && !ownTeam.isBlank()
                    && team.equalsIgnoreCase(ownTeam);
            return mate ? "blue" : "red";
        }
        return switch (Math.floorMod(name == null ? 0 : name.hashCode(), 3)) {
            case 0 -> "red";
            case 1 -> "blue";
            default -> "green";
        };
    }

    private static Map<String, PlayerSkin> load() {
        Map<String, PlayerSkin> out = new HashMap<>();
        try (InputStream in = SauerSkins.class.getResourceAsStream("/skins/sauerbraten/textures.json")) {
            if (in == null) {
                LOG.warn("skins/sauerbraten/textures.json is missing; remote players keep vanilla skins");
                return out;
            }
            JsonObject root = JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject();
            for (Map.Entry<String, JsonElement> e : root.entrySet()) {
                JsonObject o = e.getValue().getAsJsonObject();
                out.put(e.getKey(), new PlayerSkin(o.get("value").getAsString(), o.get("signature").getAsString()));
            }
            LOG.info("loaded {} signed Sauerbraten skins", out.size());
        } catch (Exception ex) {
            LOG.warn("cannot load Sauerbraten skins", ex);
        }
        return out;
    }
}
