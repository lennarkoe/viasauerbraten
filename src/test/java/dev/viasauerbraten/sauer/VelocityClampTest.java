package dev.viasauerbraten.sauer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The server kicks (DISC_MSGERR) for reported speeds >= 180 u/s; we must stay below after encoding. */
class VelocityClampTest {
    private static PlayerPosition pos(float vx, float vy, float vz) {
        return new PlayerPosition(0, 500, 500, 520, 90, 0, 0, vx, vy, vz, 0, 0, -150, Game.PHYS_FALL, 1, 1, 0, false);
    }

    @Test
    void fastHorizontalIsScaledDown() {
        PlayerPosition c = SauerClient.clampVelocity(pos(200, 150, 0));
        double h = Math.hypot(c.velX(), c.velY());
        assertTrue(h < 180, "horizontal " + h);
        assertEquals(200 / 150.0, c.velX() / (double) c.velY(), 1e-4, "direction kept");
        // after the wire format (DVELF quantisation) it must still be below the limit
        SauerBuf wire = SauerBuf.wrap(PositionCodec.encode(0, c));
        assertEquals(N.POS, wire.getInt());
        PlayerPosition d = PositionCodec.decode(wire);
        assertTrue(Math.hypot(d.velX(), d.velY()) < 180, "decoded " + Math.hypot(d.velX(), d.velY()));
    }

    @Test
    void fastVerticalIsLimited() {
        assertTrue(Math.abs(SauerClient.clampVelocity(pos(0, 0, -400)).velZ()) < 180);
    }

    @Test
    void normalSpeedUntouched() {
        PlayerPosition p = pos(90, 60, 0);
        assertSame(p, SauerClient.clampVelocity(p));
    }
}
