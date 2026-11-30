package dev.viasauerbraten.bridge.game;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.minestom.server.MinecraftServer;
import net.minestom.server.entity.GameMode;
import net.minestom.server.entity.Player;
import net.minestom.server.network.packet.server.play.PlayerInfoRemovePacket;
import net.minestom.server.network.packet.server.play.PlayerInfoUpdatePacket;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Tab list laid out like the Sauerbraten scoreboard (scoreboard.cpp): in team modes one column per team
 * (team name + score on top, players sorted by frags below), spectators in their own column; in FFA one
 * list. Built from fake, per-viewer tab entries; the real Minecraft players are unlisted (they appear as
 * their Sauerbraten selves instead).
 *
 * <p>The vanilla tab list fills columns of 20 top-to-bottom, ordered by listOrder (higher first), so each
 * group is padded to 20 rows to start a new column.
 */
final class TabBoard {
    static final int COLUMN = 20;

    /** One player line. */
    record Line(int cn, String name, TextColor nameColor, boolean self, boolean dead, int frags, int flags,
                int deaths, int ping, boolean showFlags) {}

    /** One column (team, all players, or spectators). */
    record Group(Component header, List<Line> lines) {}

    private final Player player;
    /** slot index → last sent display (so we only send changes). */
    private final Map<Integer, Component> sent = new HashMap<>();
    private final Map<Integer, Integer> sentPing = new HashMap<>();
    private final Set<UUID> unlisted = new HashSet<>();
    private int slotCount;

    TabBoard(Player player) { this.player = player; }

    private static UUID slotUuid(int slot) {
        return UUID.nameUUIDFromBytes(("viasauerbraten-tab-" + slot).getBytes(StandardCharsets.UTF_8));
    }

    /** Re-renders the tab list. Call on the Minestom thread (about once per second is plenty). */
    void update(List<Group> groups) {
        unlistRealPlayers();

        List<Component> rows = new ArrayList<>();
        List<Integer> pings = new ArrayList<>();
        for (List<Object[]> col : layout(groups)) {
            for (Object[] cell : col) { rows.add((Component) cell[0]); pings.add((Integer) cell[1]); }
            // Every column is padded to exactly 20 rows (also the last one): vanilla picks
            // cols = ceil(n / 20) and rows = ceil(n / cols), so n = 20 * columns keeps the layout.
            for (int i = col.size(); i < COLUMN; i++) { rows.add(Component.empty()); pings.add(-1); }
        }

        List<PlayerInfoUpdatePacket.Entry> added = new ArrayList<>();
        List<PlayerInfoUpdatePacket.Entry> changed = new ArrayList<>();
        for (int i = 0; i < rows.size(); i++) {
            Component c = rows.get(i);
            int ping = Math.max(0, pings.get(i));
            PlayerInfoUpdatePacket.Entry e = new PlayerInfoUpdatePacket.Entry(slotUuid(i), String.format("~tab%03d", i),
                    List.of(), true, ping, GameMode.ADVENTURE, c, null, rows.size() - i, false);
            if (i >= slotCount) added.add(e);
            else if (!Objects.equals(sent.get(i), c) || !Objects.equals(sentPing.get(i), ping)) changed.add(e);
            sent.put(i, c);
            sentPing.put(i, ping);
        }
        if (!added.isEmpty()) {
            player.sendPacket(new PlayerInfoUpdatePacket(EnumSet.of(PlayerInfoUpdatePacket.Action.ADD_PLAYER,
                    PlayerInfoUpdatePacket.Action.UPDATE_LISTED, PlayerInfoUpdatePacket.Action.UPDATE_LATENCY,
                    PlayerInfoUpdatePacket.Action.UPDATE_GAME_MODE, PlayerInfoUpdatePacket.Action.UPDATE_DISPLAY_NAME,
                    PlayerInfoUpdatePacket.Action.UPDATE_LIST_ORDER), added));
        }
        if (!changed.isEmpty()) {
            player.sendPacket(new PlayerInfoUpdatePacket(EnumSet.of(PlayerInfoUpdatePacket.Action.UPDATE_LATENCY,
                    PlayerInfoUpdatePacket.Action.UPDATE_DISPLAY_NAME, PlayerInfoUpdatePacket.Action.UPDATE_LIST_ORDER), changed));
        }
        if (rows.size() < slotCount) {
            List<UUID> gone = new ArrayList<>();
            for (int i = rows.size(); i < slotCount; i++) { gone.add(slotUuid(i)); sent.remove(i); sentPing.remove(i); }
            player.sendPacket(new PlayerInfoRemovePacket(gone));
        }
        slotCount = rows.size();
    }

    /** Vanilla renders at most 80 tab entries → at most 4 columns of 20. */
    static final int MAX_COLUMNS = 4;

    /**
     * Distributes the groups over at most 4 columns. One group per column while that fits; otherwise
     * consecutive groups share a column (blank separator row), and if even that overflows, the biggest
     * groups lose their bottom rows.
     */
    static List<List<Object[]>> layout(List<Group> groups) {
        List<List<Object[]>> blocks = new ArrayList<>();
        for (Group g : groups) {
            List<Object[]> b = new ArrayList<>();
            b.add(new Object[]{g.header(), -1});
            for (Line l : g.lines()) b.add(new Object[]{render(l), l.ping()});
            blocks.add(b);
        }
        // one group per column; while there are more than 4 columns, merge the adjacent pair with the
        // fewest rows (blank separator between them); if no pair fits into 20 rows, trim the biggest group
        List<List<Object[]>> cols = new ArrayList<>();
        for (List<Object[]> b : blocks) cols.add(new ArrayList<>(b.size() > COLUMN ? b.subList(0, COLUMN) : b));
        while (cols.size() > MAX_COLUMNS) {
            int best = -1, bestSize = Integer.MAX_VALUE;
            for (int i = 0; i + 1 < cols.size(); i++) {
                int size = cols.get(i).size() + 1 + cols.get(i + 1).size();
                if (size <= COLUMN && size < bestSize) { best = i; bestSize = size; }
            }
            if (best >= 0) {
                List<Object[]> merged = cols.get(best);
                merged.add(new Object[]{Component.empty(), -1});
                merged.addAll(cols.remove(best + 1));
                continue;
            }
            List<Object[]> biggest = cols.get(0);
            for (List<Object[]> c : cols) if (c.size() > biggest.size()) biggest = c;
            if (biggest.size() <= 1) return new ArrayList<>(cols.subList(0, MAX_COLUMNS));
            biggest.remove(biggest.size() - 1);
        }
        return cols;
    }

    /** Real MC players (including this one) are hidden from the list; they show up as sauer entries. */
    private void unlistRealPlayers() {
        List<PlayerInfoUpdatePacket.Entry> hide = new ArrayList<>();
        for (Player p : MinecraftServer.getConnectionManager().getOnlinePlayers()) {
            if (unlisted.add(p.getUuid())) {
                hide.add(new PlayerInfoUpdatePacket.Entry(p.getUuid(), p.getUsername(), List.of(), false, 0,
                        GameMode.ADVENTURE, null, null, 0, false));
            }
        }
        if (!hide.isEmpty()) player.sendPacket(new PlayerInfoUpdatePacket(PlayerInfoUpdatePacket.Action.UPDATE_LISTED, hide));
        unlisted.removeIf(id -> MinecraftServer.getConnectionManager().getOnlinePlayerByUuid(id) == null);
    }

    private static Component render(Line l) {
        TextComponent.Builder b = Component.text();
        Component name = Component.text(l.name(), l.dead() ? NamedTextColor.DARK_GRAY : l.nameColor());
        if (l.self()) name = name.decorate(TextDecoration.BOLD);
        b.append(name);
        b.append(Component.text("  " + l.frags(), NamedTextColor.WHITE));
        if (l.showFlags()) b.append(Component.text(" ⚑" + l.flags(), NamedTextColor.GOLD));
        b.append(Component.text(" ☠" + l.deaths(), NamedTextColor.GRAY));
        b.append(Component.text("  " + l.ping() + "ms", NamedTextColor.DARK_GRAY));
        return b.build();
    }

    /** Removes all fake entries (on close). */
    void clear() {
        if (slotCount > 0) {
            List<UUID> gone = new ArrayList<>();
            for (int i = 0; i < slotCount; i++) gone.add(slotUuid(i));
            player.sendPacket(new PlayerInfoRemovePacket(gone));
        }
        slotCount = 0;
        sent.clear();
        sentPing.clear();
    }
}
