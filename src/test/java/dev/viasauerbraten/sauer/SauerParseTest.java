package dev.viasauerbraten.sauer;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Feeds packets built exactly like server.cpp writes them into the SauerClient parser and checks that
 * every message is consumed (no desync) and decoded correctly.
 */
class SauerParseTest {

    static final class Rec implements SauerListener {
        final List<String> log = new ArrayList<>();
        @Override public void connected(int cn, int prot, int sid, boolean pwd, String desc, String auth) { log.add("servinfo " + cn + " " + prot + " " + desc); }
        @Override public void welcome() { log.add("welcome"); }
        @Override public void mapChange(String map, int mode, boolean items) { log.add("map " + map + " " + mode + " " + items); }
        @Override public void timeUp(int s) { log.add("timeup " + s); }
        @Override public void itemList(int[] idx, int[] types) { log.add("items " + idx.length); }
        @Override public void currentMaster(int mm, int[] cns, int[] privs) { log.add("master " + mm + " " + cns.length); }
        @Override public void teamInfo(Map<String, Integer> t) { log.add("teaminfo " + t); }
        @Override public void setTeam(int cn, String team, int reason) { log.add("setteam " + cn + " " + team + " " + reason); }
        @Override public void spawnState(int cn, PlayerState s) { log.add("spawnstate " + cn + " ls" + s.lifeSequence() + " gun" + s.gunSelect() + " pistol" + s.ammo()[Game.GUN_PISTOL]); }
        @Override public void resume(int cn, int st, int f, int fl, int d, int q, PlayerState s) { log.add("resume " + cn + " st" + st + " frags" + f + " ls" + s.lifeSequence()); }
        @Override public void initClient(int cn, String name, String team, int model, boolean isNew) { log.add("init " + cn + " " + name + " " + team + " " + model + " " + isNew); }
        @Override public void initAi(int cn, int owner, int type, int skill, int model, String name, String team) { log.add("ai " + cn + " " + name); }
        @Override public void initFlags(int[] scores, List<FlagState> flags) { log.add("flags " + scores[0] + ":" + scores[1] + " n" + flags.size() + " " + flags.get(1).dropped()); }
        @Override public void text(int cn, String text) { log.add("text " + cn + " " + text); }
        @Override public void spawn(int cn, PlayerState s) { log.add("spawn " + cn + " ls" + s.lifeSequence()); }
        @Override public void gunSelect(int cn, int gun) { log.add("gun " + cn + " " + gun); }
        @Override public void shotFx(int cn, int gun, int id, float fx, float fy, float fz, float tx, float ty, float tz) { log.add("shot " + cn + " " + gun + " " + id + " " + fx + " " + tz); }
        @Override public void damage(int t, int a, int d, int ar, int h) { log.add("damage " + t + " " + a + " " + d + " " + h); }
        @Override public void died(int v, int a, int f, int tf) { log.add("died " + v + " " + a + " " + f); }
        @Override public void servMsg(String text) { log.add("servmsg " + text); }
        @Override public void position(PlayerPosition p) { log.add("pos " + p.clientNum() + " " + p.x()); }
        @Override public void editMessage(int cn, int type) { log.add("edit " + N.name(type)); }
        @Override public void dropTokens(int cn, float x, float y, float z, int[] ids, int[] teams, int[] yaws) { log.add("droptokens " + ids.length); }
        @Override public void unknownMessage(int ch, int type, int cn) { log.add("UNKNOWN " + type); }
    }

    private static void putState(SauerBuf p, int ls, int health, int gun) {
        p.putInt(ls).putInt(health).putInt(100).putInt(25).putInt(Game.A_BLUE).putInt(gun);
        for (int i = 0; i < 6; i++) p.putInt(i == 5 ? 40 : (i == 4 ? 1 : 0));
    }

    @Test
    void welcomeSequenceIsFullyConsumed() {
        Rec rec = new Rec();
        SauerClient c = new SauerClient(rec);

        // N_SERVINFO (sendservinfo "ri5ss")
        SauerBuf s = new SauerBuf();
        s.putInt(N.SERVINFO).putInt(3).putInt(260).putInt(0x123456).putInt(0).putString("\f1Test Server").putString("");
        // parse without an ENet connection: sendIntro needs enet -> call only the state part via a fresh packet below
        // (we skip SERVINFO here because it triggers sending) and set clientNum through reflection-free path:
        // build the welcome packet (server.cpp welcomepacket)
        SauerBuf p = new SauerBuf();
        p.putInt(N.WELCOME);
        p.putInt(N.MAPCHANGE).putString("venice").putInt(0).putInt(0);
        p.putInt(N.TIMEUP).putInt(512);
        p.putInt(N.ITEMLIST).putInt(10).putInt(Game.I_SHELLS).putInt(11).putInt(Game.I_HEALTH).putInt(-1);
        p.putInt(N.CURRENTMASTER).putInt(Game.MM_VETO).putInt(1).putInt(Game.PRIV_ADMIN).putInt(-1);
        p.putInt(N.PAUSEGAME).putInt(1).putInt(-1);
        p.putInt(N.GAMESPEED).putInt(150).putInt(-1);
        p.putInt(N.TEAMINFO).putString("good").putInt(5).putString("evil").putInt(-2).putString("");
        p.putInt(N.SETTEAM).putInt(3).putString("good").putInt(-1);
        p.putInt(N.SPAWNSTATE).putInt(3);
        putState(p, 7, 100, Game.GUN_PISTOL);
        p.putInt(N.RESUME);
        p.putInt(1).putInt(Game.CS_ALIVE).putInt(12).putInt(0).putInt(3).putInt(0);
        putState(p, 4, 77, Game.GUN_CG);
        p.putInt(-1);
        p.putInt(N.INITCLIENT).putInt(1).putString("someone").putString("evil").putInt(2);
        p.putInt(N.INITAI).putInt(2).putInt(1).putInt(1).putInt(80).putInt(3).putString("bot").putString("good");
        // ctf initclient (ctf mode would be needed for hold semantics; non-hold layout here)
        p.putInt(N.INITFLAGS).putInt(1).putInt(2).putInt(2);
        p.putInt(1).putInt(0).putInt(-1).putInt(0).putInt(0);                       // flag 0 at base
        p.putInt(2).putInt(1).putInt(-1).putInt(0).putInt(1).putInt(160).putInt(320).putInt(480); // flag 1 dropped
        p.putInt(N.SERVMSG).putString("motd");

        c.parseMessages(-1, SauerBuf.wrap(s.toByteArray()), 1);
        assertEquals(3, c.clientNum());
        assertEquals(0x123456, c.sessionId());
        c.parseMessages(-1, SauerBuf.wrap(p.toByteArray()), 1);
        assertFalse(rec.log.stream().anyMatch(l -> l.startsWith("UNKNOWN")), rec.log.toString());
        assertEquals(List.of(
                "servinfo 3 260 \f1Test Server", "welcome", "map venice 0 false", "timeup 512", "items 2", "master 1 1",
                "teaminfo {good=5, evil=-2}", "setteam 3 good -1", "spawnstate 3 ls7 gun6 pistol40",
                "resume 1 st0 frags12 ls4", "init 1 someone evil 2 true", "ai 2 bot",
                "flags 1:2 n2 true", "servmsg motd"), rec.log);
        assertEquals("venice", c.mapName());
        assertTrue(c.paused());
        assertEquals(150, c.gameSpeedPercent());
        assertEquals(4, c.client(1).lifeSequence());
        assertTrue(c.client(2).isBot());
    }

    @Test
    void relayedClientMessagesAndPositions() {
        Rec rec = new Rec();
        SauerClient c = new SauerClient(rec);
        SauerBuf init = new SauerBuf();
        init.putInt(N.INITCLIENT).putInt(4).putString("bob").putString("good").putInt(0);
        c.parseMessages(-1, SauerBuf.wrap(init.toByteArray()), 1);

        // server.cpp addmessages: N_CLIENT, cn, uint len, messages
        SauerBuf inner = new SauerBuf();
        inner.putInt(N.SPAWN);
        putState(inner, 9, 100, Game.GUN_PISTOL);
        inner.putInt(N.GUNSELECT).putInt(Game.GUN_RL);
        inner.putInt(N.TEXT).putString("hi \f3there");
        inner.putInt(N.EDITT);
        for (int i = 0; i < 13; i++) inner.putInt(i);
        inner.putInt(5).putInt(1);
        inner.put(3); inner.put(0);    // 2 byte little endian extra length
        inner.put(9); inner.put(9); inner.put(9); // extra bytes
        SauerBuf outer = new SauerBuf();
        outer.putInt(N.CLIENT).putInt(4).putUInt(inner.length());
        outer.put(inner.toByteArray(), 0, inner.length());
        outer.putInt(N.SHOTFX).putInt(4).putInt(Game.GUN_RL).putInt(1234)
                .putInt(16 * 10).putInt(16 * 20).putInt(16 * 30).putInt(16 * 40).putInt(16 * 50).putInt(-16 * 60);
        outer.putInt(N.DAMAGE).putInt(0).putInt(4).putInt(50).putInt(0).putInt(50);
        outer.putInt(N.DROPTOKENS).putInt(4).putInt(1).putInt(2).putInt(3).putInt(7).putInt(1).putInt(90).putInt(-1);
        outer.putInt(N.DIED).putInt(0).putInt(4).putInt(3).putInt(0);
        c.parseMessages(-1, SauerBuf.wrap(outer.toByteArray()), 1);
        assertEquals(List.of("init 4 bob good 0 true", "spawn 4 ls9", "gun 4 3", "text 4 hi there",
                "edit N_EDITT", "shot 4 3 1234 10.0 -60.0", "damage 0 4 50 50", "droptokens 1", "died 0 4 3"), rec.log);

        // positions: life sequence 9 -> bit 1 matches, bit 0 is stale
        SauerBuf pos = new SauerBuf();
        PositionCodec.encode(pos, 4, new PlayerPosition(4, 100, 200, 300, 0, 0, 0, 0, 0, 0, 0, 0, 0, 4, 9, 0, 0, false));
        PositionCodec.encode(pos, 4, new PlayerPosition(4, 101, 200, 300, 0, 0, 0, 0, 0, 0, 0, 0, 0, 4, 8, 0, 0, false));
        PositionCodec.encode(pos, 9, new PlayerPosition(9, 102, 200, 300, 0, 0, 0, 0, 0, 0, 0, 0, 0, 4, 0, 0, 0, false));
        rec.log.clear();
        c.parsePositions(SauerBuf.wrap(pos.toByteArray()));
        assertEquals(List.of("pos 4 100.0"), rec.log);
        assertEquals(Game.CS_ALIVE, c.client(4).state());
    }

    @Test
    void unknownMessageDropsRestOfPacket() {
        Rec rec = new Rec();
        SauerClient c = new SauerClient(rec);
        SauerBuf p = new SauerBuf();
        p.putInt(N.SERVMSG).putString("a").putInt(200).putInt(N.SERVMSG).putString("b");
        c.parseMessages(-1, SauerBuf.wrap(p.toByteArray()), 1);
        assertEquals(List.of("servmsg a", "UNKNOWN 200"), rec.log);
    }

    @Test
    void filterText() {
        assertEquals("abc", SauerClient.filterText("a\f3b c", false, false, 15));
        assertEquals("a b c", SauerClient.filterText("a\tb c", true, true, 100));
        assertEquals("123456789012345", SauerClient.filterText("1234567890123456789", false, false, 15));
    }
}
