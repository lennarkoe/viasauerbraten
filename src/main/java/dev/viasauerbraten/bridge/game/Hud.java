package dev.viasauerbraten.bridge.game;

import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.minestom.server.entity.Player;
import net.minestom.server.scoreboard.Sidebar;

import java.util.ArrayList;
import java.util.List;

/** Per-player sidebar, boss bar (time left), tab header/footer and action bar. */
final class Hud {
    /** One sidebar row: left text and right-aligned number text. */
    record Row(Component text, Component right) {}

    private final Player player;
    private final Sidebar sidebar = new Sidebar(Component.text("Sauerbraten", NamedTextColor.GOLD, TextDecoration.BOLD));
    private final List<Row> shown = new ArrayList<>();
    private BossBar bossBar;
    private int maxSeconds;

    Hud(Player player) {
        this.player = player;
        sidebar.addViewer(player);
    }

    void title(Component c) { sidebar.setTitle(c); }

    void rows(List<Row> rows) {
        if (rows.size() > 15) rows = rows.subList(0, 15);
        int n = rows.size();
        // remove surplus
        for (int i = shown.size() - 1; i >= n; i--) { sidebar.removeLine("l" + i); shown.remove(i); }
        for (int i = 0; i < n; i++) {
            Row r = rows.get(i);
            Sidebar.NumberFormat nf = r.right() == null ? Sidebar.NumberFormat.blank() : Sidebar.NumberFormat.fixed(r.right());
            if (i >= shown.size()) {
                sidebar.createLine(new Sidebar.ScoreboardLine("l" + i, r.text(), n - i, nf));
                shown.add(r);
            } else if (!shown.get(i).equals(r)) {
                sidebar.updateLineContent("l" + i, r.text());
                sidebar.updateLineNumberFormat("l" + i, nf);
                shown.set(i, r);
            }
            sidebar.updateLineScore("l" + i, n - i);
        }
    }

    /** Remaining match time; secs &lt;= 0 hides the bar (intermission is shown as title). */
    void time(int secs, boolean intermission, String modeName) {
        if (secs > maxSeconds) maxSeconds = secs;
        if (bossBar == null) {
            bossBar = BossBar.bossBar(Component.empty(), 1f, BossBar.Color.YELLOW, BossBar.Overlay.PROGRESS);
            player.showBossBar(bossBar);
        }
        if (intermission) {
            bossBar.name(Component.text("Intermission - " + modeName, NamedTextColor.GOLD));
            bossBar.progress(0f);
            bossBar.color(BossBar.Color.PURPLE);
            return;
        }
        int s = Math.max(secs, 0);
        bossBar.name(Component.text(modeName + "  ", NamedTextColor.GRAY)
                .append(Component.text(String.format("%d:%02d", s / 60, s % 60), s <= 30 ? NamedTextColor.RED : NamedTextColor.WHITE))
                .append(Component.text(" left", NamedTextColor.GRAY)));
        bossBar.progress(maxSeconds > 0 ? Math.clamp(s / (float) maxSeconds, 0f, 1f) : 1f);
        bossBar.color(s <= 30 ? BossBar.Color.RED : BossBar.Color.YELLOW);
    }

    void resetTime() { maxSeconds = 0; }

    void tab(Component header, Component footer) { player.sendPlayerListHeaderAndFooter(header, footer); }

    void actionBar(Component c) { player.sendActionBar(c); }

    void close() {
        sidebar.removeViewer(player);
        if (bossBar != null) player.hideBossBar(bossBar);
    }

    static Component c(String s, TextColor col) { return Component.text(s, col); }
}
