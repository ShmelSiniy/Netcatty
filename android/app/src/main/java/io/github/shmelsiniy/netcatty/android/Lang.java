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

    private Lang() {}

    static String current(Context context) {
        return RUSSIAN.equals(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, ENGLISH))
                ? RUSSIAN : ENGLISH;
    }

    static void init(Context context) {
        if (!RUSSIAN.equals(current(context))) {
            Tr.use(null);
            return;
        }
        try (InputStream input = context.getAssets().open("i18n/ru.json")) {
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
