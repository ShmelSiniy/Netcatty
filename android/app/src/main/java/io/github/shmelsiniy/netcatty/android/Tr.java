package io.github.shmelsiniy.netcatty.android;

import java.util.Collections;
import java.util.Locale;
import java.util.Map;

final class Tr {
    private static volatile Map<String, String> table = Collections.emptyMap();

    private Tr() {}

    static void use(Map<String, String> next) {
        table = next == null ? Collections.<String, String>emptyMap() : next;
    }

    static String n(String english) {
        return english;
    }

    static String t(String english) {
        if (english == null) return null;
        String value = table.get(english);
        return value == null || value.isEmpty() ? english : value;
    }

    static String f(String english, Object... args) {
        try {
            return String.format(Locale.ROOT, t(english), args);
        } catch (java.util.IllegalFormatException broken) {
            return String.format(Locale.ROOT, english, args);
        }
    }
}
