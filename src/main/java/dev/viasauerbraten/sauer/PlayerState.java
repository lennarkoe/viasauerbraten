package dev.viasauerbraten.sauer;

/**
 * Player life state as sent by the server (server.cpp sendstate / client.cpp parsestate).
 *
 * @param lifeSequence respawn counter (0..127), must be echoed in N_SPAWN and hit messages
 * @param health       current health
 * @param maxHealth    max health (100, up to 200 with boosts)
 * @param armour       armour points
 * @param armourType   A_BLUE / A_GREEN / A_YELLOW
 * @param gunSelect    selected gun GUN_FIST..GUN_PISTOL
 * @param ammo         ammo indexed by gun (length NUMGUNS); only GUN_SG..GUN_PISTOL travel on the wire
 *                     (ammo[GUN_FIST] is set to 1 like fpsstate::respawn)
 */
public record PlayerState(int lifeSequence, int health, int maxHealth, int armour, int armourType,
                          int gunSelect, int[] ammo) {
}
