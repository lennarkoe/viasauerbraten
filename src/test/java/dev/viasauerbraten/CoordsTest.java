package dev.viasauerbraten;

import net.minestom.server.coordinate.Pos;
import net.minestom.server.coordinate.Vec;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Guards against the mirrored-world bug: forward and LEFT must agree in both games after conversion. */
class CoordsTest {
    /** Sauer vecfromyawpitch: move=1 → (-sin yaw, cos yaw); strafe=1 (left) → (cos yaw, sin yaw). */
    private static double[] sauerForward(double yaw) { double r = Math.toRadians(yaw); return new double[]{-Math.sin(r), Math.cos(r), 0}; }
    private static double[] sauerLeft(double yaw) { double r = Math.toRadians(yaw); return new double[]{Math.cos(r), Math.sin(r), 0}; }

    @Test
    void forwardAndLeftMatch() {
        for (double sYaw = 0; sYaw < 360; sYaw += 15) {
            float mcYaw = (float) Coords.toMcYaw(sYaw);
            Vec mcForward = new Pos(0, 0, 0, mcYaw, 0).direction();
            // Minecraft: left of the view direction = forward rotated by -90° yaw
            Vec mcLeft = new Pos(0, 0, 0, mcYaw - 90, 0).direction();
            double[] f = sauerForward(sYaw), l = sauerLeft(sYaw);
            Vec cf = Coords.velToMc(f[0], f[1], f[2]).normalize(), cl = Coords.velToMc(l[0], l[1], l[2]).normalize();
            assertEquals(mcForward.x(), cf.x(), 1e-6, "forward x @" + sYaw);
            assertEquals(mcForward.z(), cf.z(), 1e-6, "forward z @" + sYaw);
            assertEquals(mcLeft.x(), cl.x(), 1e-6, "left x @" + sYaw);
            assertEquals(mcLeft.z(), cl.z(), 1e-6, "left z @" + sYaw);
        }
    }

    @Test
    void roundTrips() {
        Coords.setWorldSize(1024);
        double[] s = Coords.toSauer(12.5, 70, 99.25);
        Vec back = Coords.toMc(s[0], s[1], s[2]);
        assertEquals(12.5, back.x(), 1e-9);
        assertEquals(70, back.y(), 1e-9);
        assertEquals(99.25, back.z(), 1e-9);
        for (double y = 0; y < 360; y += 30) assertEquals(y, Coords.toSauerYaw(Coords.toMcYaw(y)), 1e-9);
        assertEquals(-30, Coords.toMcPitch(30), 1e-9);
    }
}
