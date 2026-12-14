package io.github.shmelsiniy.netcatty.android;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import javax.crypto.Cipher;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

/** Desktop EncryptionService wire format. The caller owns and clears the passphrase. */
final class DesktopVault {
    static final int MAX_ENVELOPE_BYTES = 16 * 1024 * 1024;
    private static final int ITERATIONS = 600000;
    private static final String INVALID = "Invalid or unsupported Netcatty vault.";
    private static final SecureRandom RANDOM = new SecureRandom();

    private DesktopVault() {}

    static JSONObject decrypt(String envelope, char[] passphrase) throws GeneralSecurityException {
        byte[] plain = null;
        try {
            JSONObject file = parse(envelope);
            JSONObject meta = file.getJSONObject("meta");
            int schema = schema(meta);
            int iterations = meta.has("kdfIterations")
                    ? (int) number(meta, "kdfIterations", 1, 1200000) : ITERATIONS;
            byte[] salt = decode(meta, "salt", 32);
            byte[] iv = decode(meta, "iv", 12);
            byte[] encrypted = decode(file, "payload", 0);
            if (encrypted.length <= 16) throw new JSONException(INVALID);
            plain = crypt(Cipher.DECRYPT_MODE, passphrase, iterations, salt, iv, encrypted);
            JSONObject payload = parse(new String(plain, StandardCharsets.UTF_8));
            validate(payload, schema);
            return payload;
        } catch (JSONException | IllegalArgumentException malformed) {
            throw new GeneralSecurityException(INVALID);
        } catch (GeneralSecurityException failed) {
            throw new GeneralSecurityException("Could not unlock vault. Check the master password and file.");
        } finally {
            if (plain != null) Arrays.fill(plain, (byte) 0);
        }
    }

    /** Encrypts a complete snapshot. The caller must update v2 CRDT state before changing hosts. */
    static String encrypt(JSONObject payload, JSONObject sourceMeta, char[] passphrase)
            throws GeneralSecurityException {
        return encrypt(payload, sourceMeta, passphrase, UUID.randomUUID().toString());
    }

    static String encrypt(JSONObject payload, JSONObject sourceMeta, char[] passphrase, String deviceId)
            throws GeneralSecurityException {
        byte[] plain = null;
        try {
            int schema = schema(sourceMeta);
            validate(payload, schema);
            long version = number(sourceMeta, "version", 0, 9007199254740990L);
            byte[] salt = new byte[32];
            byte[] iv = new byte[12];
            RANDOM.nextBytes(salt);
            RANDOM.nextBytes(iv);
            String snapshot = payload.toString();
            if (snapshot == null) throw new JSONException(INVALID);
            plain = snapshot.getBytes(StandardCharsets.UTF_8);
            if (plain.length > MAX_ENVELOPE_BYTES * 3 / 4) throw new JSONException(INVALID);
            byte[] encrypted = crypt(Cipher.ENCRYPT_MODE, passphrase, ITERATIONS, salt, iv, plain);
            Base64.Encoder encoder = Base64.getEncoder();
            JSONObject meta = new JSONObject()
                    .put("version", version + 1)
                    .put("updatedAt", System.currentTimeMillis())
                    .put("deviceId", deviceId)
                    .put("deviceName", "Android")
                    .put("appVersion", "0.7.1")
                    .put("algorithm", "AES-256-GCM")
                    .put("kdf", "PBKDF2")
                    .put("kdfIterations", ITERATIONS)
                    .put("salt", encoder.encodeToString(salt))
                    .put("iv", encoder.encodeToString(iv));
            if (schema == 2) meta.put("syncSchemaVersion", 2);
            String file = new JSONObject().put("meta", meta)
                    .put("payload", encoder.encodeToString(encrypted)).toString();
            if (file.length() > MAX_ENVELOPE_BYTES) throw new JSONException(INVALID);
            return file;
        } catch (JSONException | IllegalArgumentException malformed) {
            throw new GeneralSecurityException(INVALID);
        } catch (GeneralSecurityException failed) {
            throw new GeneralSecurityException("Could not encrypt Netcatty vault.");
        } finally {
            if (plain != null) Arrays.fill(plain, (byte) 0);
        }
    }

    private static byte[] crypt(int mode, char[] password, int rounds, byte[] salt, byte[] iv,
                                byte[] input) throws GeneralSecurityException {
        PBEKeySpec spec = new PBEKeySpec(password, salt, rounds, 256);
        byte[] key = null;
        try {
            key = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(mode, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, iv));
            return cipher.doFinal(input);
        } finally {
            spec.clearPassword();
            if (key != null) Arrays.fill(key, (byte) 0);
        }
    }

    private static byte[] decode(JSONObject object, String field, int length) throws JSONException {
        Object encoded = object.get(field);
        if (!(encoded instanceof String)) throw new JSONException(INVALID);
        byte[] bytes = Base64.getDecoder().decode((String) encoded);
        if (length != 0 && bytes.length != length) throw new JSONException(INVALID);
        return bytes;
    }

    private static long number(JSONObject object, String field, long min, long max) throws JSONException {
        Object value = object.get(field);
        if (!(value instanceof Number)) throw new JSONException(INVALID);
        long n = ((Number) value).longValue();
        if (n < min || n > max || ((Number) value).doubleValue() != n) throw new JSONException(INVALID);
        return n;
    }

    // Bound recursive descent before passing untrusted input to Android's JSONTokener.
    private static JSONObject parse(String text) throws JSONException {
        if (text == null || text.length() > MAX_ENVELOPE_BYTES) throw new JSONException(INVALID);
        boolean quoted = false;
        int depth = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (quoted && c == '\\') i++;
            else if (c == '"') quoted = !quoted;
            else if (!quoted) {
                if (c == '[' || c == '{') depth++;
                if (c == ']' || c == '}') depth--;
                if (depth < 0 || depth > 96 || c == '/' || c == '#' || c == '\'') {
                    throw new JSONException(INVALID);
                }
            }
        }
        if (quoted || depth != 0) throw new JSONException(INVALID);
        JSONTokener reader = new JSONTokener(text);
        JSONObject result = new JSONObject(reader);
        if (reader.nextClean() != 0) throw new JSONException(INVALID);
        return result;
    }

    private static int schema(JSONObject meta) throws JSONException {
        if (!"AES-256-GCM".equals(meta.opt("algorithm")) || !"PBKDF2".equals(meta.opt("kdf"))) {
            throw new JSONException(INVALID);
        }
        // The original desktop snapshot omits the schema field.
        return meta.has("syncSchemaVersion") ? (int) number(meta, "syncSchemaVersion", 2, 2) : 1;
    }

    private static void validate(JSONObject payload, int schema) throws JSONException {
        if (payload.getJSONArray("hosts").length() > 10000) throw new JSONException(INVALID);
        payload.getJSONArray("keys");
        payload.getJSONArray("snippets");
        payload.getJSONArray("customGroups");
        if (schema == 1) {
            if (payload.has("convergentSync")) throw new JSONException(INVALID);
            return;
        }
        JSONObject envelope = payload.getJSONObject("convergentSync");
        number(envelope, "schemaVersion", 2, 2);
        if (!"materialized-winner-v1".equals(envelope.opt("encoding"))) throw new JSONException(INVALID);
        JSONObject state = envelope.getJSONObject("state");
        for (String key : new String[] {"vector", "dotOrigins", "hlc", "collections", "settings", "stringCollections"}) {
            state.getJSONObject(key);
        }
    }

    /** Only public connection fields cross into the Android UI. */
    static JSONArray profiles(JSONObject payload) throws GeneralSecurityException {
        try {
            Map<String, String> usernames = new HashMap<>();
            JSONArray identities = payload.optJSONArray("identities");
            for (int i = 0; identities != null && i < identities.length(); i++) {
                JSONObject identity = identities.getJSONObject(i);
                String id = field(identity, "id");
                if (!id.isEmpty()) usernames.put(id, field(identity, "username"));
            }
            JSONArray result = new JSONArray();
            JSONArray groups = payload.optJSONArray("groupConfigs");
            JSONArray hosts = payload.getJSONArray("hosts");
            for (int i = 0; i < hosts.length(); i++) {
                JSONObject host = hosts.getJSONObject(i);
                String hostname = field(host, "hostname");
                String id = field(host, "id");
                String group = field(host, "group");
                if (!hostname.matches("[A-Za-z0-9._:%-]+|\\[[A-Fa-f0-9:%._-]+\\]")
                        || id.isEmpty() || host.optBoolean("ephemeral")
                        || usesUnsupportedRoute(host, group, groups)) continue;
                int port = sshPort(host);
                if (port < 1 || port > 65535) continue;
                String label = field(host, "label");
                String username = usernames.get(field(host, "identityId"));
                result.put(new JSONObject().put("id", id).put("hostname", hostname)
                        .put("port", port).put("group", group)
                        .put("distro", field(host, "distro")).put("distroMode", field(host, "distroMode"))
                        .put("manualDistro", field(host, "manualDistro")).put("os", field(host, "os"))
                        .put("label", label.isEmpty() ? hostname : label)
                        .put("username", username == null ? field(host, "username") : username));
            }
            return result;
        } catch (JSONException malformed) {
            throw new GeneralSecurityException(INVALID);
        }
    }

    private static boolean usesUnsupportedRoute(JSONObject host, String group, JSONArray groups) {
        if (hasRoute(host)) return true;
        for (int i = 0; groups != null && i < groups.length(); i++) {
            JSONObject item = groups.optJSONObject(i);
            if (item == null) continue;
            String path = field(item, "path");
            if (!path.isEmpty() && (group.equals(path) || group.startsWith(path + "/"))
                    && hasRoute(item)) return true;
        }
        return false;
    }

    private static boolean hasRoute(JSONObject item) {
        JSONObject chain = item.optJSONObject("hostChain");
        JSONArray chainIds = chain == null ? null : chain.optJSONArray("hostIds");
        return item.optJSONObject("proxyConfig") != null || !field(item, "proxyProfileId").isEmpty()
                || !field(item, "proxy").isEmpty() || !field(item, "hostChaining").isEmpty()
                || (chainIds != null && chainIds.length() > 0);
    }

    private static String field(JSONObject object, String key) {
        Object value = object.opt(key);
        return value instanceof String ? (String) value : "";
    }

    private static int sshPort(JSONObject host) {
        JSONArray protocols = host.optJSONArray("protocols");
        if (protocols != null && protocols.length() > 0) {
            for (int i = 0; i < protocols.length(); i++) {
                JSONObject config = protocols.optJSONObject(i);
                if (config != null && "ssh".equals(config.opt("protocol")) && config.optBoolean("enabled")) {
                    return config.optInt("port", 22);
                }
            }
            return 0;
        }
        return "ssh".equals(host.optString("protocol", "ssh")) ? host.optInt("port", 22) : 0;
    }

    static JSONObject terminalSettings(JSONObject payload) throws GeneralSecurityException {
        JSONObject result = new JSONObject();
        JSONObject settings = payload.optJSONObject("settings");
        if (settings == null) return result;
        try {
            int size = settings.optInt("terminalFontSize");
            if (size >= 8 && size <= 40) result.put("fontSize", size);
            String theme = field(settings, "light".equals(settings.opt("theme"))
                    ? "terminalThemeLight" : "terminalThemeDark");
            if (theme.isEmpty()) theme = field(settings, "terminalTheme");
            if (!theme.isEmpty()) result.put("theme", theme);
            JSONObject terminal = settings.optJSONObject("terminalSettings");
            if (terminal != null) {
                String cursor = field(terminal, "cursorShape");
                if ("block".equals(cursor) || "bar".equals(cursor) || "underline".equals(cursor)) {
                    result.put("cursorStyle", cursor);
                }
                if (terminal.opt("cursorBlink") instanceof Boolean) result.put("cursorBlink", terminal.get("cursorBlink"));
                int scrollback = terminal.optInt("scrollback", -1);
                if (scrollback >= 0) result.put("scrollback", Math.min(scrollback, 10000));
            }
            return result;
        } catch (JSONException malformed) {
            throw new GeneralSecurityException(INVALID);
        }
    }
}
