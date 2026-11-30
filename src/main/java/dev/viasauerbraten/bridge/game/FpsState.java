package dev.viasauerbraten.bridge.game;

import dev.viasauerbraten.sauer.Game;
import dev.viasauerbraten.sauer.PlayerState;

import static dev.viasauerbraten.sauer.Game.*;

/** Port of game.h {@code fpsstate}: the own player's local health/armour/ammo bookkeeping. */
public final class FpsState {
    public int health = 100, maxHealth = 100;
    public int armour, armourType = A_BLUE;
    public int quadMillis;
    public int gunSelect = GUN_PISTOL;
    public final int[] ammo = new int[NUMGUNS];

    public void apply(PlayerState s) {
        health = s.health();
        maxHealth = s.maxHealth();
        armour = s.armour();
        armourType = s.armourType();
        gunSelect = s.gunSelect();
        for (int i = 0; i < NUMGUNS; i++) ammo[i] = i < s.ammo().length ? s.ammo()[i] : 0;
        ammo[GUN_FIST] = 1;
    }

    /** fpsstate::respawn(). */
    public void respawn() {
        maxHealth = 100;
        health = maxHealth;
        armour = 0;
        armourType = A_BLUE;
        quadMillis = 0;
        gunSelect = GUN_PISTOL;
        java.util.Arrays.fill(ammo, 0);
        ammo[GUN_FIST] = 1;
    }

    public boolean canPickup(int type) {
        if (type < I_SHELLS || type > I_QUAD) return false;
        Game.ItemStat is = Game.itemStat(type);
        return switch (type) {
            case I_BOOST -> maxHealth < is.max() || health < maxHealth;
            case I_HEALTH -> health < maxHealth;
            case I_GREENARMOUR -> !(armourType == A_YELLOW && armour >= 100) && (armourType == A_BLUE || armour < is.max());
            case I_YELLOWARMOUR -> armourType == A_BLUE || armour < is.max();
            case I_QUAD -> quadMillis < is.max();
            default -> ammo[is.info()] < is.max();
        };
    }

    public void pickup(int type) {
        if (type < I_SHELLS || type > I_QUAD) return;
        Game.ItemStat is = Game.itemStat(type);
        switch (type) {
            case I_BOOST -> {
                maxHealth = Math.min(maxHealth + is.info(), is.max());
                health = Math.min(health + is.add(), maxHealth);
            }
            case I_HEALTH -> health = Math.min(health + is.add(), maxHealth);
            case I_GREENARMOUR, I_YELLOWARMOUR -> {
                armour = Math.min(armour + is.add(), is.max());
                armourType = is.info();
            }
            case I_QUAD -> quadMillis = Math.min(quadMillis + is.add(), is.max());
            default -> ammo[is.info()] = Math.min(ammo[is.info()] + is.add(), is.max());
        }
    }

    /** weapon.cpp weaponswitch(): best gun with ammo. */
    public int weaponSwitch() {
        int s = gunSelect;
        if (s != GUN_CG && ammo[GUN_CG] > 0) return GUN_CG;
        if (s != GUN_RL && ammo[GUN_RL] > 0) return GUN_RL;
        if (s != GUN_SG && ammo[GUN_SG] > 0) return GUN_SG;
        if (s != GUN_RIFLE && ammo[GUN_RIFLE] > 0) return GUN_RIFLE;
        if (s != GUN_GL && ammo[GUN_GL] > 0) return GUN_GL;
        if (s != GUN_PISTOL && ammo[GUN_PISTOL] > 0) return GUN_PISTOL;
        return GUN_FIST;
    }

    /** capture.h / entities.cpp addammo for N_REPAMMO / base regen. */
    public void addAmmo(int gun, int k, int scale) {
        if (gun < GUN_SG || gun > GUN_PISTOL) return;
        Game.ItemStat is = Game.ITEMSTATS.get(gun - GUN_SG);
        ammo[gun] = Math.min(ammo[gun] + (is.add() * k) / scale, is.max());
    }
}
