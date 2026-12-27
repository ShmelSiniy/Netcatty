package io.github.shmelsiniy.netcatty.android;

import android.os.SystemClock;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

import javax.net.ssl.HttpsURLConnection;

/** GitHub device authorization and read-only access to the desktop vault. */
final class GitHubVaultClient {
    private static final String DEVICE_URL = "https://github.com/login/device/code";
    private static final String TOKEN_URL = "https://github.com/login/oauth/access_token";
    private static final String API = "https://api.github.com/gists";
    private static final String FILENAME = "netcatty-vault.json";
    private static final String DESCRIPTION = "Netcatty Encrypted Vault (DO NOT EDIT MANUALLY)";
    private static final int MAX_OAUTH_RESPONSE = 64 * 1024;
    private static final int MAX_GIST_RESPONSE = DesktopVault.MAX_ENVELOPE_BYTES + 1024 * 1024;

    static final class Failure extends IOException {
        final boolean unauthorized;

        Failure(String message) { this(message, false); }

        Failure(String message, boolean unauthorized) {
            super(message);
            this.unauthorized = unauthorized;
        }
    }

    static final class DeviceGrant {
        final String deviceCode;
        final String userCode;
        final long expiresAt;
        final long interval;

        DeviceGrant(JSONObject response) throws JSONException, Failure {
            deviceCode = response.getString("device_code");
            userCode = response.getString("user_code");
            long expiresIn = response.getInt("expires_in");
            long seconds = response.optInt("interval", 5);
            if (deviceCode.isEmpty() || !userCode.matches("[A-Z0-9-]{4,16}") || expiresIn <= 0
                    || !"https://github.com/login/device".equals(response.optString("verification_uri"))) {
                throw new Failure(Tr.t("GitHub returned an invalid activation response."));
            }
            expiresAt = SystemClock.elapsedRealtime() + expiresIn * 1000;
            interval = Math.max(1, seconds) * 1000;
        }
    }

    static DeviceGrant start(String clientId) throws IOException, JSONException {
        JSONObject response = oauth(DEVICE_URL, "client_id=" + form(clientId) + "&scope=gist");
        if (response.has("error")) throw oauthFailure(response.optString("error"));
        return new DeviceGrant(response);
    }

    static String awaitToken(String clientId, DeviceGrant grant)
            throws IOException, JSONException, InterruptedException {
        long interval = grant.interval;
        String request = "client_id=" + form(clientId) + "&device_code=" + form(grant.deviceCode)
                + "&grant_type=urn%3Aietf%3Aparams%3Aoauth%3Agrant-type%3Adevice_code";
        while (true) {
            long remaining = grant.expiresAt - SystemClock.elapsedRealtime();
            if (remaining <= interval) throw oauthFailure("expired_token");
            Thread.sleep(interval);
            JSONObject response;
            try {
                response = oauth(TOKEN_URL, request);
            } catch (java.net.UnknownHostException | java.net.SocketTimeoutException | java.net.SocketException failure) {
                // Keep the device grant alive while the network recovers; cancellation
                // interrupts the wait and the grant's expiry bounds the retries.
                continue;
            }
            String token = response.optString("access_token");
            if (!token.isEmpty() && !"null".equals(token)) {
                if (!token.matches("[A-Za-z0-9_]+")) {
                    throw new Failure(Tr.t("GitHub returned an unsupported access token."));
                }
                return token;
            }
            String error = response.optString("error");
            if ("authorization_pending".equals(error)) continue;
            if ("slow_down".equals(error)) {
                interval = Math.max(interval + 5000, response.optInt("interval", 0) * 1000L);
                continue;
            }
            throw oauthFailure(error);
        }
    }

    static String download(String token) throws IOException, JSONException {
        // Use the authenticated user's list, which includes their unlisted gists.
        for (int page = 1; ; page++) {
            if (Thread.currentThread().isInterrupted()) throw new IOException("Download cancelled.");
            URL url = new URL(API + "?per_page=100&page=" + page);
            JSONArray gists = new JSONArray(request(url, token, null, MAX_GIST_RESPONSE));
            for (int index = 0; index < gists.length(); index++) {
                JSONObject gist = gists.getJSONObject(index);
                if (!DESCRIPTION.equals(gist.optString("description")) || gist.optBoolean("public", true)) continue;
                JSONObject files = gist.optJSONObject("files");
                if (files == null || files.optJSONObject(FILENAME) == null) continue;
                return downloadGist(token, gist.getString("id"));
            }
            if (gists.length() < 100) {
                throw new Failure(Tr.t("No Netcatty vault found. Sync GitHub Gist on the PC with this account first."));
            }
        }
    }

    private static String downloadGist(String token, String id) throws IOException, JSONException {
        if (!id.matches("[0-9a-fA-F]+")) throw new Failure(Tr.t("GitHub returned an invalid Gist ID."));
        JSONObject gist = new JSONObject(request(new URL(API + "/" + id), token, null, MAX_GIST_RESPONSE));
        if (gist.optBoolean("public", true) || !DESCRIPTION.equals(gist.optString("description"))) {
            throw new Failure(Tr.t("The Netcatty Gist changed. Try downloading it again."));
        }
        JSONObject file = gist.getJSONObject("files").getJSONObject(FILENAME);
        int size = file.optInt("size", -1);
        if (size > DesktopVault.MAX_ENVELOPE_BYTES) throw new Failure(Tr.t("The GitHub vault exceeds the size limit."));
        String body = file.optString("content", "");
        if (!file.optBoolean("truncated") && !body.isEmpty()
                && (size < 0 || body.getBytes(StandardCharsets.UTF_8).length >= size)) {
            return body;
        }
        URL raw = new URL(file.getString("raw_url"));
        if (!"https".equals(raw.getProtocol()) || !"gist.githubusercontent.com".equals(raw.getHost())
                || raw.getUserInfo() != null || (raw.getPort() != -1 && raw.getPort() != 443)
                || !raw.getPath().contains("/" + id + "/raw/")) {
            throw new Failure(Tr.t("GitHub returned an invalid raw Gist URL."));
        }
        // The unlisted raw URL is itself a capability. Keep the token on the API origin.
        return request(raw, null, null, DesktopVault.MAX_ENVELOPE_BYTES);
    }

    private static JSONObject oauth(String url, String data) throws IOException, JSONException {
        return new JSONObject(request(new URL(url), null, data, MAX_OAUTH_RESPONSE));
    }

    private static String request(URL url, String token, String form, int limit) throws IOException {
        HttpsURLConnection connection = (HttpsURLConnection) url.openConnection();
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout(12_000);
        connection.setReadTimeout(15_000);
        connection.setRequestProperty("User-Agent", "Netcatty-Android");
        connection.setRequestProperty("Accept", "api.github.com".equals(url.getHost())
                ? "application/vnd.github+json" : "*/*");
        if (token != null) connection.setRequestProperty("Authorization", "Bearer " + token);
        if ("api.github.com".equals(url.getHost())) {
            connection.setRequestProperty("X-GitHub-Api-Version", "2022-11-28");
        }
        try {
            if (form != null) {
                byte[] bytes = form.getBytes(StandardCharsets.UTF_8);
                connection.setRequestMethod("POST");
                connection.setDoOutput(true);
                connection.setRequestProperty("Accept", "application/json");
                connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
                connection.setFixedLengthStreamingMode(bytes.length);
                try (OutputStream output = connection.getOutputStream()) {
                    output.write(bytes);
                }
            }
            int status = connection.getResponseCode();
            if (token != null && status == 401) {
                throw new Failure(Tr.t("GitHub authorization has expired. Connect GitHub again."), true);
            }
            if (status == 429 || (status == 403 && "0".equals(connection.getHeaderField("X-RateLimit-Remaining")))) {
                throw new Failure(Tr.t("GitHub rate limited the request. Try again later."));
            }
            if (status < 200 || status >= 300) {
                if (form != null && status == 400 && connection.getErrorStream() != null) {
                    return read(connection.getErrorStream(), limit);
                }
                throw new Failure(Tr.f("GitHub request failed (HTTP %d).", status));
            }
            return read(connection.getInputStream(), limit);
        } finally {
            connection.disconnect();
        }
    }

    private static String read(InputStream source, int limit) throws IOException {
        try (InputStream input = source; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int count;
            while ((count = input.read(buffer)) != -1) {
                if (Thread.currentThread().isInterrupted()) throw new IOException("Download cancelled.");
                if (count > limit - out.size()) throw new Failure(Tr.t("The GitHub response exceeds the size limit."));
                out.write(buffer, 0, count);
            }
            return out.toString("UTF-8");
        }
    }

    private static String form(String value) throws IOException {
        return URLEncoder.encode(value, "UTF-8");
    }

    private static Failure oauthFailure(String error) {
        switch (error) {
            case "expired_token":
                return new Failure(Tr.t("The GitHub code expired. Connect again for a new code."));
            case "access_denied":
                return new Failure(Tr.t("GitHub authorization was declined."));
            case "incorrect_client_credentials":
            case "device_flow_disabled":
                return new Failure(Tr.t("The GitHub OAuth client must be valid and have Device Flow enabled."));
            default:
                return new Failure(Tr.t("GitHub could not authorize this device. Try connecting again."));
        }
    }
}
