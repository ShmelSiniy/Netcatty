package io.github.shmelsiniy.netcatty.android;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

final class TerminalKeys {
    enum Kind { MODIFIER, KEY, TEXT, RAW }

    static final class Key {
        final String id;
        final String label;
        final String description;
        final Kind kind;
        final String value;
        final int span;
        final boolean repeat;

        private Key(String id, String label, String description, Kind kind, String value,
                    int span, boolean repeat) {
            this.id = id;
            this.label = label;
            this.description = description;
            this.kind = kind;
            this.value = value;
            this.span = span;
            this.repeat = repeat;
        }
    }

    static final List<Key> ALL;
    static final List<List<Key>> LEFT;
    static final List<List<Key>> RIGHT;
    static final List<String> DEFAULT_IDS = Collections.unmodifiableList(Arrays.asList(
            "ctrl", "esc", "minus", "slash", "left", "up", "down", "right", "alt", "tab", "enter",
            "ctrl_c", "ctrl_d", "ctrl_l", "ctrl_z"));

    static {
        List<Key> keys = new ArrayList<>();
        keys.add(new Key("ctrl", "ctrl", Tr.n("Control"), Kind.MODIFIER, "ctrl", 1, false));
        keys.add(named("esc", "esc", Tr.n("Escape"), "escape"));
        keys.add(text("minus", "-", Tr.n("Minus")));
        keys.add(text("slash", "/", Tr.n("Slash")));
        keys.add(repeating("left", "\u2190", Tr.n("Left arrow"), "left"));
        keys.add(repeating("up", "\u2191", Tr.n("Up arrow"), "up"));
        keys.add(repeating("down", "\u2193", Tr.n("Down arrow"), "down"));
        keys.add(repeating("right", "\u2192", Tr.n("Right arrow"), "right"));
        keys.add(new Key("alt", "alt", Tr.n("Alt"), Kind.MODIFIER, "alt", 1, false));
        keys.add(named("tab", "tab", Tr.n("Tab"), "tab"));
        keys.add(new Key("enter", "enter", Tr.n("Enter"), Kind.KEY, "enter", 2, false));
        keys.add(new Key("shift_tab", "shift+tab", Tr.n("Shift Tab"), Kind.KEY, "shift+tab", 2, false));
        keys.add(named("insert", "ins", Tr.n("Insert"), "insert"));
        keys.add(repeating("delete", "del", Tr.n("Delete"), "delete"));
        keys.add(named("home", "home", Tr.n("Home"), "home"));
        keys.add(repeating("pageup", "pgUp", Tr.n("Page up"), "pageup"));
        keys.add(repeating("pagedown", "pgDn", Tr.n("Page down"), "pagedown"));
        keys.add(named("end", "end", Tr.n("End"), "end"));
        keys.add(text("pipe", "|", Tr.n("Vertical bar")));
        keys.add(text("backslash", "\\", Tr.n("Backslash")));
        keys.add(text("question", "?", Tr.n("Question mark")));
        keys.add(text("underscore", "_", Tr.n("Underscore")));
        keys.add(text("dquote", "\"", Tr.n("Double quote")));
        keys.add(text("colon", ":", Tr.n("Colon")));
        keys.add(text("semicolon", ";", Tr.n("Semicolon")));
        keys.add(text("bang", "!", Tr.n("Exclamation mark")));
        keys.add(text("tilde", "~", Tr.n("Tilde")));
        keys.add(text("at", "@", Tr.n("At sign")));
        keys.add(text("dollar", "$", Tr.n("Dollar sign")));
        keys.add(text("asterisk", "*", Tr.n("Asterisk")));
        keys.add(text("caret", "^", Tr.n("Caret")));
        keys.add(text("percent", "%", Tr.n("Percent")));
        keys.add(text("equals", "=", Tr.n("Equals")));
        keys.add(text("backtick", "`", Tr.n("Backtick")));
        keys.add(text("less", "<", Tr.n("Less than")));
        keys.add(text("greater", ">", Tr.n("Greater than")));
        keys.add(text("lparen", "(", Tr.n("Left parenthesis")));
        keys.add(text("rparen", ")", Tr.n("Right parenthesis")));
        keys.add(text("lbrace", "{", Tr.n("Left brace")));
        keys.add(text("rbrace", "}", Tr.n("Right brace")));
        keys.add(text("lbracket", "[", Tr.n("Left bracket")));
        keys.add(text("rbracket", "]", Tr.n("Right bracket")));
        keys.add(text("squote", "'", Tr.n("Single quote")));
        keys.add(text("amp", "&", Tr.n("Ampersand")));
        keys.add(text("hash", "#", Tr.n("Number sign")));
        keys.add(text("plus", "+", Tr.n("Plus")));
        for (char letter : "ABCDEGKLNOPQRSUWXZ".toCharArray()) {
            keys.add(control("ctrl_" + Character.toLowerCase(letter), "^" + letter, "Control " + letter,
                    String.valueOf((char) (letter - 64))));
        }
        keys.add(control("ctrl_underscore", "^_", Tr.n("Control underscore"), "\u001f"));
        keys.add(control("ctrl_xx", "^XX", Tr.n("Control X twice"), "\u0018\u0018"));
        keys.add(chord("tmux_split_h", "ctrl+B, %", Tr.n("Control B then percent"), "\u0002%"));
        keys.add(chord("tmux_split_v", "ctrl+B, \"", Tr.n("Control B then double quote"), "\u0002\""));
        keys.add(chord("tmux_next_pane", "ctrl+B, O", Tr.n("Control B then O"), "\u0002o"));
        keys.add(chord("tmux_kill_pane", "ctrl+B, X", Tr.n("Control B then X"), "\u0002x"));
        for (int number = 1; number <= 12; number++) {
            keys.add(named("f" + number, "F" + number, "F" + number, "f" + number));
        }
        ALL = Collections.unmodifiableList(keys);

        LEFT = rows(
                "ctrl esc minus slash",
                "tmux_split_h tmux_split_v",
                "alt tab insert delete",
                "shift_tab enter",
                "dquote colon semicolon bang",
                "caret percent equals backtick",
                "lbrace rbrace lbracket rbracket",
                "f1 f2 f3 f4",
                "f9 f10 f11 f12",
                "ctrl_c ctrl_l ctrl_s ctrl_z",
                "ctrl_a ctrl_e ctrl_k ctrl_u");
        RIGHT = rows(
                "left up down right",
                "tmux_next_pane tmux_kill_pane",
                "home pageup pagedown end",
                "pipe backslash question underscore",
                "tilde at dollar asterisk",
                "less greater lparen rparen",
                "squote amp hash plus",
                "f5 f6 f7 f8",
                "ctrl_underscore ctrl_w ctrl_r ctrl_xx",
                "ctrl_x ctrl_g ctrl_n ctrl_p",
                "ctrl_d ctrl_q ctrl_b ctrl_o");
    }

    private TerminalKeys() {}

    static Key find(String id) {
        for (Key key : ALL) if (key.id.equals(id)) return key;
        throw new IllegalArgumentException(id);
    }

    private static List<List<Key>> rows(String... layout) {
        List<List<Key>> rows = new ArrayList<>();
        for (String line : layout) {
            List<Key> row = new ArrayList<>();
            for (String id : line.split(" ")) {
                row.add(find(id));
            }
            rows.add(Collections.unmodifiableList(row));
        }
        return Collections.unmodifiableList(rows);
    }

    private static Key named(String id, String label, String description, String name) {
        return new Key(id, label, description, Kind.KEY, name, 1, false);
    }

    private static Key repeating(String id, String label, String description, String name) {
        return new Key(id, label, description, Kind.KEY, name, 1, true);
    }

    private static Key text(String id, String symbol, String description) {
        return new Key(id, symbol, description, Kind.TEXT, symbol, 1, false);
    }

    private static Key control(String id, String label, String description, String bytes) {
        return new Key(id, label, description, Kind.RAW, bytes, 1, false);
    }

    private static Key chord(String id, String label, String description, String bytes) {
        return new Key(id, label, description, Kind.RAW, bytes, 2, false);
    }
}
