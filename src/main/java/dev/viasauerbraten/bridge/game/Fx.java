package dev.viasauerbraten.bridge.game;

import dev.viasauerbraten.Coords;
import net.kyori.adventure.sound.Sound;
import net.minestom.server.color.Color;
import net.minestom.server.coordinate.Vec;
import net.minestom.server.entity.Player;
import net.minestom.server.network.packet.server.play.ParticlePacket;
import net.minestom.server.particle.Particle;
import net.minestom.server.sound.SoundEvent;

/** Particles and sounds sent to ONE player only (other proxied players never see them). A null player = no-op (tests). */
final class Fx {
    private final Player player;

    Fx(Player player) { this.player = player; }

    static Vec mc(V3 s) { return Coords.toMc(s.x(), s.y(), s.z()); }

    void particle(Particle p, V3 at, double spread, float speed, int count) {
        if (player == null) return; // headless (tests)
        Vec v = mc(at);
        float sp = (float) spread;
        player.sendPacket(new ParticlePacket(p, true, true, v.x(), v.y(), v.z(), sp, sp, sp, speed, count));
    }

    void particleMc(Particle p, Vec v, double spread, float speed, int count) {
        if (player == null) return; // headless (tests)
        float sp = (float) spread;
        player.sendPacket(new ParticlePacket(p, true, true, v.x(), v.y(), v.z(), sp, sp, sp, speed, count));
    }

    /** Particles every {@code spacing} blocks along a sauer segment. */
    void line(Particle p, V3 from, V3 to, double spacingBlocks, int maxPoints) {
        if (player == null) return; // headless (tests)
        Vec a = mc(from), b = mc(to);
        double len = a.distance(b);
        int n = (int) Math.min(maxPoints, Math.max(1, len / spacingBlocks));
        for (int i = 0; i <= n; i++) {
            Vec v = a.add(b.sub(a).mul(i / (double) n));
            player.sendPacket(new ParticlePacket(p, true, true, v.x(), v.y(), v.z(), 0, 0, 0, 0, 1));
        }
    }

    /** A moving streak (vanilla "trail" particle flying from {@code from} to {@code to}). */
    void tracer(V3 from, V3 to, int rgb, int durationTicks, int count) {
        if (player == null) return; // headless (tests)
        Vec a = mc(from), b = mc(to);
        Particle trail = Particle.TRAIL.withProperties(b, new Color(rgb), durationTicks);
        player.sendPacket(new ParticlePacket(trail, true, true, a.x(), a.y(), a.z(), 0.02f, 0.02f, 0.02f, 0, count));
    }

    static Particle dust(int rgb, float scale) { return Particle.DUST.withProperties(new Color(rgb), scale); }

    void sound(SoundEvent s, V3 at, float volume, float pitch) {
        if (player == null) return; // headless (tests)
        Vec v = mc(at);
        // vanilla attenuates over 16 * volume blocks (volume > 1 only adds range, not loudness):
        // scale with distance so gunfire carries across the map like in Sauerbraten
        double dist = player.getPosition().distance(v.x(), v.y(), v.z());
        float vol = (float) Math.max(volume, dist / 16.0 + 0.6);
        player.playSound(Sound.sound(s, Sound.Source.PLAYER, vol, pitch), v.x(), v.y(), v.z());
    }

    /** Several layered sounds; own = played on the listener itself (no positional falloff). */
    private void layered(boolean own, V3 at, Object... spec) {
        if (player == null) return; // headless (tests)
        for (int i = 0; i < spec.length; i += 3) {
            SoundEvent ev = (SoundEvent) spec[i];
            float vol = ((Number) spec[i + 1]).floatValue(), pitch = ((Number) spec[i + 2]).floatValue();
            if (own) player.playSound(Sound.sound(ev, Sound.Source.PLAYER, vol, pitch), Sound.Emitter.self());
            else sound(ev, at, vol, pitch);
        }
    }

    /** Firing sound per sauer gun (vanilla stand-ins, layered for some punch). */
    void gunSound(int gun, V3 from, boolean own) {
        switch (gun) {
            case 0 -> layered(own, from, // chainsaw: buzzing blade
                    SoundEvent.ITEM_AXE_STRIP, 0.8f, 1.6f,
                    SoundEvent.ENTITY_PLAYER_ATTACK_SWEEP, 0.6f, 1.4f);
            case 1 -> layered(own, from, // shotgun
                    SoundEvent.ENTITY_GENERIC_EXPLODE, 0.45f, 1.9f,
                    SoundEvent.ITEM_CROSSBOW_SHOOT, 1f, 0.6f,
                    SoundEvent.BLOCK_PISTON_CONTRACT, 0.5f, 1.6f);
            case 2 -> layered(own, from, // chaingun
                    SoundEvent.ENTITY_FIREWORK_ROCKET_BLAST, 0.9f, 1.8f,
                    SoundEvent.BLOCK_IRON_TRAPDOOR_CLOSE, 0.35f, 2f);
            case 3 -> layered(own, from, // rocket launcher
                    SoundEvent.ENTITY_FIREWORK_ROCKET_LAUNCH, 1f, 0.6f,
                    SoundEvent.ENTITY_BLAZE_SHOOT, 0.7f, 0.8f);
            case 4 -> layered(own, from, // rifle
                    SoundEvent.ENTITY_FIREWORK_ROCKET_LARGE_BLAST, 1f, 1.3f,
                    SoundEvent.ITEM_CROSSBOW_SHOOT, 1f, 0.5f,
                    SoundEvent.ENTITY_FIREWORK_ROCKET_BLAST_FAR, 0.8f, 0.6f);
            case 5 -> layered(own, from, // grenade launcher
                    SoundEvent.ENTITY_SNOWBALL_THROW, 1f, 0.5f,
                    SoundEvent.BLOCK_PISTON_EXTEND, 0.6f, 1.5f);
            case 6 -> layered(own, from, // pistol
                    SoundEvent.ENTITY_FIREWORK_ROCKET_BLAST, 0.8f, 2f,
                    SoundEvent.ITEM_CROSSBOW_SHOOT, 0.6f, 1.7f);
            default -> { }
        }
    }

    /** Bullet impact on geometry (hitscan end point). */
    void impact(int gun, V3 at) {
        if (gun == 0 || gun == 3 || gun == 5) return;
        sound(gun == 4 ? SoundEvent.BLOCK_ANVIL_LAND : SoundEvent.BLOCK_STONE_HIT, at, 0.35f, gun == 4 ? 2f : 1.4f);
    }

    /** Sound at the listener (UI-like). */
    void sound(SoundEvent s, float volume, float pitch) {
        if (player == null) return; // headless (tests)
        player.playSound(Sound.sound(s, Sound.Source.MASTER, volume, pitch), net.kyori.adventure.sound.Sound.Emitter.self());
    }

    // ------------------------------------------------------------------ composite effects

    /** weapon.cpp explode(): sparks + fireball; GL uses the blue variant. */
    void explosion(int gun, V3 v) {
        boolean gl = gun == dev.viasauerbraten.sauer.Game.GUN_GL;
        particle(Particle.EXPLOSION, v, 0.4, 0, gl ? 2 : 3);
        particle(gl ? Particle.SOUL_FIRE_FLAME : Particle.FLAME, v, 0.6, 0.15f, 30);
        particle(Particle.LARGE_SMOKE, v, 0.5, 0.05f, 10);
        particle(Particle.CRIT, v, 0.3, 0.6f, 25);
        sound(gl ? SoundEvent.ENTITY_DRAGON_FIREBALL_EXPLODE : SoundEvent.ENTITY_GENERIC_EXPLODE, v, 2.5f, gl ? 1.3f : 1.0f);
        sound(SoundEvent.ENTITY_LIGHTNING_BOLT_IMPACT, v, 1.2f, gl ? 1.4f : 0.9f);
    }

    static final int STREAK = 0xFFC864, SPARK = 0xB49B4B;

    /** shoteffects() for hitscan guns (local and remote). */
    void shot(int gun, V3 from, V3 to, java.util.List<V3> rays) { shot(gun, from, to, rays, false); }

    void shot(int gun, V3 from, V3 to, java.util.List<V3> rays, boolean own) {
        gunSound(gun, from, own);
        if (gun == 1) { for (int i = 0; i < Math.min(3, rays.size()); i++) impact(gun, rays.get(i)); } else impact(gun, to);
        V3 muzzle = from.add(to.sub(from).safeNormalize().mul(2)).add(new V3(0, 0, -1.5));
        switch (gun) {
            case 0 -> { }
            case 1 -> {
                for (V3 r : rays) {
                    tracer(muzzle, r, STREAK, 6, 1);
                    particle(Particle.CRIT, r, 0.05, 0.1f, 2);
                }
                particle(Particle.FLASH.withColor(new Color(0xFFE0A0)), muzzle, 0, 0, 1);
            }
            case 2, 6 -> {
                tracer(muzzle, to, STREAK, 5, 1);
                particle(Particle.CRIT, to, 0.08, 0.2f, gun == 2 ? 4 : 6);
            }
            case 4 -> {
                line(dust(0xC8C8D0, 0.7f), muzzle, to, 0.35, 400);
                line(Particle.END_ROD, muzzle, to, 2.5, 60);
                particle(Particle.ELECTRIC_SPARK, to, 0.1, 0.3f, 15);
            }
            case 3 -> { }
            case 5 -> { }
            default -> { }
        }
    }
}
