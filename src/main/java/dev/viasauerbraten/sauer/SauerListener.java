package dev.viasauerbraten.sauer;

import java.util.List;
import java.util.Map;

/**
 * Server → client events of the Sauerbraten protocol (260), decoded by {@link SauerClient}.
 * All methods are no-ops by default.
 *
 * <p><b>Threading:</b> every method is called on the connection's ENet I/O thread, in stream order.
 * Implementations must not block; hop to the game thread for world changes.
 *
 * <p><b>Units / coordinates:</b> Sauerbraten world space: x/y horizontal, z up, 1 unit = 1 cube
 * unit (a player is 15 units tall, eye height 14). Positions of players are EYE positions. Other
 * positions (shots, flags, tokens, drops) are plain world points. Angles in degrees: yaw 0 looks along +y,
 * grows counter-clockwise (direction (-sin yaw, cos yaw)); pitch positive = up. Times in ms unless
 * stated otherwise. Convert with {@code dev.viasauerbraten.Coords}.
 *
 * <p><b>Client numbers:</b> {@code cn} values refer to server client numbers (players and bots);
 * -1 means "none / the server". {@link SauerClient#clientNum()} is the own number.
 */
public interface SauerListener {

    // ================================================================== connection

    /**
     * N_SERVINFO: first message after the ENet connect. The client answers with N_CONNECT automatically.
     *
     * @param clientNum   our client number
     * @param protocol    server protocol version (must be 260, otherwise the client disconnects)
     * @param sessionId   session id (used for password hashing)
     * @param hasPassword server is password protected
     * @param description server description (may contain \f colour codes)
     * @param authDomain  server auth domain ("" if none)
     */
    default void connected(int clientNum, int protocol, int sessionId, boolean hasPassword, String description, String authDomain) {}

    /** N_WELCOME: the server accepted us; messages may be sent from now on. Followed by map/state info. */
    default void welcome() {}

    /**
     * The connection ended (ENet disconnect, timeout, protocol mismatch or local disconnect).
     *
     * @param discReason DISC_* code sent by the server (Game.DISC_NONE if none)
     * @param message    human readable reason
     */
    default void disconnected(int discReason, String message) {}

    // ================================================================== map / game

    /**
     * N_MAPCHANGE.
     *
     * @param map      map name (e.g. "venice")
     * @param mode     game mode id (see {@link Game#GAMEMODES})
     * @param hasItems 1 on the wire: the server has no item list for this map and expects the client
     *                 to send N_ITEMLIST (done automatically via {@link MapDataProvider}); items spawn
     *                 per client rules
     */
    default void mapChange(String map, int mode, boolean hasItems) {}

    /**
     * N_ITEMLIST: currently spawned items.
     *
     * @param entityIndices map entity indices
     * @param types         entity types (I_SHELLS..I_QUAD), parallel to entityIndices
     */
    default void itemList(int[] entityIndices, int[] types) {}

    /** N_TIMEUP: seconds remaining in the match (0 = intermission). */
    default void timeUp(int secondsRemaining) {}

    /** N_PAUSEGAME. @param byClientNum who paused/resumed, -1 = server */
    default void pause(boolean paused, int byClientNum) {}

    /** N_GAMESPEED: speed in percent (100 = normal, clamped 10..1000). */
    default void gameSpeed(int speed, int byClientNum) {}

    /** N_TEAMINFO: team name → team frags (only teams with frags != 0 are listed). */
    default void teamInfo(Map<String, Integer> teamFrags) {}

    /**
     * N_CURRENTMASTER: master mode plus the clients holding privileges (all others have PRIV_NONE).
     *
     * @param masterMode MM_*
     * @param clientNums clients with privilege
     * @param privileges PRIV_* parallel to clientNums
     */
    default void currentMaster(int masterMode, int[] clientNums, int[] privileges) {}

    /** N_MASTERMODE: master mode changed (MM_*). */
    default void masterMode(int masterMode) {}

    /** N_SERVMSG: server console message (may contain \f colour codes). */
    default void servMsg(String text) {}

    /** N_ANNOUNCE: item of entity type {@code itemType} (I_QUAD / I_BOOST) spawns in 10 seconds. */
    default void announce(int itemType) {}

    // ================================================================== clients

    /**
     * N_INITCLIENT: another client joined or changed name/team/model.
     *
     * @param isNew true if this client was not known before (join), false for an update
     */
    default void initClient(int clientNum, String name, String team, int playerModel, boolean isNew) {}

    /** N_INITAI: a bot. @param aiType AI_* (1 = bot), @param skill 1..101 */
    default void initAi(int clientNum, int ownerClientNum, int aiType, int skill, int playerModel, String name, String team) {}

    /** N_CDIS: client left. */
    default void clientDisconnect(int clientNum) {}

    /** N_SWITCHNAME relayed for {@code clientNum}. */
    default void switchName(int clientNum, String name) {}

    /** N_SWITCHMODEL relayed for {@code clientNum}. */
    default void switchModel(int clientNum, int playerModel) {}

    /**
     * N_SETTEAM.
     *
     * @param reason -1 = initial / silent (also sent for us in the welcome), 0 = switched voluntarily, 1 = forced
     */
    default void setTeam(int clientNum, String team, int reason) {}

    /** N_SPECTATOR: {@code clientNum} became spectator / left spectating. */
    default void spectator(int clientNum, boolean spectating) {}

    /** N_EDITMODE relayed: client toggled coop edit mode. */
    default void editMode(int clientNum, boolean editing) {}

    /** N_CLIENTPING relayed: ping (ms) reported by {@code clientNum}. */
    default void clientPing(int clientNum, int ping) {}

    /**
     * N_PONG reply to our N_PING (sent automatically every 250 ms).
     *
     * @param rtt         round trip of this ping in ms
     * @param smoothedPing smoothed ping that the client reports to the server via N_CLIENTPING
     */
    default void pong(int rtt, int smoothedPing) {}

    // ================================================================== movement

    /**
     * N_POS of another player (channel 0). Already filtered like the real client: dropped if the client
     * is unknown, dead, or the life sequence bit does not match its current life (stale update).
     */
    default void position(PlayerPosition pos) {}

    /** N_TELEPORT of another player: entered teleporter entity {@code teleport}, arrived at {@code teledest}. */
    default void teleport(int clientNum, int teleport, int teledest) {}

    /** N_JUMPPAD of another player: used jumppad entity {@code jumppad}. */
    default void jumppad(int clientNum, int jumppad) {}

    // ================================================================== life cycle / combat

    /**
     * N_SPAWNSTATE: the server (re)spawns OUR player (or a bot we own). The client acknowledges with
     * N_SPAWN automatically (see {@link SauerClient#setAutoSpawnAck}); the caller must place the player
     * at a spawn point (the real client calls pickgamespawn).
     */
    default void spawnState(int clientNum, PlayerState state) {}

    /** N_SPAWN relayed: another player spawned with {@code state} (it is CS_SPAWNING until its first position). */
    default void spawn(int clientNum, PlayerState state) {}

    /**
     * N_RESUME entry: state of a player when joining (or when a client's score is restored).
     *
     * @param csState    CS_* state
     * @param frags      frags
     * @param flags      flags scored (ctf) / skulls (collect)
     * @param deaths     deaths
     * @param quadMillis remaining quad damage ms
     * @param state      life state
     */
    default void resume(int clientNum, int csState, int frags, int flags, int deaths, int quadMillis, PlayerState state) {}

    /** N_FORCEDEATH: {@code clientNum} is set dead (e.g. must wait to respawn). */
    default void forceDeath(int clientNum) {}

    /**
     * N_DIED.
     *
     * @param victim     victim cn
     * @param actor      killer cn (== victim for suicide)
     * @param actorFrags killer's new frag count
     * @param teamFrags  killer team's frags (team modes)
     */
    default void died(int victim, int actor, int actorFrags, int teamFrags) {}

    /** N_DAMAGE: {@code target} took {@code damage} from {@code actor}; new armour and health. */
    default void damage(int target, int actor, int damage, int armour, int health) {}

    /**
     * N_HITPUSH: knockback for {@code target} (normally only sent to its owner, i.e. us).
     * The real client adds dir * (guns[gun].hitpush * damage / weight(100)) to the velocity.
     *
     * @param dirX normalized direction (wire value / 100)
     */
    default void hitPush(int target, int gun, int damage, float dirX, float dirY, float dirZ) {}

    /**
     * N_SHOTFX: {@code clientNum} fired {@code gun} from {@code from} to {@code to} (world points).
     *
     * @param id shot id (client game time); RL/GL projectiles explode later with N_EXPLODEFX of the same id
     */
    default void shotFx(int clientNum, int gun, int id, float fromX, float fromY, float fromZ, float toX, float toY, float toZ) {}

    /** N_EXPLODEFX: projectile {@code id} of {@code clientNum} exploded. */
    default void explodeFx(int clientNum, int gun, int id) {}

    /** N_GUNSELECT relayed. */
    default void gunSelect(int clientNum, int gun) {}

    /** N_TAUNT relayed. */
    default void taunt(int clientNum) {}

    /** N_SOUND relayed: client played hardcoded sound {@code sound} (S_* index) at its position. */
    default void sound(int clientNum, int sound) {}

    // ================================================================== items

    /** N_ITEMSPAWN: item entity {@code entityIndex} (re)spawned. */
    default void itemSpawn(int entityIndex) {}

    /**
     * N_ITEMACC: {@code clientNum} picked up item {@code entityIndex}; clientNum == -1 means our pickup request
     * was refused and the item should be shown as spawned again.
     */
    default void itemAcc(int entityIndex, int clientNum) {}

    /** N_REPAMMO (capture): {@code clientNum} replenished ammo of type {@code ammoType} at a base. */
    default void repAmmo(int clientNum, int ammoType) {}

    // ================================================================== chat

    /** N_TEXT relayed: chat message of {@code clientNum} (colour codes filtered). */
    default void text(int clientNum, String text) {}

    /** N_SAYTEAM: team chat message of {@code clientNum}. */
    default void sayTeam(int clientNum, String text) {}

    // ================================================================== CTF (ctf.h)

    /**
     * Flag state in N_INITFLAGS.
     *
     * @param owner     carrier cn or -1
     * @param invisible flag is invisible (protect mode)
     * @param dropped   dropped (only meaningful when owner &lt; 0); dropX..Z is then the drop location
     * @param holdTeam  hold mode: team holding the flag or -1
     * @param holdTimeMillis hold mode: how long it has been held (ms)
     */
    record FlagState(int version, int spawnIndex, int owner, boolean invisible, boolean dropped,
                     float dropX, float dropY, float dropZ, int holdTeam, int holdTimeMillis) {}

    /** N_INITFLAGS: team scores (index 0 = team 1 "good", 1 = team 2 "evil") and flag states. */
    default void initFlags(int[] scores, List<FlagState> flags) {}

    /** N_TAKEFLAG: {@code clientNum} took flag {@code flag}. */
    default void takeFlag(int clientNum, int flag, int version) {}

    /** N_RETURNFLAG: {@code clientNum} returned flag {@code flag}. */
    default void returnFlag(int clientNum, int flag, int version) {}

    /** N_RESETFLAG: flag reset to spawn {@code spawnIndex}; {@code team} now has {@code score}. */
    default void resetFlag(int flag, int version, int spawnIndex, int team, int score) {}

    /** N_DROPFLAG: {@code clientNum} dropped {@code flag} at world point (x,y,z). */
    default void dropFlag(int clientNum, int flag, int version, float x, float y, float z) {}

    /**
     * N_SCOREFLAG: {@code clientNum} scored.
     *
     * @param relayFlag    flag carried (relayed) or -1
     * @param goalFlag     own flag at which it was scored
     * @param goalSpawn    spawn index of the goal flag
     * @param team         scoring team
     * @param score        new team score
     * @param ownerFlags   scorer's personal flag count
     */
    default void scoreFlag(int clientNum, int relayFlag, int relayVersion, int goalFlag, int goalVersion, int goalSpawn,
                           int team, int score, int ownerFlags) {}

    /** N_INVISFLAG (protect): flag visibility. */
    default void invisFlag(int flag, boolean invisible) {}

    // ================================================================== capture (capture.h)

    /** Base in N_BASES: ammo type, owning team, attacking team, conversion progress, stored ammo. */
    record BaseState(int ammoType, String owner, String enemy, int converted, int ammo) {}

    /** N_BASES: all bases of the map (index = base number). */
    default void bases(List<BaseState> bases) {}

    /** N_BASEINFO: base {@code base} changed. */
    default void baseInfo(int base, String owner, String enemy, int converted, int ammo) {}

    /** N_BASESCORE: {@code team}'s total score; base -1 = initial/instant score. */
    default void baseScore(int base, String team, int total) {}

    /** N_BASEREGEN (regen capture): {@code clientNum} regenerated (new health/armour (green), ammo of ammoType). */
    default void baseRegen(int clientNum, int health, int armour, int ammoType, int ammo) {}

    // ================================================================== collect (collect.h)

    /** Token (skull) in N_INITTOKENS; position is the world point as sent (before movetoken). */
    record TokenState(int id, int team, int yaw, float x, float y, float z) {}

    /**
     * N_INITTOKENS.
     *
     * @param scores        team scores (2)
     * @param tokens        tokens lying around
     * @param carriers      clients carrying tokens
     * @param carriedTokens tokens carried, parallel to carriers
     */
    default void initTokens(int[] scores, List<TokenState> tokens, int[] carriers, int[] carriedTokens) {}

    /** N_TAKETOKEN: {@code clientNum} took token {@code id} and now carries {@code total}. */
    default void takeToken(int clientNum, int id, int total) {}

    /** N_EXPIRETOKENS: tokens removed. */
    default void expireTokens(int[] ids) {}

    /** N_DROPTOKENS: tokens dropped by (killed) {@code clientNum} at world point (x,y,z). */
    default void dropTokens(int clientNum, float x, float y, float z, int[] ids, int[] teams, int[] yaws) {}

    /** N_DEPOSITTOKENS: {@code clientNum} deposited {@code deposited} tokens at base {@code base}. */
    default void depositTokens(int clientNum, int base, int deposited, int team, int score, int flags) {}

    /** N_STEALTOKENS: {@code clientNum} stole tokens from base {@code base}. */
    default void stealTokens(int clientNum, int team, int base, int enemyTeam, int score,
                             float x, float y, float z, int[] ids, int[] yaws) {}

    // ================================================================== edit / demo / auth / misc

    /** N_NEWMAP: {@code clientNum} started a new map of size 2^size (negative = enlarge). */
    default void newMap(int clientNum, int size) {}

    /** N_SENDMAP (channel 2): raw .ogz bytes of a map sent by the server (coop edit /getmap). */
    default void sendMap(byte[] ogz) {}

    /** N_SENDDEMO (channel 2): raw demo file. */
    default void sendDemo(int tag, byte[] demo) {}

    /** N_SENDDEMOLIST. */
    default void demoList(String[] demos) {}

    /** N_DEMOPLAYBACK: demo playback started/stopped; our client number becomes {@code clientNum}. */
    default void demoPlayback(boolean on, int clientNum) {}

    /** N_EDITENT relayed: coop edit of entity {@code index}; (x,y,z) world point, attrs = attr1..attr5. */
    default void editEntity(int clientNum, int index, float x, float y, float z, int type, int[] attrs) {}

    /**
     * Any other coop-edit message (N_EDITF, N_EDITT, N_EDITM, N_FLIP, N_COPY, N_PASTE, N_ROTATE,
     * N_REPLACE, N_DELCUBE, N_EDITVSLOT, N_REMIP, N_CLIPBOARD, N_UNDO, N_REDO, N_EDITVAR): parsed and skipped.
     */
    default void editMessage(int clientNum, int type) {}

    /** N_REQAUTH: server asks for an auth key of domain {@code domain}. */
    default void reqAuth(String domain) {}

    /** N_AUTHCHAL: auth challenge. */
    default void authChallenge(String domain, int id, String challenge) {}

    /**
     * A message type the parser does not know (or a malformed packet). Like the real client the rest of
     * the packet (or N_CLIENT sub-packet) is dropped.
     */
    default void unknownMessage(int channel, int type, int clientNum) {}
}
