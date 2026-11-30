package dev.viasauerbraten.sauer;

/**
 * One hit entry of N_SHOOT / N_EXPLODE (weapon.cpp hitmsg, server.cpp hitinfo).
 *
 * @param target       victim client number
 * @param lifeSequence victim's current life sequence (server ignores hits on a stale life)
 * @param dist         for shots: distance from the shot origin to the victim in units (server
 *                     rejects dist &gt; range+1); for explosions: distance of the victim from the
 *                     explosion centre (damage scales with 1 - dist/1.5/exprad); sent as int(dist*16)
 * @param rays         for shots: number of rays that hit (shotgun up to 20, else 1); explosions: 1
 * @param dirX         normalized push direction (shot direction), sent as int(dir*100); use 0,0,0 for self
 */
public record Hit(int target, int lifeSequence, float dist, int rays, float dirX, float dirY, float dirZ) {
}
