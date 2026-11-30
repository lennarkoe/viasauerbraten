package dev.viasauerbraten.sauer;

/**
 * Full decoded N_POS state of a player (client.cpp sendposition / parsepositions).
 *
 * <p>Coordinate system: Sauerbraten world, x/y horizontal, z up, 1 unit = 1 cube unit
 * (player height 15). {@code x,y,z} is the EYE position (the wire carries feet = eye - 14,
 * quantized to 1/16 unit). Angles in degrees: yaw 0 looks along +y and grows counter-clockwise
 * (direction = (-sin yaw, cos yaw)), received yaw in [0,360); pitch -90 (down) .. 90 (up);
 * roll -90..90. Velocity and falling are vectors in units/second; on the wire only an integer
 * magnitude (units/s, max 65535) plus a 1 degree yaw/pitch direction is carried, so received
 * vectors are approximations.
 *
 * @param clientNum   client number the update belongs to
 * @param physState   PHYS_* (3 bits)
 * @param lifeSequence life sequence; only bit 0 travels on the wire (decoded value is 0 or 1)
 * @param move        -1, 0, 1 (forward/backward input)
 * @param strafe      -1, 0, 1 (left/right input; +1 = left)
 * @param gameClip    true if the feet are inside a gameclip material (flag bit 7)
 */
public record PlayerPosition(int clientNum,
                             float x, float y, float z,
                             float yaw, float pitch, float roll,
                             float velX, float velY, float velZ,
                             float fallX, float fallY, float fallZ,
                             int physState, int lifeSequence, int move, int strafe, boolean gameClip) {

    public PlayerPosition withClientNum(int cn) {
        return new PlayerPosition(cn, x, y, z, yaw, pitch, roll, velX, velY, velZ, fallX, fallY, fallZ,
                physState, lifeSequence, move, strafe, gameClip);
    }
}
