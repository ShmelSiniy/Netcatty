package io.github.shmelsiniy.netcatty.android;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import org.json.JSONArray;
import org.json.JSONObject;

final class DesktopVaultCheck {
    public static void main(String[] args) throws Exception {
        char[] password = "P\u00e4ss\ud83e\udd8a".toCharArray();
        String input = new String(System.in.readAllBytes(), StandardCharsets.UTF_8);
        JSONObject payload = DesktopVault.decrypt(input, password);
        JSONArray hosts = DesktopVault.profiles(payload);
        if (hosts.length() != 1 || hosts.getJSONObject(0).getInt("port") != 2200 ||
                hosts.toString().contains("hidden")) throw new AssertionError("Profile extraction");
        JSONObject settings = DesktopVault.terminalSettings(payload);
        if (settings.getInt("fontSize") != 14 || !settings.getString("cursorStyle").equals("bar")) {
            throw new AssertionError("Terminal settings");
        }
        JSONObject file = new JSONObject(input);
        JSONObject meta = file.getJSONObject("meta");
        String result = DesktopVault.encrypt(payload, meta, password);
        reject(input, "wrong".toCharArray());
        meta.put("syncSchemaVersion", 99);
        reject(file.toString(), password);
        System.out.print(result);
    }

    private static void reject(String input, char[] password) throws Exception {
        try {
            DesktopVault.decrypt(input, password);
            throw new AssertionError("Invalid vault accepted");
        } catch (GeneralSecurityException expected) {
            // Expected for unknown schemas and GCM authentication failures.
        }
    }
}
