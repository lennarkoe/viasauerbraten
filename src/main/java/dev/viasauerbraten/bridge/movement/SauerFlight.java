package dev.viasauerbraten.bridge.movement;

import dev.viasauerbraten.Coords;
import net.minestom.server.coordinate.Vec;

/**
 * Maps a Sauerbraten velocity impulse (jumppad, hitpush, rocket jump) to a Minecraft velocity that produces a
 * flight of the same apex height and the same horizontal distance.
 *
 * <p>In sauer (physics.cpp modifyvelocity/modifygravity) an impulse goes into {@code vel}, which relaxes towards
 * 0 in the air by (1-1/30)^(ms/20) while gravity accumulates separately in {@code falling}. MC only drags by
 * {@link PhysicsProfile#verticalDrag}/{@link PhysicsProfile#airDrag} per tick, so the raw impulse would fly
 * much higher/farther. We simulate the sauer flight (no input), then pick the MC vertical speed giving the same
 * apex and scale the horizontal speed so the distance covered until falling back to the start height matches.
 */
public final class SauerFlight {
    private SauerFlight() {}

    private static final double GRAVITY = 200, AIRFRIC = 30;

    /** Sauer flight without input: {apex height (units), air time (ms), horizontal distance (units)} back to z=0. */
    static double[] sauer(double vh, double vz) {
        double z = 0, h = 0, fall = 0, apex = 0, t = 0;
        double k = Math.pow(1 - 1 / AIRFRIC, 5 / 20.0);
        while (t < 5000) {
            fall -= GRAVITY * 0.005;
            vh *= k;
            vz *= k;
            z += (vz + fall) * 0.005;
            h += vh * 0.005;
            t += 5;
            apex = Math.max(apex, z);
            if (z < 0) break;
        }
        return new double[]{apex, t, h};
    }

    /** MC flight per tick: {air ticks, horizontal distance (blocks)} for vertical b/tick vy and horizontal 1 b/tick. */
    static double[] mc(double vy) {
        double y = 0, h = 0, v = 1, dv = PhysicsProfile.verticalDrag(PhysicsProfile.AIR_DRAG_MODIFIER),
                dh = PhysicsProfile.airDrag(PhysicsProfile.AIR_DRAG_MODIFIER);
        int n = 0;
        while (n < 200) {
            y += vy;
            h += v;
            n++;
            vy = (vy - PhysicsProfile.GRAVITY) * dv;
            v *= dh;
            if (y < 0) break;
        }
        return new double[]{n, h};
    }

    /** MC vertical b/tick reaching {@code apexBlocks}. */
    static double vyForApex(double apexBlocks) {
        if (apexBlocks <= 0) return 0;
        double lo = 0, hi = 10;
        for (int i = 0; i < 50; i++) {
            double mid = (lo + hi) / 2;
            if (PhysicsProfile.jump(mid, PhysicsProfile.GRAVITY, PhysicsProfile.AIR_DRAG_MODIFIER)[0] < apexBlocks) lo = mid;
            else hi = mid;
        }
        return (lo + hi) / 2;
    }

    /**
     * Converts a sauer impulse (units/s, sauer axes) to an MC velocity in blocks/SECOND (MC axes) matching apex
     * and horizontal distance. Downward impulses are converted linearly.
     */
    public static Vec toMc(double vx, double vy, double vz) {
        double vh = Math.hypot(vx, vy);
        if (vz <= 0) return Coords.velToMc(vx, vy, vz);
        double[] s = sauer(vh, vz);
        double apexBlocks = s[0] / Coords.SCALE;
        double mcVy = vyForApex(apexBlocks);            // b/tick
        double[] m = mc(mcVy);
        double hScale = 1;
        if (vh > 1e-6 && m[1] > 0) {
            double wantBlocks = s[2] / Coords.SCALE;
            double perTick = wantBlocks / m[1];          // b/tick initial horizontal speed
            hScale = perTick * 20.0 / (vh / Coords.SCALE);
        }
        Vec h = Coords.velToMc(vx, vy, 0).mul(hScale);
        return new Vec(h.x(), mcVy * 20.0, h.z());
    }
}
