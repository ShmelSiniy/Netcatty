package io.github.shmelsiniy.netcatty.android;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;

final class Appearance {
    static final String SYSTEM = "system";
    static final String LIGHT = "light";
    static final String DARK = "dark";

    String mode;
    String lightTheme;
    String darkTheme;
    String accent;

    static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences(Lang.PREFS, Context.MODE_PRIVATE);
    }

    static Appearance read(Context context) {
        SharedPreferences saved = preferences(context);
        Appearance appearance = new Appearance();
        appearance.mode = saved.getString("mode", saved.getBoolean("dark", false) ? DARK : LIGHT);
        appearance.lightTheme = saved.getString("lightTheme", ThemePalette.DEFAULT_ID);
        appearance.darkTheme = saved.getString("darkTheme", ThemePalette.DEFAULT_ID);
        appearance.accent = saved.getString("accent", "");
        return appearance;
    }

    void write(Context context) {
        preferences(context).edit().putString("mode", mode).putString("lightTheme", lightTheme)
                .putString("darkTheme", darkTheme).putString("accent", accent).apply();
    }

    static boolean night(Configuration configuration) {
        return (configuration.uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
    }

    ThemePalette palette(boolean systemDark) {
        boolean dark = DARK.equals(mode) || SYSTEM.equals(mode) && systemDark;
        return ThemePalette.of(dark, dark ? darkTheme : lightTheme, accent);
    }

    static String terminalTheme(Context context) {
        return preferences(context).getString("terminalTheme", "");
    }

    static final int FONT_MIN = 8;
    static final int FONT_MAX = 32;
    static final int FONT_DEFAULT = 11;

    static int terminalFontSize(Context context) {
        return clampFontSize(preferences(context).getInt("terminalFontSize", FONT_DEFAULT));
    }

    static void setTerminalFontSize(Context context, int size) {
        preferences(context).edit().putInt("terminalFontSize", clampFontSize(size)).apply();
    }

    static int clampFontSize(int size) {
        return Math.max(FONT_MIN, Math.min(FONT_MAX, size));
    }

    static void setTerminalTheme(Context context, String id) {
        preferences(context).edit().putString("terminalTheme", id).apply();
    }
}
