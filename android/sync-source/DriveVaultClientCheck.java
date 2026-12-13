package io.github.shmelsiniy.netcatty.android;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URL;
import java.net.URLConnection;
import java.net.URLStreamHandler;
import java.nio.charset.StandardCharsets;
import java.security.cert.Certificate;
import javax.net.ssl.HttpsURLConnection;

/** Exercises the HTTP sequence against a simulated Drive API without touching a real account. */
public final class DriveVaultClientCheck {
    private static SimulatedDrive drive;

    public static void main(String[] args) throws Exception {
        URL.setURLStreamHandlerFactory(protocol -> "https".equals(protocol) ? new URLStreamHandler() {
            @Override protected URLConnection openConnection(URL url) {
                return new SimulatedConnection(url);
            }
        } : null);
        check(false, false, false, "android", null);
        check(true, false, false, "desktop-update", "changed the vault");
        check(false, true, false, "desktop-original", "left unchanged");
        check(false, false, true, "desktop-original", "left unchanged");
        System.out.println("Drive conditional upload: success, concurrent edit, ignored validator and missing ETag passed");
    }

    private static void check(boolean concurrentEdit, boolean ignoreIfMatch, boolean missingTag,
                              String expectedBody, String expectedMessage) throws Exception {
        drive = new SimulatedDrive();
        drive.ignoreIfMatch = ignoreIfMatch;
        drive.missingTag = missingTag;
        DriveVaultClient client = new DriveVaultClient("mock-token");
        DriveVaultClient.Snapshot before = client.download();
        require(before.body.equals("desktop-original"), "Read the correct desktop vault");
        if (concurrentEdit) drive.desktop = "desktop-update";
        try {
            client.update(before, "android", () -> {});
            require(expectedMessage == null, "Unexpected successful write");
        } catch (DriveVaultClient.SyncFailure blocked) {
            require(expectedMessage != null && blocked.getMessage().contains(expectedMessage),
                    "Unexpected upload status: " + blocked.getMessage());
        }
        require(drive.desktop.equals(expectedBody), "Remote data did not match expected value");
        require(drive.probe == null, "Temporary probe was not cleaned up");
        if (ignoreIfMatch || missingTag) require(drive.desktopPatches == 0, "Touched desktop without verification");
    }

    private static void require(boolean expected, String message) {
        if (!expected) throw new AssertionError(message);
    }

    private static final class SimulatedDrive {
        String desktop = "desktop-original";
        String probe;
        int desktopPatches;
        boolean ignoreIfMatch;
        boolean missingTag;

        String tag(String body) {
            return "\"" + body.hashCode() + "\"";
        }
    }

    private static final class SimulatedConnection extends HttpsURLConnection {
        final ByteArrayOutputStream output = new ByteArrayOutputStream();
        String response;
        String etag;
        String method = "GET";
        int status;

        SimulatedConnection(URL url) {
            super(url);
            require("www.googleapis.com".equals(url.getHost()), "Unexpected API destination");
        }

        @Override public int getResponseCode() {
            if (status != 0) return status;
            require("Bearer mock-token".equals(getRequestProperty("Authorization")), "Missing authorization");
            require(!getInstanceFollowRedirects(), "Must not follow redirects");
            String path = url.getPath();
            String query = url.getQuery();
            switch (method) {
                case "GET":
                    if (path.endsWith("/files")) {
                        require(query.contains("spaces=appDataFolder")
                                && query.contains("netcatty-vault.json"), "Wrong file listing");
                        response = "{\"files\":[{\"id\":\"desktop\"}]}";
                    } else {
                        response = path.endsWith("/desktop") ? drive.desktop : drive.probe;
                        if (!path.endsWith("/desktop") || !drive.missingTag) etag = drive.tag(response);
                    }
                    return status = 200;
                case "POST":
                    require(path.equals("/upload/drive/v3/files") && query.contains("uploadType=multipart"),
                            "Wrong probe creation endpoint");
                    require(content().contains("appDataFolder"), "Probe must be private");
                    drive.probe = "{}";
                    response = "{\"id\":\"probe\"}";
                    return status = 200;
                case "PATCH":
                    require(path.startsWith("/upload/") && query.contains("uploadType=media"), "Wrong media endpoint");
                    boolean isDesktop = path.endsWith("/desktop");
                    String old = isDesktop ? drive.desktop : drive.probe;
                    if (isDesktop) drive.desktopPatches++;
                    if (!drive.ignoreIfMatch && !drive.tag(old).equals(getRequestProperty("If-Match"))) {
                        return status = 412;
                    }
                    if (isDesktop) drive.desktop = content();
                    else drive.probe = content();
                    return status = 200;
                case "DELETE":
                    require(path.endsWith("/probe"), "Must only delete the probe");
                    drive.probe = null;
                    return status = 204;
                default:
                    throw new AssertionError(method);
            }
        }

        private String content() {
            return new String(output.toByteArray(), StandardCharsets.UTF_8);
        }

        @Override public String getHeaderField(String name) {
            return "ETag".equalsIgnoreCase(name) ? etag : null;
        }
        @Override public OutputStream getOutputStream() { return output; }
        @Override public InputStream getInputStream() {
            return new ByteArrayInputStream(response.getBytes(StandardCharsets.UTF_8));
        }
        @Override public void setRequestMethod(String method) { this.method = method; }
        @Override public void connect() {}
        @Override public void disconnect() {}
        @Override public boolean usingProxy() { return false; }
        @Override public String getCipherSuite() { return "test"; }
        @Override public Certificate[] getLocalCertificates() { return null; }
        @Override public Certificate[] getServerCertificates() { return null; }
    }
}
