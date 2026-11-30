package dev.viasauerbraten.bridge.movement;

import dev.viasauerbraten.Coords;
import net.minestom.server.entity.Player;
import net.minestom.server.entity.attribute.Attribute;

/**
 * Minecraft player attributes that make vanilla client movement feel like Sauerbraten
 * (engine/physics.cpp), at {@link Coords#SCALE} = 8 sauer units per block.
 *
 * <h2>Model of the MC 26.x client physics used for the numbers</h2>
 * Per tick (50 ms), on ground: {@code v += input(0.98) * movement_speed * 0.216/f^3}, move, then
 * {@code v_h *= f * D} with block friction f = 0.6 and air drag {@code D = 1 - 0.09 * air_drag_modifier};
 * in air: {@code v += input * 0.02 (0.026 sprinting)}, {@code v_h *= D}; vertical always
 * {@code v_y = (v_y - gravity) * (1 - 0.02 * air_drag_modifier)}. Sprinting multiplies movement_speed by 1.3.
 *
 * <h2>Sauerbraten</h2>
 * maxspeed 100 u/s, forward-only movement ×1.3 (130 u/s), ×1.3 again in the air; velocity relaxes towards the
 * target with factor (1-1/6)^(ms/20) on the floor (=0.634 per MC tick) and (1-1/30)^(ms/20) in the air
 * (=0.919 per tick); JUMPVEL 125 u/s, GRAVITY 200 u/s², no fall damage, STAIRHEIGHT 4.1 u.
 *
 * <h2>Chosen values</h2>
 * <ul>
 *   <li>{@link #AIR_DRAG_MODIFIER} 0.222 → D = 0.98: horizontal momentum survives a long jump like in sauer
 *       (vanilla 0.91 would lose 90 % of the run speed during a 1.25 s jump); ground factor f·D = 0.588 per tick
 *       is close to sauer's 0.634 floor responsiveness.</li>
 *   <li>{@link #MOVEMENT_SPEED} 0.2628 → walking/strafing 12.5 b/s = 100 u/s (sauer maxspeed); sprinting
 *       (forward only in MC as well) 16.25 b/s = 130 u/s = sauer's forward-only bonus.</li>
 *   <li>{@link #GRAVITY} / {@link #JUMP_STRENGTH}: replaced by a fit of the real sauer jump
 *       (vel.z relaxes towards 0 with the air friction): apex ≈ 2.47 blocks (≈ 20 u), air time ≈ 0.7 s.</li>
 *   <li>{@link #STEP_HEIGHT} 1.0: voxelized sauer slopes and stairs become 1-block steps that sauer players walk
 *       up (sauer STAIRHEIGHT 4.1 u + slope walking).</li>
 *   <li>Fall damage disabled: fall_damage_multiplier 0, safe_fall_distance 1024.</li>
 *   <li>scale stays 1.0 (1.8 × 0.6 box): sauer's box is 1.875 × 1.025 blocks; matching the width would need
 *       scale 1.7 (3 blocks tall, breaks 2-block passages). Hit detection is done in sauer units by gameplay,
 *       so the MC box only matters for collisions, where the slimmer box is the forgiving choice.</li>
 * </ul>
 * Hunger is left alone (gameplay owns the HUD): note that a food level ≤ 6 disables sprinting client side.
 */
public final class PhysicsProfile {
    private PhysicsProfile() {}

    public static final double AIR_DRAG_MODIFIER = 0.222;
    public static final double MOVEMENT_SPEED = 0.2628;
    /**
     * Sprinting is disabled (food level 6, see GameBridge), so sauer's forward-only ×1.3 bonus (physics.cpp
     * modifyvelocity: {@code move && !strafe ? 1.3f : 1.0f}) is applied by switching the speed per input instead:
     * forward only → 130 u/s, anything else → 100 u/s.
     */
    public static final double MOVEMENT_SPEED_FORWARD = MOVEMENT_SPEED * 1.3;
    /** Sneaking can't be forbidden (client side), but it must not slow the player down. */
    public static final double SNEAKING_SPEED = 1.0;
    /**
     * Water: sauer moves at maxspeed 100 but displaces only vel * 0.5 (moveplayer), no forward bonus → 50 u/s
     * (6.25 b/s); a live recording of a swimming player on the server gave a median of 48 u/s.
     * MC water travel per tick: f = 0.8 + (0.546 - 0.8)·h, g = 0.02 + (speed - 0.02)·h, v∞ = 0.98·g / (1 - f) with
     * h = water_movement_efficiency, halved when not on the ground. h = 0.2705 gives 6.25 b/s at the base speed:
     * efficiency 0.541 while swimming, 0.2705 while walking on the bottom.
     */
    public static final double WATER_EFFICIENCY_SWIMMING = 0.541;
    public static final double WATER_EFFICIENCY_ON_BOTTOM = 0.2705;
    /** No drowning (sauer has none). */
    public static final double OXYGEN_BONUS = 1024.0;
    /**
     * Fitted to the real sauer jump (JUMPVEL 125 with vel.z relaxing by air friction 30 while GRAVITY 200 acts on
     * falling.z): apex 19.8 u (2.47 blocks), 720 ms in the air. MC with these values: apex 2.47 blocks, 700 ms.
     * Verified against a live recording of real players on the server: median apex 19.6 u.
     */
    public static final double GRAVITY = 0.1015;
    public static final double JUMP_STRENGTH = 0.6626;
    public static final double STEP_HEIGHT = 1.0;
    public static final double FALL_DAMAGE_MULTIPLIER = 0.0;
    public static final double SAFE_FALL_DISTANCE = 1024.0;
    /**
     * Player model scale: 1.8 × 1.444 = 2.6 blocks tall (0.87 wide), so the MC player can no longer slip through
     * window openings a sauer player doesn't fit through. Remote players are scaled the same for consistency.
     * Note: the client's camera rises with the scale (1.62 × 1.444 = 2.34 blocks); the position sent to sauer is
     * unaffected (feet + sauer eyeheight).
     */
    public static final double PLAYER_SCALE = 2.6 / 1.8;

    /** Applies all attributes (idempotent, safe to call on every map load). Minestom syncs them to the client. */
    public static void apply(Player p) {
        set(p, Attribute.AIR_DRAG_MODIFIER, AIR_DRAG_MODIFIER);
        set(p, Attribute.MOVEMENT_SPEED, MOVEMENT_SPEED);
        set(p, Attribute.GRAVITY, GRAVITY);
        set(p, Attribute.JUMP_STRENGTH, JUMP_STRENGTH);
        set(p, Attribute.STEP_HEIGHT, STEP_HEIGHT);
        set(p, Attribute.FALL_DAMAGE_MULTIPLIER, FALL_DAMAGE_MULTIPLIER);
        set(p, Attribute.SAFE_FALL_DISTANCE, SAFE_FALL_DISTANCE);
        set(p, Attribute.SCALE, PLAYER_SCALE);
        set(p, Attribute.SNEAKING_SPEED, SNEAKING_SPEED);
        set(p, Attribute.OXYGEN_BONUS, OXYGEN_BONUS);
        // abilities walking speed 0 disables the client's speed-based FOV change entirely (no "speed potion"
        // zoom from the raised movement_speed, no zoom-in when the death freeze sets the speed to 0)
        if (p.getFieldViewModifier() != 0f) p.setFieldViewModifier(0f);
    }

    /** Per tick: sauer's forward-only speed bonus from the client's current inputs. */
    public static void applyInputSpeed(Player p, int move, int strafe, boolean inWater, boolean onGround) {
        // sauer: no forward bonus in water (modifyvelocity: "else if(!water && allowmove) d.mul(1.3...)")
        set(p, Attribute.MOVEMENT_SPEED, !inWater && move > 0 && strafe == 0 ? MOVEMENT_SPEED_FORWARD : MOVEMENT_SPEED);
        set(p, Attribute.WATER_MOVEMENT_EFFICIENCY, onGround ? WATER_EFFICIENCY_ON_BOTTOM : WATER_EFFICIENCY_SWIMMING);
    }

    /** Model of the MC water travel above: steady horizontal speed in blocks/second. */
    public static double waterSpeed(double movementSpeed, double efficiency, boolean onGround) {
        double h = efficiency * (onGround ? 1.0 : 0.5);
        double f = 0.8 + (0.546 - 0.8) * h, g = 0.02 + (movementSpeed - 0.02) * h;
        return 0.98 * g / (1 - f) * 20.0;
    }

    private static void set(Player p, Attribute a, double v) {
        var inst = p.getAttribute(a);
        if (inst.getBaseValue() != v) inst.setBaseValue(v);
    }

    // ------------------------------------------------------------------ model (for tests / documentation)

    /** Horizontal drag factor per tick in the air. */
    public static double airDrag(double adm) { return Math.clamp(1 - 0.09 * adm, 0, 1); }

    /** Vertical drag factor per tick. */
    public static double verticalDrag(double adm) { return Math.clamp(1 - 0.02 * adm, 0, 1); }

    /** Steady ground speed in blocks/second for the model above. */
    public static double groundSpeed(double movementSpeed, double adm, boolean sprint) {
        double a = 0.98 * movementSpeed * (sprint ? 1.3 : 1.0);
        double keep = 0.6 * airDrag(adm);
        return a / (1 - keep) * 20.0;
    }

    /** Simulates a standing jump; returns {apex in blocks, air time in ticks}. */
    public static double[] jump(double jumpStrength, double gravity, double adm) {
        double dv = verticalDrag(adm), vy = jumpStrength, y = 0, max = 0;
        int n = 0;
        while (n < 2000) {
            y += vy;
            n++;
            vy = (vy - gravity) * dv;
            max = Math.max(max, y);
            if (y <= 0) break;
        }
        return new double[]{max, n};
    }

    /** Horizontal speed (b/s) after {@code ticks} in the air starting at {@code startBps}, holding forward. */
    public static double airSpeedAfter(double startBps, int ticks, double adm, boolean sprint) {
        double v = startBps / 20.0, a = 0.98 * (sprint ? 0.026 : 0.02), d = airDrag(adm);
        for (int i = 0; i < ticks; i++) v = (v + a) * d;
        return v * 20.0;
    }
}
