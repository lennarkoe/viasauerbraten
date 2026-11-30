package dev.viasauerbraten.sauer;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * Byte buffer implementing Cube 2 / Sauerbraten network encoding
 * (putint/getint, putuint/getuint, putfloat/getfloat, sendstring/getstring)
 * exactly as in src/shared/tools.cpp.
 *
 * Reading past the end returns 0 and sets {@link #overread()} (like ucharbuf).
 */
public final class SauerBuf {
    private byte[] data;
    private int len;     // write limit / data length
    private int pos;     // read cursor
    private boolean overread;

    public SauerBuf() { this(64); }

    public SauerBuf(int capacity) { data = new byte[Math.max(16, capacity)]; }

    /** Wraps bytes for reading. */
    public static SauerBuf wrap(byte[] bytes) { return wrap(bytes, 0, bytes.length); }

    public static SauerBuf wrap(byte[] bytes, int off, int length) {
        SauerBuf b = new SauerBuf(0);
        b.data = Arrays.copyOfRange(bytes, off, off + length);
        b.len = length;
        return b;
    }

    // ---------------------------------------------------------------- raw

    public void put(int b) {
        if (len == data.length) data = Arrays.copyOf(data, data.length * 2);
        data[len++] = (byte) b;
    }

    public void put(byte[] b, int off, int n) {
        while (len + n > data.length) data = Arrays.copyOf(data, data.length * 2);
        System.arraycopy(b, off, data, len, n);
        len += n;
    }

    /** Unsigned byte 0..255, or 0 on overread. */
    public int get() {
        if (pos >= len) { overread = true; pos = len + 1 > len ? len : pos; return 0; }
        return data[pos++] & 0xFF;
    }

    public byte[] getBytes(int n) {
        byte[] out = new byte[n];
        for (int i = 0; i < n; i++) out[i] = (byte) get();
        return out;
    }

    public int remaining() { return Math.max(0, len - pos); }
    public boolean overread() { return overread; }
    public int position() { return pos; }
    public void position(int p) { pos = p; }
    public int length() { return len; }
    public byte[] toByteArray() { return Arrays.copyOf(data, len); }
    public byte[] array() { return data; }

    // ---------------------------------------------------------------- int

    public SauerBuf putInt(int n) {
        if (n < 128 && n > -127) put(n);
        else if (n < 0x8000 && n >= -0x8000) { put(0x80); put(n); put(n >> 8); }
        else { put(0x81); put(n); put(n >> 8); put(n >> 16); put(n >> 24); }
        return this;
    }

    public int getInt() {
        int c = (byte) get();
        if (c == -128) { int n = get(); n |= ((byte) get()) << 8; return n; }
        else if (c == -127) { int n = get(); n |= get() << 8; n |= get() << 16; return n | (get() << 24); }
        else return c;
    }

    public SauerBuf putUInt(int n) {
        if (n < 0 || n >= (1 << 21)) {
            put(0x80 | (n & 0x7F));
            put(0x80 | ((n >> 7) & 0x7F));
            put(0x80 | ((n >> 14) & 0x7F));
            put(n >> 21);
        } else if (n < (1 << 7)) put(n);
        else if (n < (1 << 14)) { put(0x80 | (n & 0x7F)); put(n >> 7); }
        else { put(0x80 | (n & 0x7F)); put(0x80 | ((n >> 7) & 0x7F)); put(n >> 14); }
        return this;
    }

    public int getUInt() {
        int n = get();
        if ((n & 0x80) != 0) {
            n += (get() << 7) - 0x80;
            if ((n & (1 << 14)) != 0) n += (get() << 14) - (1 << 14);
            if ((n & (1 << 21)) != 0) n += (get() << 21) - (1 << 21);
            if ((n & (1 << 28)) != 0) n |= ~0 << 28;
        }
        return n;
    }

    // ---------------------------------------------------------------- float (little endian)

    public SauerBuf putFloat(float f) {
        int b = Float.floatToRawIntBits(f);
        put(b); put(b >> 8); put(b >> 16); put(b >> 24);
        return this;
    }

    public float getFloat() {
        int b = get() | (get() << 8) | (get() << 16) | (get() << 24);
        return Float.intBitsToFloat(b);
    }

    // ---------------------------------------------------------------- string (cube charset)

    public SauerBuf putString(String s) {
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            i += Character.charCount(cp);
            int c = CubeCharset.uni2cube(cp);
            // sendstring() does putint(p, *t++) with a (signed) char: cube chars >= 128 go out as negative ints
            if (c != 0) putInt((byte) c);
        }
        putInt(0);
        return this;
    }

    /** Reads a 0-terminated string of putint-encoded cube chars, max {@code max} chars. */
    public String getString(int max) {
        StringBuilder sb = new StringBuilder();
        while (true) {
            if (remaining() == 0) break;
            int c = getInt() & 0xFF;
            if (c == 0) break;
            if (sb.length() < max) sb.appendCodePoint(CubeCharset.cube2uni(c));
        }
        return sb.toString();
    }

    public String getString() { return getString(512); }

    @Override public String toString() {
        StringBuilder sb = new StringBuilder("SauerBuf[pos=" + pos + ", len=" + len + ": ");
        for (int i = 0; i < Math.min(len, 64); i++) sb.append(String.format("%02x ", data[i] & 0xFF));
        return sb.append("]").toString();
    }

    @SuppressWarnings("unused")
    private static String latin(byte[] b) { return new String(b, StandardCharsets.ISO_8859_1); }
}
