package dev.viasauerbraten.sauer;

/**
 * Bit-exact N_POS encoder/decoder (fpsgame/client.cpp sendposition / parsepositions, server.cpp N_POS).
 *
 * <pre>
 * N_POS, uint cn,
 * byte physstate: bits 0-2 PHYS_*, bit 3 lifesequence&amp;1, bits 4-5 move&amp;3, bits 6-7 strafe&amp;3
 * uint flags:     bit0..2 x/y/z need 3 bytes, bit3 vel &gt; 255, bit4 falling present,
 *                 bit5 fall &gt; 255, bit6 falling has direction, bit7 feet in gameclip
 * 3x (2 or 3 bytes little endian) feet position * DMF (3 byte values sign extended from 24 bit)
 * 2 bytes dir = yaw%360 + clamp(pitch+90,0,180)*360, 1 byte clamp(roll+90,0,180)
 * 1-2 bytes |vel|, 2 bytes vel dir, [1-2 bytes |falling|, [2 bytes falling dir]]
 * </pre>
 */
public final class PositionCodec {
    private PositionCodec() {}

    private static final float RAD = (float) (Math.PI / 180.0);

    /** Appends one N_POS message (including the N_POS type) for {@code s} with client number {@code cn}. */
    public static void encode(SauerBuf q, int cn, PlayerPosition s) {
        q.putInt(N.POS);
        q.putUInt(cn);
        int physstate = (s.physState() & 7) | ((s.lifeSequence() & 1) << 3) | ((s.move() & 3) << 4) | ((s.strafe() & 3) << 6);
        q.put(physstate);
        int[] o = {
                (int) (s.x() * Game.DMF),
                (int) (s.y() * Game.DMF),
                (int) ((s.z() - Game.EYEHEIGHT) * Game.DMF)
        };
        int vel = Math.min((int) (magnitude(s.velX(), s.velY(), s.velZ()) * Game.DVELF), 0xFFFF);
        int fall = Math.min((int) (magnitude(s.fallX(), s.fallY(), s.fallZ()) * Game.DVELF), 0xFFFF);
        boolean fallDir = s.fallX() != 0 || s.fallY() != 0 || s.fallZ() > 0;
        int flags = 0;
        if (o[0] < 0 || o[0] > 0xFFFF) flags |= 1;
        if (o[1] < 0 || o[1] > 0xFFFF) flags |= 1 << 1;
        if (o[2] < 0 || o[2] > 0xFFFF) flags |= 1 << 2;
        if (vel > 0xFF) flags |= 1 << 3;
        if (fall > 0) {
            flags |= 1 << 4;
            if (fall > 0xFF) flags |= 1 << 5;
            if (fallDir) flags |= 1 << 6;
        }
        if (s.gameClip()) flags |= 1 << 7;
        q.putUInt(flags);
        for (int k = 0; k < 3; k++) {
            q.put(o[k] & 0xFF);
            q.put((o[k] >> 8) & 0xFF);
            if (o[k] < 0 || o[k] > 0xFFFF) q.put((o[k] >> 16) & 0xFF);
        }
        int dir = packDir(s.yaw(), s.pitch());
        q.put(dir & 0xFF);
        q.put((dir >> 8) & 0xFF);
        q.put(clamp((int) (s.roll() + 90), 0, 180));
        q.put(vel & 0xFF);
        if (vel > 0xFF) q.put((vel >> 8) & 0xFF);
        float[] vyp = vecToYawPitch(s.velX(), s.velY(), s.velZ());
        int veldir = packDir(vyp[0], vyp[1]);
        q.put(veldir & 0xFF);
        q.put((veldir >> 8) & 0xFF);
        if (fall > 0) {
            q.put(fall & 0xFF);
            if (fall > 0xFF) q.put((fall >> 8) & 0xFF);
            if (fallDir) {
                float[] fyp = vecToYawPitch(s.fallX(), s.fallY(), s.fallZ());
                int falldir = packDir(fyp[0], fyp[1]);
                q.put(falldir & 0xFF);
                q.put((falldir >> 8) & 0xFF);
            }
        }
    }

    /** Encodes into a fresh buffer. */
    public static byte[] encode(int cn, PlayerPosition s) {
        SauerBuf q = new SauerBuf(32);
        encode(q, cn, s);
        return q.toByteArray();
    }

    /**
     * Decodes one N_POS message body (the N_POS type has already been read). Position is converted
     * back to the eye position (feet + EYEHEIGHT) like the real client.
     */
    public static PlayerPosition decode(SauerBuf p) {
        int cn = p.getUInt();
        int physstate = p.get();
        int flags = p.getUInt();
        float[] o = new float[3];
        for (int k = 0; k < 3; k++) {
            int n = p.get();
            n |= p.get() << 8;
            if ((flags & (1 << k)) != 0) {
                n |= p.get() << 16;
                if ((n & 0x800000) != 0) n |= ~0 << 24;
            }
            o[k] = n / Game.DMF;
        }
        int dir = p.get();
        dir |= p.get() << 8;
        float yaw = dir % 360;
        float pitch = clamp(dir / 360, 0, 180) - 90;
        float roll = clamp(p.get(), 0, 180) - 90;
        int mag = p.get();
        if ((flags & (1 << 3)) != 0) mag |= p.get() << 8;
        dir = p.get();
        dir |= p.get() << 8;
        float[] vel = vecFromYawPitch(dir % 360, clamp(dir / 360, 0, 180) - 90);
        float vm = mag / Game.DVELF;
        vel[0] *= vm; vel[1] *= vm; vel[2] *= vm;
        float[] falling;
        if ((flags & (1 << 4)) != 0) {
            mag = p.get();
            if ((flags & (1 << 5)) != 0) mag |= p.get() << 8;
            if ((flags & (1 << 6)) != 0) {
                dir = p.get();
                dir |= p.get() << 8;
                falling = vecFromYawPitch(dir % 360, clamp(dir / 360, 0, 180) - 90);
            } else falling = new float[]{0, 0, -1};
            float fm = mag / Game.DVELF;
            falling[0] *= fm; falling[1] *= fm; falling[2] *= fm;
        } else falling = new float[]{0, 0, 0};
        int seq = (physstate >> 3) & 1;
        int move = ((physstate >> 4) & 2) != 0 ? -1 : (physstate >> 4) & 1;
        int strafe = ((physstate >> 6) & 2) != 0 ? -1 : (physstate >> 6) & 1;
        return new PlayerPosition(cn, o[0], o[1], o[2] + Game.EYEHEIGHT, yaw, pitch, roll,
                vel[0], vel[1], vel[2], falling[0], falling[1], falling[2],
                physstate & 7, seq, move, strafe, (flags & 0x80) != 0);
    }

    // ------------------------------------------------------------------ helpers (exact C semantics)

    /** (yaw &lt; 0 ? 360 + int(yaw)%360 : int(yaw)%360) + clamp(int(pitch+90), 0, 180)*360 */
    static int packDir(float yaw, float pitch) {
        int iy = (int) yaw;
        int y = yaw < 0 ? 360 + iy % 360 : iy % 360;
        return y + clamp((int) (pitch + 90), 0, 180) * 360;
    }

    private static float magnitude(float x, float y, float z) {
        return (float) Math.sqrt(x * x + y * y + z * z);
    }

    /** physics.cpp vectoyawpitch. */
    static float[] vecToYawPitch(float x, float y, float z) {
        if (x == 0 && y == 0 && z == 0) return new float[]{0, 0};
        float yaw = (float) (-Math.atan2(x, y) / RAD);
        float pitch = (float) (Math.asin(z / magnitude(x, y, z)) / RAD);
        return new float[]{yaw, pitch};
    }

    /** physics.cpp vecfromyawpitch(yaw, pitch, move=1, strafe=0). */
    static float[] vecFromYawPitch(float yaw, float pitch) {
        float x = (float) -Math.sin(RAD * yaw);
        float y = (float) Math.cos(RAD * yaw);
        float z = 0;
        if (pitch != 0) {
            float c = (float) Math.cos(RAD * pitch);
            x *= c;
            y *= c;
            z = (float) Math.sin(RAD * pitch);
        }
        return new float[]{x, y, z};
    }

    private static int clamp(int v, int lo, int hi) { return Math.max(lo, Math.min(hi, v)); }
}
