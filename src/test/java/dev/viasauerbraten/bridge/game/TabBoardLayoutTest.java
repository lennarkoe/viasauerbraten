package dev.viasauerbraten.bridge.game;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TabBoardLayoutTest {
    private static TabBoard.Group group(String name, int players) {
        List<TabBoard.Line> l = new ArrayList<>();
        for (int i = 0; i < players; i++)
            l.add(new TabBoard.Line(i, name + i, NamedTextColor.WHITE, false, false, i, 0, 0, 20, false));
        return new TabBoard.Group(Component.text(name), l);
    }

    /** Mirrors PlayerTabOverlay: max 80 entries; cols grow while rows > 20; rows = ceil(n / cols). */
    private static int[] vanilla(int n) {
        n = Math.min(n, 80);
        int rows = n, cols = 1;
        while (rows > 20) { cols++; rows = (n + cols - 1) / cols; }
        return new int[]{cols, rows};
    }

    private static void check(List<TabBoard.Group> groups, int expectCols) {
        List<List<Object[]>> cols = TabBoard.layout(groups);
        assertEquals(expectCols, cols.size());
        for (List<Object[]> c : cols) assertTrue(c.size() <= 20);
        int[] v = vanilla(cols.size() * 20);
        assertEquals(cols.size(), v[0], "vanilla column count");
        assertEquals(20, v[1], "vanilla rows per column");
    }

    @Test void threeGroups() { check(List.of(group("good", 3), group("evil", 3), group("spec", 1)), 3); }
    @Test void fourGroups() { check(List.of(group("a", 2), group("b", 2), group("c", 2), group("spec", 1)), 4); }
    @Test void fiveGroupsShareColumns() { check(List.of(group("a", 2), group("b", 2), group("c", 2), group("d", 2), group("spec", 1)), 4); }
    @Test void manyBigGroupsAreTrimmed() {
        List<TabBoard.Group> g = new ArrayList<>();
        for (int i = 0; i < 7; i++) g.add(group("t" + i, 15));
        check(g, 4);
    }
    @Test void singleGroup() { check(List.of(group("frags", 8)), 1); }
}
