package dev.viasauerbraten.bridge;

/**
 * The proxied Minecraft player's own Sauerbraten-side movement state. Implemented by the movement
 * bridge ({@code session.register(LocalPlayer.class, impl)}), consumed by gameplay (shooting origin,
 * aim direction, item/flag pickup distance checks). Sauer units, eye position. Thread-safe.
 */
public interface LocalPlayer {
    double[] eye();
    double[] velocity();
    /** Sauer yaw/pitch in degrees. */
    float yaw();
    float pitch();
    /** Unit aim direction in sauer coordinates (from yaw/pitch). */
    double[] aimDir();

    /**
     * Apply a velocity kick in sauer units/second (hitpush, rocket jump, jumppad).
     * Converted and sent to the Minecraft client.
     */
    void push(double vx, double vy, double vz);
}
