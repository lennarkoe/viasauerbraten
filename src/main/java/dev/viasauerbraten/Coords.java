package dev.viasauerbraten;

import net.minestom.server.coordinate.Pos;
import net.minestom.server.coordinate.Vec;

/**
 * Single source of truth for Sauerbraten <-> Minecraft coordinate conversion.
 *
 * Sauerbraten: x,y horizontal, z up, 1 cube unit; yaw 0 faces +y, yaw grows counter-clockwise
 * (dir = (-sin yaw, cos yaw)); pitch positive = up. Positions sent over network * DMF (16).
 *
 * Minecraft:  x,z horizontal, y up; yaw 0 faces +z (dir = (-sin yaw, cos yaw) in x/z);
 * pitch positive = down.
 *
 * Both systems have the same handedness: in Sauerbraten +x is to the LEFT when facing +y
 * (vecfromyawpitch: strafe = +1 = left adds +x), in Minecraft +x (east) is to the LEFT when facing +z
 * (south). So the mapping is a plain axis swap, no mirroring:
 *
 *   mcX = sx / SCALE,  mcY = sz / SCALE,  mcZ = sy / SCALE
 *   mcYaw = sYaw (both: dir = (-sin yaw, cos yaw)),  mcPitch = -sPitch
 *
 * Sauer player "o" is the EYE position (feet = o.z - eyeheight); Minecraft Pos is the FEET.
 */
public final class Coords {
    private Coords() {}

    /** Sauer units per Minecraft block. Sauer player is 15 units tall (eyeheight 14 + aboveeye 1). */
    public static final double SCALE = 8.0;

    /** Sauer player eye height (fpsent eyeheight). */
    public static final double SAUER_EYEHEIGHT = 14.0;
    public static final double SAUER_ABOVEEYE = 1.0;
    public static final double SAUER_RADIUS = 4.1;

    /** World size in sauer units; set once the map is loaded (venice: 1024). */
    private static volatile int worldSize = 1024;

    public static void setWorldSize(int ws) { worldSize = ws; }
    public static int worldSize() { return worldSize; }

    // --------------------------------------------------------------- positions

    /** Sauer world point -> MC world point (no eye/feet adjustment). */
    public static Vec toMc(double sx, double sy, double sz) {
        return new Vec(sx / SCALE, sz / SCALE, sy / SCALE);
    }

    /** MC world point -> sauer world point {x,y,z}. */
    public static double[] toSauer(double mx, double my, double mz) {
        return new double[]{mx * SCALE, mz * SCALE, my * SCALE};
    }

    /** Sauer player eye position + yaw/pitch (degrees) -> MC feet Pos. */
    public static Pos eyeToMcFeet(double sx, double sy, double sz, double sYaw, double sPitch) {
        Vec v = toMc(sx, sy, sz - SAUER_EYEHEIGHT);
        return new Pos(v.x(), v.y(), v.z(), (float) toMcYaw(sYaw), (float) toMcPitch(sPitch));
    }

    /** MC feet Pos -> sauer eye position {x,y,z}. */
    public static double[] mcFeetToEye(Pos p) {
        double[] s = toSauer(p.x(), p.y(), p.z());
        s[2] += SAUER_EYEHEIGHT;
        return s;
    }

    // --------------------------------------------------------------- velocity (direction vectors)

    public static Vec velToMc(double vx, double vy, double vz) {
        return new Vec(vx / SCALE, vz / SCALE, vy / SCALE);
    }

    public static double[] velToSauer(double mx, double my, double mz) {
        return new double[]{mx * SCALE, mz * SCALE, my * SCALE};
    }

    // --------------------------------------------------------------- angles (degrees)

    public static double toMcYaw(double sYaw) { return wrap(sYaw); }
    public static double toSauerYaw(double mcYaw) { double y = mcYaw % 360; if (y < 0) y += 360; return y; }
    public static double toMcPitch(double sPitch) { return -sPitch; }
    public static double toSauerPitch(double mcPitch) { return -mcPitch; }

    private static double wrap(double a) {
        a %= 360.0;
        if (a >= 180) a -= 360;
        if (a < -180) a += 360;
        return a;
    }
}
