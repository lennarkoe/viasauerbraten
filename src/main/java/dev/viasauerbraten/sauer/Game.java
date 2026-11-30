package dev.viasauerbraten.sauer;

import java.util.List;

/**
 * Game constants and tables from fpsgame/game.h and shared/ents.h (Sauerbraten 2020, protocol 260).
 * Units: distances in sauer cube units (1 player is 15 units tall), times in milliseconds.
 */
public final class Game {
    private Game() {}

    // ------------------------------------------------------------------ network quantization (game.h)

    /** Scale for world locations on the wire (int = float * DMF). */
    public static final float DMF = 16.0f;
    /** Scale for normalized vectors on the wire. */
    public static final float DNF = 100.0f;
    /** Scale for velocity magnitudes on the wire. */
    public static final float DVELF = 1.0f;

    public static final int MAXNAMELEN = 15;
    public static final int MAXTEAMLEN = 4;
    public static final int MAXTRANS = 5000;
    public static final int MAXRAYS = 20;
    public static final int EXP_SELFDAMDIV = 2;
    public static final float EXP_SELFPUSH = 2.5f;
    public static final float EXP_DISTSCALE = 1.5f;

    /** Player physics defaults (physent): eye height, height above eye, radius, default max speed. */
    public static final float EYEHEIGHT = 14f, ABOVEEYE = 1f, RADIUS = 4.1f, MAXSPEED = 100f;

    // ------------------------------------------------------------------ static entity types

    public static final int ET_EMPTY = 0, ET_LIGHT = 1, ET_MAPMODEL = 2, ET_PLAYERSTART = 3, ET_ENVMAP = 4,
            ET_PARTICLES = 5, ET_SOUND = 6, ET_SPOTLIGHT = 7, ET_GAMESPECIFIC = 8;

    public static final int NOTUSED = ET_EMPTY, LIGHT = ET_LIGHT, MAPMODEL = ET_MAPMODEL, PLAYERSTART = 3,
            ENVMAP = ET_ENVMAP, PARTICLES = ET_PARTICLES, MAPSOUND = ET_SOUND, SPOTLIGHT = ET_SPOTLIGHT,
            I_SHELLS = 8, I_BULLETS = 9, I_ROCKETS = 10, I_ROUNDS = 11, I_GRENADES = 12, I_CARTRIDGES = 13,
            I_HEALTH = 14, I_BOOST = 15, I_GREENARMOUR = 16, I_YELLOWARMOUR = 17, I_QUAD = 18,
            TELEPORT = 19, TELEDEST = 20, MONSTER = 21, CARROT = 22, JUMPPAD = 23, BASE = 24, RESPAWNPOINT = 25,
            BOX = 26, BARREL = 27, PLATFORM = 28, ELEVATOR = 29, FLAG = 30, MAXENTTYPES = 31;

    // ------------------------------------------------------------------ guns, armour

    public static final int GUN_FIST = 0, GUN_SG = 1, GUN_CG = 2, GUN_RL = 3, GUN_RIFLE = 4, GUN_GL = 5,
            GUN_PISTOL = 6, GUN_FIREBALL = 7, GUN_ICEBALL = 8, GUN_SLIMEBALL = 9, GUN_BITE = 10, GUN_BARREL = 11,
            NUMGUNS = 12;

    /** Armour types; absorb 25/50/75 % ((type+1)*25) of damage. */
    public static final int A_BLUE = 0, A_GREEN = 1, A_YELLOW = 2;

    // ------------------------------------------------------------------ client / physics states (ents.h)

    public static final int CS_ALIVE = 0, CS_DEAD = 1, CS_SPAWNING = 2, CS_LAGGED = 3, CS_EDITING = 4, CS_SPECTATOR = 5;

    public static final int PHYS_FLOAT = 0, PHYS_FALL = 1, PHYS_SLIDE = 2, PHYS_SLOPE = 3, PHYS_FLOOR = 4,
            PHYS_STEP_UP = 5, PHYS_STEP_DOWN = 6, PHYS_BOUNCE = 7;

    // ------------------------------------------------------------------ privileges, master modes

    public static final int PRIV_NONE = 0, PRIV_MASTER = 1, PRIV_AUTH = 2, PRIV_ADMIN = 3;

    public static final int MM_AUTH = -1, MM_OPEN = 0, MM_VETO = 1, MM_LOCKED = 2, MM_PRIVATE = 3, MM_PASSWORD = 4;

    /** Disconnect reasons (shared/iengine.h DISC_*), sent as ENet disconnect data. */
    public static final int DISC_NONE = 0, DISC_EOP = 1, DISC_LOCAL = 2, DISC_KICK = 3, DISC_MSGERR = 4,
            DISC_IPBAN = 5, DISC_PRIVATE = 6, DISC_MAXCLIENTS = 7, DISC_TIMEOUT = 8, DISC_OVERFLOW = 9,
            DISC_PASSWORD = 10, DISC_NUM = 11;

    private static final String[] DISC_REASONS = {
            null, "end of packet", "server is in local mode", "kicked/banned", "message error", "ip is banned",
            "server is in private mode", "server FULL", "connection timed out", "overflow", "invalid password"
    };

    /** engine/server.cpp disconnectreason(); null for DISC_NONE / unknown. */
    public static String disconnectReason(int reason) {
        return reason >= 0 && reason < DISC_REASONS.length ? DISC_REASONS[reason] : null;
    }

    // ------------------------------------------------------------------ game modes

    public static final int M_TEAM = 1, M_NOITEMS = 1 << 1, M_NOAMMO = 1 << 2, M_INSTA = 1 << 3,
            M_EFFICIENCY = 1 << 4, M_TACTICS = 1 << 5, M_CAPTURE = 1 << 6, M_REGEN = 1 << 7, M_CTF = 1 << 8,
            M_PROTECT = 1 << 9, M_HOLD = 1 << 10, M_EDIT = 1 << 12, M_DEMO = 1 << 13, M_LOCAL = 1 << 14,
            M_LOBBY = 1 << 15, M_DMSP = 1 << 16, M_CLASSICSP = 1 << 17, M_SLOWMO = 1 << 18, M_COLLECT = 1 << 19;

    public record GameMode(int id, String name, int flags) {}

    public static final int STARTGAMEMODE = -3;

    public static final List<GameMode> GAMEMODES = List.of(
            new GameMode(-3, "SP", M_LOCAL | M_CLASSICSP),
            new GameMode(-2, "DMSP", M_LOCAL | M_DMSP),
            new GameMode(-1, "demo", M_DEMO | M_LOCAL),
            new GameMode(0, "ffa", M_LOBBY),
            new GameMode(1, "coop edit", M_EDIT),
            new GameMode(2, "teamplay", M_TEAM),
            new GameMode(3, "instagib", M_NOITEMS | M_INSTA),
            new GameMode(4, "insta team", M_NOITEMS | M_INSTA | M_TEAM),
            new GameMode(5, "efficiency", M_NOITEMS | M_EFFICIENCY),
            new GameMode(6, "effic team", M_NOITEMS | M_EFFICIENCY | M_TEAM),
            new GameMode(7, "tactics", M_NOITEMS | M_TACTICS),
            new GameMode(8, "tac team", M_NOITEMS | M_TACTICS | M_TEAM),
            new GameMode(9, "capture", M_NOAMMO | M_TACTICS | M_CAPTURE | M_TEAM),
            new GameMode(10, "regen capture", M_NOITEMS | M_CAPTURE | M_REGEN | M_TEAM),
            new GameMode(11, "ctf", M_CTF | M_TEAM),
            new GameMode(12, "insta ctf", M_NOITEMS | M_INSTA | M_CTF | M_TEAM),
            new GameMode(13, "protect", M_CTF | M_PROTECT | M_TEAM),
            new GameMode(14, "insta protect", M_NOITEMS | M_INSTA | M_CTF | M_PROTECT | M_TEAM),
            new GameMode(15, "hold", M_CTF | M_HOLD | M_TEAM),
            new GameMode(16, "insta hold", M_NOITEMS | M_INSTA | M_CTF | M_HOLD | M_TEAM),
            new GameMode(17, "effic ctf", M_NOITEMS | M_EFFICIENCY | M_CTF | M_TEAM),
            new GameMode(18, "effic protect", M_NOITEMS | M_EFFICIENCY | M_CTF | M_PROTECT | M_TEAM),
            new GameMode(19, "effic hold", M_NOITEMS | M_EFFICIENCY | M_CTF | M_HOLD | M_TEAM),
            new GameMode(20, "collect", M_COLLECT | M_TEAM),
            new GameMode(21, "insta collect", M_NOITEMS | M_INSTA | M_COLLECT | M_TEAM),
            new GameMode(22, "effic collect", M_NOITEMS | M_EFFICIENCY | M_COLLECT | M_TEAM));

    public static boolean modeValid(int mode) { return mode >= STARTGAMEMODE && mode < STARTGAMEMODE + GAMEMODES.size(); }

    public static int modeFlags(int mode) { return modeValid(mode) ? GAMEMODES.get(mode - STARTGAMEMODE).flags() : 0; }

    public static String modeName(int mode) { return modeValid(mode) ? GAMEMODES.get(mode - STARTGAMEMODE).name() : "unknown"; }

    /** m_check */
    public static boolean modeCheck(int mode, int flag) { return modeValid(mode) && (modeFlags(mode) & flag) != 0; }

    /** m_checknot */
    public static boolean modeCheckNot(int mode, int flag) { return modeValid(mode) && (modeFlags(mode) & flag) == 0; }

    /** m_checkall */
    public static boolean modeCheckAll(int mode, int flag) { return modeValid(mode) && (modeFlags(mode) & flag) == flag; }

    /** m_checkonly */
    public static boolean modeCheckOnly(int mode, int flag, int exclude) {
        return modeValid(mode) && (modeFlags(mode) & (flag | exclude)) == flag;
    }

    public static boolean mNoItems(int m) { return modeCheck(m, M_NOITEMS); }
    public static boolean mNoAmmo(int m) { return modeCheck(m, M_NOAMMO | M_NOITEMS); }
    public static boolean mInsta(int m) { return modeCheck(m, M_INSTA); }
    public static boolean mTactics(int m) { return modeCheck(m, M_TACTICS); }
    public static boolean mEfficiency(int m) { return modeCheck(m, M_EFFICIENCY); }
    public static boolean mCapture(int m) { return modeCheck(m, M_CAPTURE); }
    public static boolean mRegenCapture(int m) { return modeCheckAll(m, M_CAPTURE | M_REGEN); }
    public static boolean mCtf(int m) { return modeCheck(m, M_CTF); }
    public static boolean mProtect(int m) { return modeCheckAll(m, M_CTF | M_PROTECT); }
    public static boolean mHold(int m) { return modeCheckAll(m, M_CTF | M_HOLD); }
    public static boolean mCollect(int m) { return modeCheck(m, M_COLLECT); }
    public static boolean mTeamMode(int m) { return modeCheck(m, M_TEAM); }
    public static boolean mDemo(int m) { return modeCheck(m, M_DEMO); }
    public static boolean mEdit(int m) { return modeCheck(m, M_EDIT); }
    public static boolean mLobby(int m) { return modeCheck(m, M_LOBBY); }
    public static boolean mTimed(int m) { return modeCheckNot(m, M_DEMO | M_EDIT | M_LOCAL); }
    public static boolean mMp(int m) { return modeCheckNot(m, M_LOCAL); }

    // ------------------------------------------------------------------ tables

    /**
     * game.h itemstats[], indexed by (item type - I_SHELLS). {@code info} is the gun for ammo,
     * the max health bonus for boost, the armour type for armours, -1 otherwise.
     */
    public record ItemStat(int add, int max, String name, int info) {}

    public static final List<ItemStat> ITEMSTATS = List.of(
            new ItemStat(10, 30, "SG", GUN_SG),
            new ItemStat(20, 60, "CG", GUN_CG),
            new ItemStat(5, 15, "RL", GUN_RL),
            new ItemStat(5, 15, "RI", GUN_RIFLE),
            new ItemStat(10, 30, "GL", GUN_GL),
            new ItemStat(30, 120, "PI", GUN_PISTOL),
            new ItemStat(25, 100, "H", -1),
            new ItemStat(100, 200, "MH", 50),
            new ItemStat(100, 100, "GA", A_GREEN),
            new ItemStat(200, 200, "YA", A_YELLOW),
            new ItemStat(20000, 30000, "Q", -1));

    /** Item stat for an entity type I_SHELLS..I_QUAD, or null. */
    public static ItemStat itemStat(int entityType) {
        return entityType >= I_SHELLS && entityType <= I_QUAD ? ITEMSTATS.get(entityType - I_SHELLS) : null;
    }

    /**
     * game.h guns[]. attackdelay ms, damage per ray, spread (offsetray), projspeed (units/s, 0 = hitscan),
     * kickamount, range (units, 0 = unlimited), rays, hitpush, exprad (explosion radius, units),
     * ttl (ms, grenades).
     */
    public record GunInfo(int attackDelay, int damage, int spread, int projSpeed, int kickAmount, int range,
                          int rays, int hitPush, int expRad, int ttl, String name, String file) {}

    public static final List<GunInfo> GUNS = List.of(
            new GunInfo(250, 50, 0, 0, 0, 14, 1, 80, 0, 0, "fist", "fist"),
            new GunInfo(1400, 10, 400, 0, 20, 1024, 20, 80, 0, 0, "shotgun", "shotg"),
            new GunInfo(100, 30, 100, 0, 7, 1024, 1, 80, 0, 0, "chaingun", "chaing"),
            new GunInfo(800, 120, 0, 320, 10, 1024, 1, 160, 40, 0, "rocketlauncher", "rocket"),
            new GunInfo(1500, 100, 0, 0, 30, 2048, 1, 80, 0, 0, "rifle", "rifle"),
            new GunInfo(600, 90, 0, 200, 10, 1024, 1, 250, 45, 1500, "grenadelauncher", "gl"),
            new GunInfo(500, 35, 50, 0, 7, 1024, 1, 80, 0, 0, "pistol", "pistol"),
            new GunInfo(200, 20, 0, 200, 1, 1024, 1, 80, 40, 0, "fireball", null),
            new GunInfo(200, 40, 0, 120, 1, 1024, 1, 80, 40, 0, "iceball", null),
            new GunInfo(200, 30, 0, 640, 1, 1024, 1, 80, 40, 0, "slimeball", null),
            new GunInfo(250, 50, 0, 0, 1, 12, 1, 80, 0, 0, "bite", null),
            new GunInfo(0, 120, 0, 0, 0, 0, 1, 80, 40, 0, "barrel", null));

    public static GunInfo gun(int gun) { return GUNS.get(gun); }
}
