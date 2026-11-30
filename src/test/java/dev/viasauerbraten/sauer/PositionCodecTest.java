package dev.viasauerbraten.sauer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PositionCodecTest {

    private static PlayerPosition roundTrip(int cn, PlayerPosition p) {
        byte[] enc = PositionCodec.encode(cn, p);
        SauerBuf b = SauerBuf.wrap(enc);
        assertEquals(N.POS, b.getInt());
        PlayerPosition d = PositionCodec.decode(b);
        assertEquals(0, b.remaining(), "decoder must consume exactly what the encoder wrote");
        assertFalse(b.overread());
        return d;
    }

    @Test
    void simpleRoundTrip() {
        PlayerPosition p = new PlayerPosition(0, 512.25f, 300.5f, 64f + 14f, 123.7f, -20.4f, 3.2f,
                50f, -20f, 0f, 0f, 0f, 0f, Game.PHYS_FLOOR, 5, 1, -1, false);
        PlayerPosition d = roundTrip(7, p);
        assertEquals(7, d.clientNum());
        assertEquals(512.25f, d.x(), 1e-4);
        assertEquals(300.5f, d.y(), 1e-4);
        assertEquals(78f, d.z(), 1e-4);
        assertEquals(123f, d.yaw());          // truncated to degrees
        assertEquals(-21f, d.pitch());        // int(pitch+90)-90 = int(69.6)-90
        assertEquals(3f, d.roll());
        assertEquals(Game.PHYS_FLOOR, d.physState());
        assertEquals(1, d.lifeSequence());    // only bit 0
        assertEquals(1, d.move());
        assertEquals(-1, d.strafe());
        float mag = (float) Math.sqrt(50 * 50 + 20 * 20);
        assertEquals((int) mag, Math.sqrt(d.velX() * d.velX() + d.velY() * d.velY() + d.velZ() * d.velZ()), 1e-3);
        // direction within ~1 degree
        double ang = Math.toDegrees(Math.acos((d.velX() * 50 + d.velY() * -20) / ((int) mag * mag)));
        assertTrue(ang < 1.5, "velocity direction off by " + ang);
        assertEquals(0f, d.fallX());
        assertEquals(0f, d.fallZ());
        assertFalse(d.gameClip());
    }

    @Test
    void exactBytes() {
        // feet = (1, 2, 3), yaw 90, pitch 0, roll 0, no velocity, alive on floor, lifesequence 0
        PlayerPosition p = new PlayerPosition(0, 1f, 2f, 17f, 90f, 0f, 0f, 0, 0, 0, 0, 0, 0,
                Game.PHYS_FLOOR, 0, 0, 0, false);
        byte[] enc = PositionCodec.encode(3, p);
        int dir = 90 + 90 * 360; // 32490
        byte[] expected = {
                N.POS, 3, Game.PHYS_FLOOR, 0,
                16, 0, 32, 0, 48, 0,
                (byte) (dir & 0xFF), (byte) (dir >> 8),
                90,      // roll + 90
                0,       // |vel|
                (byte) ((90 * 360) & 0xFF), (byte) ((90 * 360) >> 8) // veldir of zero vector: yaw 0, pitch 0
        };
        assertArrayEquals(expected, enc);
    }

    @Test
    void negativeAndLargeCoordinatesUseThreeBytes() {
        PlayerPosition p = new PlayerPosition(0, -10f, 5000f, 14f - 3f, -45f, 89f, -90f,
                0, 0, 400, 0, 0, 0, Game.PHYS_FALL, 0, -1, 1, true);
        PlayerPosition d = roundTrip(250, p);
        assertEquals(250, d.clientNum());
        assertEquals(-10f, d.x(), 1e-4);
        assertEquals(5000f, d.y(), 1e-4);
        assertEquals(11f, d.z(), 1e-4);
        assertEquals(315f, d.yaw()); // -45 -> 360 + (-45 % 360)
        assertEquals(89f, d.pitch());
        assertEquals(-90f, d.roll());
        assertEquals(400f, d.velZ(), 1e-2); // > 255 -> 2 byte magnitude, straight up
        assertEquals(-1, d.move());
        assertEquals(1, d.strafe());
        assertTrue(d.gameClip());
        assertEquals(Game.PHYS_FALL, d.physState());
    }

    @Test
    void fallingWithAndWithoutDirection() {
        // pure downward falling: no direction bytes, decodes as (0,0,-mag)
        PlayerPosition down = new PlayerPosition(0, 100, 100, 100, 0, 0, 0, 0, 0, 0, 0, 0, -300f,
                Game.PHYS_FALL, 0, 0, 0, false);
        PlayerPosition d = roundTrip(1, down);
        assertEquals(0f, d.fallX());
        assertEquals(0f, d.fallY());
        assertEquals(-300f, d.fallZ(), 1e-3);

        PlayerPosition side = new PlayerPosition(0, 100, 100, 100, 0, 0, 0, 0, 0, 0, 0, 120f, 0f,
                Game.PHYS_FALL, 1, 0, 0, false);
        d = roundTrip(1, side);
        assertEquals(0f, d.fallX(), 1e-3);
        assertEquals(120f, d.fallY(), 1e-3);
        assertEquals(1, d.lifeSequence());
    }

    @Test
    void manyRandomRoundTrips() {
        java.util.Random r = new java.util.Random(42);
        for (int i = 0; i < 2000; i++) {
            PlayerPosition p = new PlayerPosition(0,
                    r.nextFloat() * 4096 - 100, r.nextFloat() * 4096 - 100, r.nextFloat() * 4096 - 100,
                    r.nextFloat() * 720 - 360, r.nextFloat() * 180 - 90, r.nextFloat() * 40 - 20,
                    r.nextFloat() * 600 - 300, r.nextFloat() * 600 - 300, r.nextFloat() * 600 - 300,
                    r.nextBoolean() ? 0 : r.nextFloat() * 200 - 100, 0, r.nextFloat() * 400 - 200,
                    r.nextInt(8), r.nextInt(128), r.nextInt(3) - 1, r.nextInt(3) - 1, r.nextBoolean());
            PlayerPosition d = roundTrip(r.nextInt(200), p);
            assertEquals((int) (p.x() * 16) / 16f, d.x(), 1e-3);
            assertEquals((int) ((p.z() - 14f) * 16) / 16f + 14f, d.z(), 1e-3);
            assertEquals(p.move(), d.move());
            assertEquals(p.strafe(), d.strafe());
            assertEquals(p.physState(), d.physState());
            assertEquals(p.lifeSequence() & 1, d.lifeSequence());
            assertEquals(p.gameClip(), d.gameClip());
        }
    }
}
