package dev.viasauerbraten.bridge.game;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.format.TextColor;

import java.util.ArrayDeque;
import java.util.Deque;

/** Sauerbraten "\f" colour codes (engine/rendertext.cpp text_color) → Adventure components. */
public final class SauerText {
    private SauerText() {}

    // rendertext.cpp: 0 green, 1 blue, 2 yellow, 3 red, 4 gray, 5 magenta, 6 orange, 7 white, 8 dark blue? (2020: "\f8" = light blue-ish), 9 dark gray
    public static final TextColor GREEN = TextColor.color(0x40FF80), BLUE = TextColor.color(0x60A0FF),
            YELLOW = TextColor.color(0xFFC040), RED = TextColor.color(0xFF4040), GRAY = TextColor.color(0x808080),
            MAGENTA = TextColor.color(0xC040C0), ORANGE = TextColor.color(0xFF8000), WHITE = TextColor.color(0xFFFFFF),
            COLOR8 = TextColor.color(0x50CFE5), COLOR9 = TextColor.color(0x9A9A9A);

    public static TextColor color(char c) {
        return switch (c) {
            case '0' -> GREEN;
            case '1' -> BLUE;
            case '2' -> YELLOW;
            case '3' -> RED;
            case '4' -> GRAY;
            case '5' -> MAGENTA;
            case '6' -> ORANGE;
            case '7' -> WHITE;
            case '8' -> COLOR8;
            case '9' -> COLOR9;
            default -> null;
        };
    }

    /** Converts a string with \f codes; {@code base} is the initial colour. Supports \fs (save) / \fr (restore). */
    public static Component toComponent(String s, TextColor base) {
        TextComponent.Builder out = Component.text();
        StringBuilder run = new StringBuilder();
        TextColor cur = base;
        Deque<TextColor> stack = new ArrayDeque<>();
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch == '\f' && i + 1 < s.length()) {
                char code = s.charAt(++i);
                TextColor next = cur;
                if (code == 's') { stack.push(cur); continue; }
                if (code == 'r') next = stack.isEmpty() ? base : stack.pop();
                else {
                    TextColor c = color(code);
                    if (c == null) continue; // unknown / icon codes are dropped
                    next = c;
                }
                if (!next.equals(cur)) {
                    flush(out, run, cur);
                    cur = next;
                }
                continue;
            }
            if (ch == '\f') continue;
            run.append(ch);
        }
        flush(out, run, cur);
        return out.build();
    }

    public static Component toComponent(String s) { return toComponent(s, WHITE); }

    private static void flush(TextComponent.Builder out, StringBuilder run, TextColor c) {
        if (run.isEmpty()) return;
        out.append(Component.text(run.toString(), c));
        run.setLength(0);
    }

    /** Plain text without colour codes. */
    public static String strip(String s) { return s.replaceAll("\f.", "").replace("\f", ""); }
}
