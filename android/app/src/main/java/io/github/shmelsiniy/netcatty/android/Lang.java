package io.github.shmelsiniy.netcatty.android;

import android.content.Context;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

final class Lang {
    static final String PREFS = "appearance";
    static final String KEY = "language";
    static final String ENGLISH = "en";
    static final String RUSSIAN = "ru";
    static final String CHINESE = "zh-CN";
    static final String[] LANGUAGES = {ENGLISH, RUSSIAN, CHINESE};

    private Lang() {}

    static String supported(String language) {
        for (String known : LANGUAGES) {
            if (known.equals(language)) return known;
        }
        return ENGLISH;
    }

    static String label(String language) {
        if (RUSSIAN.equals(language)) return "\uD83C\uDDF7\uD83C\uDDFA \u0420\u0443\u0441\u0441\u043a\u0438\u0439";
        if (CHINESE.equals(language)) return "\uD83C\uDDE8\uD83C\uDDF3 \u7b80\u4f53\u4e2d\u6587";
        return "\uD83C\uDDEC\uD83C\uDDE7 English";
    }

    static String current(Context context) {
        return supported(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, ENGLISH));
    }

    static void init(Context context) {
        String language = current(context);
        if (ENGLISH.equals(language)) {
            Tr.use(null);
            return;
        }
        try (InputStream input = context.getAssets().open("i18n/" + language + ".json")) {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int count;
            while ((count = input.read(buffer)) != -1) bytes.write(buffer, 0, count);
            JSONObject json = new JSONObject(bytes.toString("UTF-8"));
            Map<String, String> table = new HashMap<>();
            for (Iterator<String> keys = json.keys(); keys.hasNext(); ) {
                String key = keys.next();
                table.put(key, json.optString(key));
            }
            Tr.use(table);
        } catch (Exception unreadable) {
            Tr.use(null);
        }
    }
}
