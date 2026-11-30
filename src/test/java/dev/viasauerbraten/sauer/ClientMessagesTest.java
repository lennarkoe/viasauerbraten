package dev.viasauerbraten.sauer;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Every writer method of SauerClient must produce messages that server.cpp parsepacket consumes exactly.
 * The parser below mirrors server.cpp (case by case for variable messages, msgsizes[] for the rest).
 */
class ClientMessagesTest {

    private static List<String> serverParse(byte[] data) {
        SauerBuf p = SauerBuf.wrap(data);
        List<String> out = new ArrayList<>();
        while (p.remaining() > 0) {
            int type = p.getInt();
            StringBuilder sb = new StringBuilder(N.name(type));
            switch (type) {
                case N.TEXT, N.SAYTEAM, N.SWITCHNAME, N.SWITCHTEAM, N.SERVCMD -> sb.append(' ').append(p.getString());
                case N.MAPCRC -> sb.append(' ').append(p.getString()).append(' ').append(p.getInt());
                case N.MAPVOTE -> sb.append(' ').append(p.getString()).append(' ').append(p.getInt());
                case N.KICK, N.SETTEAM -> sb.append(' ').append(p.getInt()).append(' ').append(p.getString());
                case N.SETMASTER -> sb.append(' ').append(p.getInt()).append(' ').append(p.getInt()).append(" '").append(p.getString()).append('\'');
                case N.AUTHTRY -> sb.append(' ').append(p.getString()).append(' ').append(p.getString());
                case N.SWITCHMODEL, N.PING, N.CLIENTPING, N.PAUSEGAME, N.GAMESPEED -> sb.append(' ').append(p.getInt());
                case N.SHOOT -> {
                    sb.append(" id=").append(p.getInt()).append(" gun=").append(p.getInt());
                    for (int k = 0; k < 6; k++) sb.append(' ').append(p.getInt());
                    int hits = p.getInt();
                    sb.append(" hits=").append(hits);
                    for (int h = 0; h < hits; h++) for (int k = 0; k < 7; k++) sb.append(' ').append(p.getInt());
                }
                case N.EXPLODE -> {
                    sb.append(" t=").append(p.getInt()).append(" gun=").append(p.getInt()).append(" id=").append(p.getInt());
                    int hits = p.getInt();
                    sb.append(" hits=").append(hits);
                    for (int h = 0; h < hits; h++) for (int k = 0; k < 7; k++) sb.append(' ').append(p.getInt());
                }
                case N.ITEMLIST -> {
                    int n;
                    while ((n = p.getInt()) >= 0 && !p.overread()) sb.append(' ').append(n).append(':').append(p.getInt());
                }
                default -> {
                    int size = N.msgSize(type);
                    assertTrue(size > 0, "server would disconnect (DISC_MSGERR) on " + N.name(type));
                    for (int i = 0; i < size - 1; i++) sb.append(' ').append(p.getInt());
                }
            }
            assertFalse(p.overread(), "overread in " + N.name(type));
            out.add(sb.toString());
        }
        return out;
    }

    @Test
    void allWritersMatchServerParser() {
        SauerClient c = new SauerClient(new SauerListener() {});
        SauerBuf s = new SauerBuf();
        s.putInt(N.SERVINFO).putInt(5).putInt(260).putInt(1).putInt(0).putString("").putString("");
        s.putInt(N.WELCOME);
        c.parseMessages(-1, SauerBuf.wrap(s.toByteArray()), 1);
        assertEquals(SauerClient.Status.PLAYING, c.status());

        assertTrue(c.say("hello world"));
        c.sayTeam("go");
        c.trySpawn();
        c.spawn(3, Game.GUN_PISTOL);
        c.gunSelect(Game.GUN_RIFLE);
        c.shoot(1000, Game.GUN_SG, 1, 2, 3, 4.5f, 5, -6, List.of(new Hit(2, 7, 10.5f, 3, 0.6f, -0.8f, 0f), new Hit(3, 1, 1f, 1, 0, 0, 1)));
        c.shoot(1001, Game.GUN_RL, 1, 2, 3, 4, 5, 6, List.of());
        c.explode(1500, Game.GUN_RL, 1001, List.of(new Hit(5, 2, 3f, 1, 0, 0, 0)));
        c.suicide();
        c.itemPickup(42);
        c.clientPing(25);
        c.mapCrc("venice", 0x760826a5);
        c.itemList(List.of(new MapDataProvider.MapItem(1, Game.I_SHELLS), new MapDataProvider.MapItem(9, Game.I_QUAD)));
        c.taunt();
        c.sound(3);
        c.switchName("new name");
        c.switchTeam("evil");
        c.switchModel(2);
        c.spectator(5, true);
        c.setMaster(5, 1, "");
        c.masterMode(Game.MM_LOCKED);
        c.mapVote("complex", 11);
        c.kick(2, "bye");
        c.setTeam(2, "good");
        c.clearBans();
        c.forceIntermission();
        c.pauseGame(true);
        c.gameSpeed(50);
        c.editMode(false);
        c.checkMaps();
        c.servCmd("stats");
        c.takeFlag(1, 7);
        c.tryDropFlag();
        c.takeToken(12);
        c.depositTokens(1);
        c.repAmmo();
        c.authTry("", "me");
        c.addBot(80);
        c.delBot();
        c.recordDemo(1);
        c.stopDemo();
        c.listDemos();
        c.getDemo(1, 2);
        c.getMap();
        c.ping(1234);

        List<String> parsed = serverParse(c.takeQueuedMessages());
        assertEquals(List.of(
                "N_TEXT hello world", "N_SAYTEAM go", "N_TRYSPAWN", "N_SPAWN 3 6", "N_GUNSELECT 4",
                "N_SHOOT id=1000 gun=1 16 32 48 72 80 -96 hits=2 2 7 168 3 60 -80 0 3 1 16 1 0 0 100",
                "N_SHOOT id=1001 gun=3 16 32 48 64 80 96 hits=0",
                "N_EXPLODE t=1500 gun=3 id=1001 hits=1 5 2 48 1 0 0 0",
                "N_SUICIDE", "N_ITEMPICKUP 42", "N_CLIENTPING 25", "N_MAPCRC venice " + 0x760826a5,
                "N_ITEMLIST 1:8 9:18", "N_TAUNT", "N_SOUND 3", "N_SWITCHNAME newname", "N_SWITCHTEAM evil",
                "N_SWITCHMODEL 2", "N_SPECTATOR 5 1", "N_SETMASTER 5 1 ''", "N_MASTERMODE 2", "N_MAPVOTE complex 11",
                "N_KICK 2 bye", "N_SETTEAM 2 good", "N_CLEARBANS", "N_FORCEINTERMISSION", "N_PAUSEGAME 1",
                "N_GAMESPEED 50", "N_EDITMODE 0", "N_CHECKMAPS", "N_SERVCMD stats", "N_TAKEFLAG 1 7",
                "N_TRYDROPFLAG", "N_TAKETOKEN 12", "N_DEPOSITTOKENS 1", "N_REPAMMO", "N_AUTHTRY  me",
                "N_ADDBOT 80", "N_DELBOT", "N_RECORDDEMO 1", "N_STOPDEMO", "N_LISTDEMOS", "N_GETDEMO 1 2",
                "N_GETMAP", "N_PING 1234"), parsed);
    }

    @Test
    void messagesAreDroppedBeforeWelcome() {
        SauerClient c = new SauerClient(new SauerListener() {});
        assertFalse(c.say("x"));
        assertEquals(0, c.takeQueuedMessages().length);
    }
}
