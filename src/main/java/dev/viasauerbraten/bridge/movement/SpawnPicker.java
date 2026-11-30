package dev.viasauerbraten.bridge.movement;

import dev.viasauerbraten.Coords;
import dev.viasauerbraten.map.MapEntities;
import dev.viasauerbraten.sauer.Game;

import java.util.ArrayList;
import java.util.List;
import java.util.random.RandomGenerator;

/**
 * Client-side spawn point choice, port of engine/world.cpp findplayerspawn + fpsgame/fps.cpp
 * pickgamespawn / ratespawn (without the raycube line-of-sight factor and without capture's base rating).
 */
public final class SpawnPicker {
    private SpawnPicker() {}

    /** Another player as seen by the spawn rating: eye position, alive flag and team. */
    public record Other(double x, double y, double z, boolean alive, String team) {}

    /** cmode->getspawngroup: ctf (not hold) and collect use the team flag/base (good=1, evil=2), others 0. */
    public static int spawnTag(int mode, String team) {
        boolean teamGroup = (Game.mCtf(mode) && !Game.mHold(mode)) || Game.mCollect(mode);
        if (!teamGroup) return 0;
        return "good".equals(team) ? 1 : "evil".equals(team) ? 2 : 0;
    }

    static double proximityScore(double x, double lower, double upper) {
        if (x <= lower) return 1;
        if (x >= upper) return 0;
        double a = x - lower, b = x - upper;
        return (b * b) / (a * a + b * b);
    }

    /** fps.cpp ratespawn (others only, no LOS check). */
    static double rate(MapEntities.Ent e, int mode, String ownTeam, List<Other> others) {
        double lx = e.sauerPos().x(), ly = e.sauerPos().y(), lz = e.sauerPos().z() + Coords.SAUER_EYEHEIGHT;
        boolean cmode = Game.mCtf(mode) || Game.mCapture(mode) || Game.mCollect(mode);
        double maxrange = !Game.mNoItems(mode) ? 400 : (cmode ? 300 : 110);
        double min = maxrange;
        boolean teamMode = Game.mTeamMode(mode);
        for (Other o : others) {
            if (!o.alive() || (teamMode && ownTeam != null && ownTeam.equals(o.team()))) continue;
            double dx = o.x() - lx, dy = o.y() - ly, dz = o.z() - lz;
            double d = Math.sqrt(dx * dx + dy * dy + dz * dz);
            if (d < min) min = d;
        }
        return 1.0 - proximityScore(min, 80, maxrange);
    }

    /**
     * Picks a PLAYERSTART like findplayerspawn(d, -1, tag): candidates are the starts with attr2 == tag,
     * chosen at random weighted by ratespawn (uniform if all weights are 0). If no start has the tag, all
     * starts are used (the real client would fall back to the map centre). Returns null if the map has none.
     */
    public static MapEntities.Ent pick(MapEntities ents, int mode, String ownTeam, List<Other> others, RandomGenerator rnd) {
        int tag = spawnTag(mode, ownTeam);
        List<MapEntities.Ent> cands = new ArrayList<>();
        for (MapEntities.Ent e : ents.playerStarts()) if (e.attr2() == tag) cands.add(e);
        if (cands.isEmpty()) cands.addAll(ents.playerStarts());
        if (cands.isEmpty()) return null;
        double[] w = new double[cands.size()];
        double total = 0;
        for (int i = 0; i < w.length; i++) { w[i] = rate(cands.get(i), mode, ownTeam, others); total += w[i]; }
        if (total <= 0) return cands.get(rnd.nextInt(cands.size()));
        double x = rnd.nextDouble() * total;
        for (int i = 0; i < w.length; i++) {
            x -= w[i];
            if (x < 0) return cands.get(i);
        }
        return cands.getLast();
    }
}
