package io.github.shmelsiniy.netcatty.android;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UnsupportedEncodingException;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import javax.net.ssl.HttpsURLConnection;

/** Accesses the same app-private Drive file as the desktop Google Drive adapter. */
final class DriveVaultClient {
    private static final String FILES = "https://www.googleapis.com/drive/v3/files";
    private static final String UPLOAD = "https://www.googleapis.com/upload/drive/v3/files";
    private static final String VAULT_NAME = "netcatty-vault.json";
    private static final int TIMEOUT = 15_000;
    private static final int LIST_LIMIT = 256 * 1024;
    private static final int FILE_LIMIT = 16 * 1024 * 1024;
    private static final String CHECK_STALE = "{\"test\":\"stale\"}";
    private static final String CHECK_UPDATE = "{\"test\":\"updated\"}";

    private final String token;

    DriveVaultClient(String token) {
        this.token = token;
    }

    Snapshot download() throws IOException {
        String id = findVault();
        return download(id);
    }

    private Snapshot download(String id) throws IOException {
        HttpsURLConnection request = open(FILES + "/" + id + "?alt=media");
        try {
            String body = read(request, FILE_LIMIT);
            return new Snapshot(id, body, request.getHeaderField("ETag"));
        } finally {
            request.disconnect();
        }
    }

    void update(Snapshot snapshot, String encrypted, Runnable checkActive) throws IOException {
        if (!strongTag(snapshot.tag)) throw unsupported();
        confirmConditionalUpload();
        checkActive.run();
        int status = patch(snapshot.id, snapshot.tag, encrypted);
        if (status == 412) {
            throw new SyncFailure("The PC changed the vault during sync. Try sending your hosts again.");
        }
        if (status != 200) throw new HttpFailure(status);
        if (!download(snapshot.id).body.equals(encrypted)) {
            throw new SyncFailure("Drive did not confirm the update. Keep your local hosts and try again after PC sync finishes.");
        }
    }

    // Drive does not expose a documented ifRevisionMatches parameter for media uploads.
    // Check If-Match behavior on a disposable app-private file before touching the vault.
    private void confirmConditionalUpload() throws IOException {
        String id = createProbe();
        try {
            Snapshot initial = download(id);
            if (!strongTag(initial.tag)) throw unsupported();
            int staleStatus = patch(id, "\"" + UUID.randomUUID() + "\"", CHECK_STALE);
            if (staleStatus == 401) throw new HttpFailure(staleStatus);
            if (staleStatus != 412) throw unsupported();
            int currentStatus = patch(id, initial.tag, CHECK_UPDATE);
            if (currentStatus == 401) throw new HttpFailure(currentStatus);
            if (currentStatus != 200) throw unsupported();
            Snapshot updated = download(id);
            if (!strongTag(updated.tag) || updated.tag.equals(initial.tag)
                    || !updated.body.equals(CHECK_UPDATE) || patch(id, initial.tag, CHECK_STALE) != 412) {
                throw unsupported();
            }
        } finally {
            HttpsURLConnection request = open(FILES + "/" + id);
            try {
                request.setRequestMethod("DELETE");
                int status = request.getResponseCode();
                if (status != 204 && status != 404) throw new HttpFailure(status);
            } finally {
                request.disconnect();
            }
        }
    }

    private String createProbe() throws IOException {
        String metadata = "{\"name\":\"netcatty-android-sync-check-" + UUID.randomUUID()
                + "\",\"mimeType\":\"application/json\",\"parents\":[\"appDataFolder\"]}";
        String boundary = "netcatty-" + UUID.randomUUID();
        String body = "--" + boundary + "\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n"
                + metadata + "\r\n--" + boundary + "\r\nContent-Type: application/json\r\n\r\n"
                + "{}\r\n--" + boundary + "--\r\n";
        HttpsURLConnection request = open(UPLOAD + "?uploadType=multipart&fields=id");
        try {
            write(request, "POST", "multipart/related; boundary=" + boundary, body);
            String id = new JSONObject(read(request, LIST_LIMIT)).getString("id");
            if (!id.matches("[A-Za-z0-9_-]+")) throw new JSONException("Invalid file ID");
            return id;
        } catch (JSONException failure) {
            throw new SyncFailure("Drive did not return a valid result for the upload safety check.");
        } finally {
            request.disconnect();
        }
    }

    private int patch(String id, String tag, String body) throws IOException {
        HttpsURLConnection request = open(UPLOAD + "/" + id + "?uploadType=media&fields=id");
        try {
            request.setRequestProperty("If-Match", tag);
            write(request, "PATCH", "application/json; charset=UTF-8", body);
            return request.getResponseCode();
        } finally {
            request.disconnect();
        }
    }

    private static void write(HttpsURLConnection request, String method, String mime, String body)
            throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > FILE_LIMIT) throw new SyncFailure("The encrypted desktop vault is too large.");
        request.setRequestMethod(method);
        request.setDoOutput(true);
        request.setRequestProperty("Content-Type", mime);
        request.setFixedLengthStreamingMode(bytes.length);
        try (OutputStream output = request.getOutputStream()) {
            output.write(bytes);
        }
    }

    private static boolean strongTag(String tag) {
        return tag != null && tag.length() <= 512 && tag.matches("\"[!#-~]+\"");
    }

    private static SyncFailure unsupported() {
        return new SyncFailure("Drive could not confirm safe concurrent updates. The PC vault was left unchanged.");
    }

    private String findVault() throws IOException {
        String page = null;
        String id = null;
        for (int count = 0; count < 10; count++) {
            String url = FILES + "?spaces=appDataFolder&pageSize=100"
                    + "&fields=" + encode("nextPageToken,files(id)")
                    + "&q=" + encode("name = '" + VAULT_NAME + "' and trashed = false")
                    + (page == null ? "" : "&pageToken=" + encode(page));
            HttpsURLConnection request = open(url);
            try {
                JSONObject result = new JSONObject(read(request, LIST_LIMIT));
                JSONArray entries = result.getJSONArray("files");
                for (int i = 0; i < entries.length(); i++) {
                    if (id != null) {
                        throw new SyncFailure("More than one desktop vault was found. Resolve the duplicate files on the PC before syncing.");
                    }
                    id = entries.getJSONObject(i).getString("id");
                    if (!id.matches("[A-Za-z0-9_-]+")) throw new JSONException("Invalid file ID");
                }
                page = result.optString("nextPageToken", "");
                if (page.isEmpty()) {
                    if (id != null) return id;
                    throw new SyncFailure("Desktop vault missing. Run Google Drive sync on the PC and use the same Google account and OAuth project.");
                }
            } catch (JSONException invalidResponse) {
                throw new SyncFailure("Google Drive returned an invalid file list.");
            } finally {
                request.disconnect();
            }
        }
        throw new SyncFailure("Google Drive did not return a complete vault list.");
    }

    private static String encode(String parameter) {
        try {
            return URLEncoder.encode(parameter, "UTF-8");
        } catch (UnsupportedEncodingException unavailable) {
            throw new IllegalStateException(unavailable);
        }
    }

    private HttpsURLConnection open(String url) throws IOException {
        HttpsURLConnection connection = (HttpsURLConnection) new URL(url).openConnection();
        connection.setInstanceFollowRedirects(false);
        connection.setUseCaches(false);
        connection.setConnectTimeout(TIMEOUT);
        connection.setReadTimeout(TIMEOUT);
        connection.setRequestProperty("Authorization", "Bearer " + token);
        return connection;
    }

    private static String read(HttpsURLConnection connection, int limit) throws IOException {
        int status = connection.getResponseCode();
        if (status != 200 && status != 201) throw new HttpFailure(status);
        int declared = connection.getContentLength();
        if (declared > limit) throw new SyncFailure("The Google Drive response exceeds the Android sync size limit.");
        try (InputStream input = connection.getInputStream();
             ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int count;
            while ((count = input.read(buffer)) != -1) {
                if (Thread.currentThread().isInterrupted()) throw new IOException("Sync canceled.");
                if (count > limit - output.size()) {
                    throw new SyncFailure("The Google Drive response exceeds the Android sync size limit.");
                }
                output.write(buffer, 0, count);
            }
            return new String(output.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    static final class Snapshot {
        final String id;
        final String body;
        final String tag;

        Snapshot(String id, String body, String tag) {
            this.id = id;
            this.body = body;
            this.tag = tag;
        }
    }

    static final class SyncFailure extends IOException {
        SyncFailure(String message) {
            super(message);
        }
    }

    static final class HttpFailure extends IOException {
        final int status;

        HttpFailure(int status) {
            super("Google Drive returned HTTP " + status + ".");
            this.status = status;
        }
    }
}
