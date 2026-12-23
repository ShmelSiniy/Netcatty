package io.github.shmelsiniy.netcatty.android;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONObject;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Arrays;

import javax.crypto.SecretKey;

final class HostSecretStore {
    private static final String ALIAS = "netcatty.host-secrets.v1";
    private final SharedPreferences records;
    private final SealedRecords sealed;

    HostSecretStore(Context context) {
        records = context.getSharedPreferences(ALIAS, Context.MODE_PRIVATE);
        sealed = new SealedRecords(ALIAS, records);
    }

    String find(String name, String keyId) {
        if (!contains(name)) return null;
        byte[] payload = null;
        try {
            payload = sealed.open(sealed.master(false), name);
            JSONObject record = new JSONObject(new String(payload, StandardCharsets.UTF_8));
            if (!record.getString("keyId").equals(keyId == null ? "" : keyId)) return null;
            return record.getString("secret");
        } catch (Exception unreadable) {
            return null;
        } finally {
            if (payload != null) Arrays.fill(payload, (byte) 0);
        }
    }

    boolean contains(String name) {
        return records.contains(name);
    }

    void save(String name, String keyId, String secret) throws Exception {
        byte[] payload = new JSONObject().put("keyId", keyId == null ? "" : keyId)
                .put("secret", secret).toString().getBytes(StandardCharsets.UTF_8);
        try {
            SecretKey key = sealed.master(true);
            if (!records.edit().putString(name, sealed.seal(key, name, payload)).commit()) throw new IOException();
        } finally {
            Arrays.fill(payload, (byte) 0);
        }
    }

    void remove(String name) {
        records.edit().remove(name).commit();
    }
}
