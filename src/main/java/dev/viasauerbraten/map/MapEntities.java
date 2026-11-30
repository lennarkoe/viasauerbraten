package dev.viasauerbraten.map;

import dev.viasauerbraten.Coords;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.coordinate.Vec;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Typed view of a map's static entities (fpsgame/game.h). Entity indices are kept identical to the
 * map file / server ({@link Ent#index()} == N_ITEMSPAWN / N_ITEMPICKUP / N_TELEPORT / N_JUMPPAD id).
 *
 * <p>MC conversions go through {@link Coords}; make sure {@code Coords.setWorldSize(map.worldSize())}
 * was called (done by {@link LoadedMap}).
 */
public final class MapEntities {
    // fpsgame/game.h static entity types
    public static final int NOTUSED = 0, LIGHT = 1, MAPMODEL = 2, PLAYERSTART = 3, ENVMAP = 4, PARTICLES = 5,
            MAPSOUND = 6, SPOTLIGHT = 7,
            I_SHELLS = 8, I_BULLETS = 9, I_ROCKETS = 10, I_ROUNDS = 11, I_GRENADES = 12, I_CARTRIDGES = 13,
            I_HEALTH = 14, I_BOOST = 15, I_GREENARMOUR = 16, I_YELLOWARMOUR = 17, I_QUAD = 18,
            TELEPORT = 19, TELEDEST = 20, MONSTER = 21, CARROT = 22, JUMPPAD = 23, BASE = 24, RESPAWNPOINT = 25,
            BOX = 26, BARREL = 27, PLATFORM = 28, ELEVATOR = 29, FLAG = 30, MAXENTTYPES = 31;

    public enum Type {
        NOTUSED, LIGHT, MAPMODEL, PLAYERSTART, ENVMAP, PARTICLES, MAPSOUND, SPOTLIGHT,
        I_SHELLS, I_BULLETS, I_ROCKETS, I_ROUNDS, I_GRENADES, I_CARTRIDGES, I_HEALTH, I_BOOST,
        I_GREENARMOUR, I_YELLOWARMOUR, I_QUAD, TELEPORT, TELEDEST, MONSTER, CARROT, JUMPPAD, BASE,
        RESPAWNPOINT, BOX, BARREL, PLATFORM, ELEVATOR, FLAG, UNKNOWN;

        public static Type of(int id) {
            Type[] v = values();
            return id >= 0 && id < MAXENTTYPES ? v[id] : UNKNOWN;
        }

        public boolean isItem() { return ordinal() >= MapEntities.I_SHELLS && ordinal() <= MapEntities.I_QUAD; }
    }

    /**
     * One entity. {@code sauerPos} is the raw entity origin (sauer units); {@code mcPos} the same
     * point converted with {@link Coords#toMc}. For spawn-like entities (playerstart, teledest) the
     * origin is where the player's feet roughly are placed by the engine's dropent; use
     * {@link #mcSpawnPos()} for a feet position with the entity yaw.
     */
    public record Ent(int index, Type type, int typeId, Vec sauerPos, Vec mcPos,
                      int attr1, int attr2, int attr3, int attr4, int attr5) {

        /** attr1 is the yaw (degrees, sauer convention) for playerstart, teledest, flag, mapmodel. */
        public double sauerYaw() { return attr1; }

        public double mcYaw() { return Coords.toMcYaw(attr1); }

        /** Feet position at the entity origin facing the entity's yaw (MC). */
        public Pos mcSpawnPos() {
            return new Pos(mcPos.x(), mcPos.y(), mcPos.z(), (float) Coords.toMcYaw(attr1), 0f);
        }

        /** PLAYERSTART / FLAG: attr2 = team (0 = FFA/neutral, 1 = "good", 2 = "evil" in team modes). */
        public int team() { return attr2; }

        /** TELEPORT: attr1 = teledest tag (idx); TELEDEST: attr2 = tag. */
        public int teleTag() { return type == Type.TELEDEST ? attr2 : attr1; }

        /** TELEPORT: attr2 = model index (-1 = invisible, 0 = default teleporter model). */
        public int teleModel() { return attr2; }

        /** TELEDEST: attr3 > 0 keeps the player's horizontal speed (redirected to the dest yaw). */
        public boolean teledestKeepsSpeed() { return attr3 > 0; }

        /**
         * JUMPPAD: velocity set by trypickup() in sauer units/s:
         * {@code vec((char)attr3*10, (char)attr2*10, attr1*12.5)}. Convert with {@link Coords#velToMc}.
         */
        public Vec jumppadVelocitySauer() { return new Vec((byte) attr3 * 10.0, (byte) attr2 * 10.0, attr1 * 12.5); }

        /** BASE (capture modes): attr1 = ammo type, attr2 = tag (name = cfg alias "base_<tag>"). */
        public int baseAmmoType() { return attr1; }

        public int baseTag() { return attr2; }

        /** MAPMODEL: attr2 = mapmodel index (mmodel slot of the map cfg). */
        public int mapmodelIndex() { return attr2; }

        /** LIGHT: attr1 = radius (0 = infinite / sun), attr2..4 = r,g,b. */
        public int lightRadius() { return attr1; }
    }

    private final List<Ent> all;
    private final Map<Type, List<Ent>> byType = new EnumMap<>(Type.class);

    public MapEntities(SauerMap map) {
        List<Ent> list = new ArrayList<>(map.entities().size());
        for (SauerEntity e : map.entities()) {
            Type t = Type.of(e.type());
            Ent ent = new Ent(e.index(), t, e.type(), new Vec(e.x(), e.y(), e.z()), Coords.toMc(e.x(), e.y(), e.z()),
                    e.attr1(), e.attr2(), e.attr3(), e.attr4(), e.attr5());
            list.add(ent);
            byType.computeIfAbsent(t, k -> new ArrayList<>()).add(ent);
        }
        all = Collections.unmodifiableList(list);
        byType.replaceAll((k, v) -> Collections.unmodifiableList(v));
    }

    /** All entities, list index == entity index. */
    public List<Ent> all() { return all; }

    public Ent get(int index) { return all.get(index); }

    public List<Ent> ofType(Type t) { return byType.getOrDefault(t, List.of()); }

    public List<Ent> playerStarts() { return ofType(Type.PLAYERSTART); }

    /** Player starts for a team (0 = FFA starts; ctf uses attr2 1/2). Falls back to all starts. */
    public List<Ent> playerStarts(int team) {
        List<Ent> l = playerStarts().stream().filter(e -> e.team() == team).toList();
        return l.isEmpty() ? playerStarts() : l;
    }

    /** I_SHELLS..I_QUAD items in index order. */
    public List<Ent> items() { return all.stream().filter(e -> e.type().isItem()).toList(); }

    public List<Ent> teleports() { return ofType(Type.TELEPORT); }

    public List<Ent> teledests() { return ofType(Type.TELEDEST); }

    /** Destination of a teleporter: first TELEDEST whose tag (attr2) equals the teleport's attr1. */
    public Optional<Ent> teledestFor(Ent teleport) {
        return teledests().stream().filter(d -> d.attr2() == teleport.attr1()).findFirst();
    }

    public List<Ent> jumppads() { return ofType(Type.JUMPPAD); }

    public List<Ent> flags() { return ofType(Type.FLAG); }

    /** BASE entities in entity order; position in this list == base index used by capture's N_BASES. */
    public List<Ent> bases() { return ofType(Type.BASE); }

    /** CTF flags: FLAG entities with team attr2 in 1..2, in entity order (= ctf flag index order). */
    public List<Ent> ctfFlags() { return flags().stream().filter(f -> f.attr2() >= 1 && f.attr2() <= 2).toList(); }

    public List<Ent> mapmodels() { return ofType(Type.MAPMODEL); }

    public List<Ent> lights() { return ofType(Type.LIGHT); }

    public Map<Type, Integer> countByType() {
        Map<Type, Integer> m = new EnumMap<>(Type.class);
        byType.forEach((k, v) -> m.put(k, v.size()));
        return m;
    }
}
