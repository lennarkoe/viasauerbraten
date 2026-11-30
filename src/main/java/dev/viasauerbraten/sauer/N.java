package dev.viasauerbraten.sauer;

/**
 * Sauerbraten network message ids, exactly the {@code N_*} enum of fpsgame/game.h (protocol 260),
 * in order. The {@code N_} prefix is dropped: {@code N.SERVINFO == N_SERVINFO}.
 */
public final class N {
    private N() {}

    public static final int CONNECT = 0;
    public static final int SERVINFO = 1;
    public static final int WELCOME = 2;
    public static final int INITCLIENT = 3;
    public static final int POS = 4;
    public static final int TEXT = 5;
    public static final int SOUND = 6;
    public static final int CDIS = 7;
    public static final int SHOOT = 8;
    public static final int EXPLODE = 9;
    public static final int SUICIDE = 10;
    public static final int DIED = 11;
    public static final int DAMAGE = 12;
    public static final int HITPUSH = 13;
    public static final int SHOTFX = 14;
    public static final int EXPLODEFX = 15;
    public static final int TRYSPAWN = 16;
    public static final int SPAWNSTATE = 17;
    public static final int SPAWN = 18;
    public static final int FORCEDEATH = 19;
    public static final int GUNSELECT = 20;
    public static final int TAUNT = 21;
    public static final int MAPCHANGE = 22;
    public static final int MAPVOTE = 23;
    public static final int TEAMINFO = 24;
    public static final int ITEMSPAWN = 25;
    public static final int ITEMPICKUP = 26;
    public static final int ITEMACC = 27;
    public static final int TELEPORT = 28;
    public static final int JUMPPAD = 29;
    public static final int PING = 30;
    public static final int PONG = 31;
    public static final int CLIENTPING = 32;
    public static final int TIMEUP = 33;
    public static final int FORCEINTERMISSION = 34;
    public static final int SERVMSG = 35;
    public static final int ITEMLIST = 36;
    public static final int RESUME = 37;
    public static final int EDITMODE = 38;
    public static final int EDITENT = 39;
    public static final int EDITF = 40;
    public static final int EDITT = 41;
    public static final int EDITM = 42;
    public static final int FLIP = 43;
    public static final int COPY = 44;
    public static final int PASTE = 45;
    public static final int ROTATE = 46;
    public static final int REPLACE = 47;
    public static final int DELCUBE = 48;
    public static final int REMIP = 49;
    public static final int EDITVSLOT = 50;
    public static final int UNDO = 51;
    public static final int REDO = 52;
    public static final int NEWMAP = 53;
    public static final int GETMAP = 54;
    public static final int SENDMAP = 55;
    public static final int CLIPBOARD = 56;
    public static final int EDITVAR = 57;
    public static final int MASTERMODE = 58;
    public static final int KICK = 59;
    public static final int CLEARBANS = 60;
    public static final int CURRENTMASTER = 61;
    public static final int SPECTATOR = 62;
    public static final int SETMASTER = 63;
    public static final int SETTEAM = 64;
    public static final int BASES = 65;
    public static final int BASEINFO = 66;
    public static final int BASESCORE = 67;
    public static final int REPAMMO = 68;
    public static final int BASEREGEN = 69;
    public static final int ANNOUNCE = 70;
    public static final int LISTDEMOS = 71;
    public static final int SENDDEMOLIST = 72;
    public static final int GETDEMO = 73;
    public static final int SENDDEMO = 74;
    public static final int DEMOPLAYBACK = 75;
    public static final int RECORDDEMO = 76;
    public static final int STOPDEMO = 77;
    public static final int CLEARDEMOS = 78;
    public static final int TAKEFLAG = 79;
    public static final int RETURNFLAG = 80;
    public static final int RESETFLAG = 81;
    public static final int INVISFLAG = 82;
    public static final int TRYDROPFLAG = 83;
    public static final int DROPFLAG = 84;
    public static final int SCOREFLAG = 85;
    public static final int INITFLAGS = 86;
    public static final int SAYTEAM = 87;
    public static final int CLIENT = 88;
    public static final int AUTHTRY = 89;
    public static final int AUTHKICK = 90;
    public static final int AUTHCHAL = 91;
    public static final int AUTHANS = 92;
    public static final int REQAUTH = 93;
    public static final int PAUSEGAME = 94;
    public static final int GAMESPEED = 95;
    public static final int ADDBOT = 96;
    public static final int DELBOT = 97;
    public static final int INITAI = 98;
    public static final int FROMAI = 99;
    public static final int BOTLIMIT = 100;
    public static final int BOTBALANCE = 101;
    public static final int MAPCRC = 102;
    public static final int CHECKMAPS = 103;
    public static final int SWITCHNAME = 104;
    public static final int SWITCHMODEL = 105;
    public static final int SWITCHTEAM = 106;
    public static final int INITTOKENS = 107;
    public static final int TAKETOKEN = 108;
    public static final int EXPIRETOKENS = 109;
    public static final int DROPTOKENS = 110;
    public static final int DEPOSITTOKENS = 111;
    public static final int STEALTOKENS = 112;
    public static final int SERVCMD = 113;
    public static final int DEMOPACKET = 114;
    public static final int NUMMSG = 115;

    /** game.h PROTOCOL_VERSION. */
    public static final int PROTOCOL_VERSION = 260;

    /**
     * game.h msgsizes[] via server::msgsizelookup: number of ints including the type for fixed size
     * messages, 0 for variable size, -1 for messages not in the table.
     */
    private static final int[] SIZES = { 0, 0, 1, 0, 0, 0, 2, 2, 0, 0, 1, 5, 6, 7, 10, 4, 1, 14, 3, 2, 2, 1, 0, 0, 0, 2, 2, 3, -1, -1, 2, 2, 2, 2, 1, 0, 0, 0, 2, 11, 16, 16, 16, 14, 14, 14, 15, 17, 14, 1, 16, 0, 0, 2, 1, 0, -1, 0, 2, 0, 1, 0, 3, 0, 0, 0, 0, 0, 1, 6, 2, 1, 0, 3, 0, 3, 2, 1, 2, 3, 4, 6, 3, 1, 7, 10, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 2, 1, 0, 2, 2, 2, 0, 1, 0, 2, 0, 0, 2, 0, 0, 2, 0, 0, 0 };

    private static final String[] NAMES = { "N_CONNECT", "N_SERVINFO", "N_WELCOME", "N_INITCLIENT", "N_POS", "N_TEXT", "N_SOUND", "N_CDIS", "N_SHOOT", "N_EXPLODE", "N_SUICIDE", "N_DIED", "N_DAMAGE", "N_HITPUSH", "N_SHOTFX", "N_EXPLODEFX", "N_TRYSPAWN", "N_SPAWNSTATE", "N_SPAWN", "N_FORCEDEATH", "N_GUNSELECT", "N_TAUNT", "N_MAPCHANGE", "N_MAPVOTE", "N_TEAMINFO", "N_ITEMSPAWN", "N_ITEMPICKUP", "N_ITEMACC", "N_TELEPORT", "N_JUMPPAD", "N_PING", "N_PONG", "N_CLIENTPING", "N_TIMEUP", "N_FORCEINTERMISSION", "N_SERVMSG", "N_ITEMLIST", "N_RESUME", "N_EDITMODE", "N_EDITENT", "N_EDITF", "N_EDITT", "N_EDITM", "N_FLIP", "N_COPY", "N_PASTE", "N_ROTATE", "N_REPLACE", "N_DELCUBE", "N_REMIP", "N_EDITVSLOT", "N_UNDO", "N_REDO", "N_NEWMAP", "N_GETMAP", "N_SENDMAP", "N_CLIPBOARD", "N_EDITVAR", "N_MASTERMODE", "N_KICK", "N_CLEARBANS", "N_CURRENTMASTER", "N_SPECTATOR", "N_SETMASTER", "N_SETTEAM", "N_BASES", "N_BASEINFO", "N_BASESCORE", "N_REPAMMO", "N_BASEREGEN", "N_ANNOUNCE", "N_LISTDEMOS", "N_SENDDEMOLIST", "N_GETDEMO", "N_SENDDEMO", "N_DEMOPLAYBACK", "N_RECORDDEMO", "N_STOPDEMO", "N_CLEARDEMOS", "N_TAKEFLAG", "N_RETURNFLAG", "N_RESETFLAG", "N_INVISFLAG", "N_TRYDROPFLAG", "N_DROPFLAG", "N_SCOREFLAG", "N_INITFLAGS", "N_SAYTEAM", "N_CLIENT", "N_AUTHTRY", "N_AUTHKICK", "N_AUTHCHAL", "N_AUTHANS", "N_REQAUTH", "N_PAUSEGAME", "N_GAMESPEED", "N_ADDBOT", "N_DELBOT", "N_INITAI", "N_FROMAI", "N_BOTLIMIT", "N_BOTBALANCE", "N_MAPCRC", "N_CHECKMAPS", "N_SWITCHNAME", "N_SWITCHMODEL", "N_SWITCHTEAM", "N_INITTOKENS", "N_TAKETOKEN", "N_EXPIRETOKENS", "N_DROPTOKENS", "N_DEPOSITTOKENS", "N_STEALTOKENS", "N_SERVCMD", "N_DEMOPACKET" };

    public static int msgSize(int type) { return type >= 0 && type < NUMMSG ? SIZES[type] : -1; }

    /** C enum name (e.g. "N_SERVINFO") or "N_?&lt;type&gt;". */
    public static String name(int type) { return type >= 0 && type < NUMMSG ? NAMES[type] : "N_?" + type; }
}
