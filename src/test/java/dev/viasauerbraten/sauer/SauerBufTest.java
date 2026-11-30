package dev.viasauerbraten.sauer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SauerBufTest {

    @Test
    void intRoundTripAndEncodingSizes() {
        int[] values = {0, 1, -1, 127, -126, -127, 128, -128, 255, 0x7FFF, -0x8000, 0x8000, -0x8001,
                100000, -100000, Integer.MAX_VALUE, Integer.MIN_VALUE};
        SauerBuf b = new SauerBuf();
        for (int v : values) b.putInt(v);
        SauerBuf r = SauerBuf.wrap(b.toByteArray());
        for (int v : values) assertEquals(v, r.getInt());
        assertEquals(0, r.remaining());
        assertFalse(r.overread());

        assertEquals(1, new SauerBuf().putInt(127).length());
        assertEquals(1, new SauerBuf().putInt(-126).length());
        assertEquals(3, new SauerBuf().putInt(-127).length()); // -127 is the 0x81 marker
        assertEquals(3, new SauerBuf().putInt(128).length());
        assertEquals(5, new SauerBuf().putInt(0x8000).length());
        assertArrayEquals(new byte[]{(byte) 0x80, 0x00, 0x01}, new SauerBuf().putInt(256).toByteArray());
    }

    @Test
    void uintRoundTrip() {
        int[] values = {0, 1, 127, 128, 16383, 16384, (1 << 21) - 1, 1 << 21, 0x0FFFFFFF, -1, -5};
        SauerBuf b = new SauerBuf();
        for (int v : values) b.putUInt(v);
        SauerBuf r = SauerBuf.wrap(b.toByteArray());
        for (int v : values) assertEquals(v, r.getUInt(), "value " + v);
        assertEquals(2, new SauerBuf().putUInt(128).length());
        assertEquals(3, new SauerBuf().putUInt(16384).length());
    }

    @Test
    void floatRoundTrip() {
        float[] values = {0f, -0f, 1.5f, -12345.678f, Float.MAX_VALUE, Float.MIN_VALUE};
        SauerBuf b = new SauerBuf();
        for (float v : values) b.putFloat(v);
        assertEquals(values.length * 4, b.length());
        SauerBuf r = SauerBuf.wrap(b.toByteArray());
        for (float v : values) assertEquals(Float.floatToIntBits(v), Float.floatToIntBits(r.getFloat()));
        assertArrayEquals(new byte[]{0, 0, (byte) 0x80, 0x3F}, new SauerBuf().putFloat(1f).toByteArray());
    }

    @Test
    void stringRoundTrip() {
        String[] values = {"", "hello", "mcproxy-test", "Grüße äöü ß", "\f3red\f7 text", "Пив"};
        SauerBuf b = new SauerBuf();
        for (String v : values) b.putString(v);
        SauerBuf r = SauerBuf.wrap(b.toByteArray());
        for (String v : values) assertEquals(v, r.getString());
        assertEquals(0, r.remaining());
    }

    @Test
    void highCubeCharsAreSentAsSignedChars() {
        // sendstring: putint(p, (char)c) with signed char -> one byte per character
        byte[] enc = new SauerBuf().putString("ä").toByteArray();
        assertEquals(2, enc.length);
        int cube = CubeCharset.uni2cube('ä');
        assertTrue(cube >= 128);
        assertEquals((byte) cube, enc[0]);
        assertEquals(0, enc[1]);
    }

    @Test
    void overreadReturnsZero() {
        SauerBuf r = SauerBuf.wrap(new byte[]{5});
        assertEquals(5, r.getInt());
        assertEquals(0, r.getInt());
        assertTrue(r.overread());
    }
}
