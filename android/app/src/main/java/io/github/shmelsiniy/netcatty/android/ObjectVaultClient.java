package io.github.shmelsiniy.netcatty.android;

import android.util.Base64;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import javax.net.ssl.HttpsURLConnection;

/** Read-only access to the encrypted desktop vault. Credentials never leave the configured origin. */
final class ObjectVaultClient {
    private static final String FILE = "netcatty-vault.json";
    private ObjectVaultClient() {}

    private static URI endpoint(String value) throws Exception {
        URI uri = new URI(value.trim());
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null
                || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null)
            throw new IOException("Enter an HTTPS endpoint without credentials or query parameters.");
        return uri;
    }

    private static String encodedPath(String path) {
        StringBuilder out = new StringBuilder();
        for (byte b : path.getBytes(StandardCharsets.UTF_8)) {
            int v = b & 255;
            if ((v >= 'a' && v <= 'z') || (v >= 'A' && v <= 'Z')
                    || (v >= '0' && v <= '9') || v == '-' || v == '_' || v == '.' || v == '~' || v == '/') {
                out.append((char) v);
            } else {
                out.append('%').append("0123456789ABCDEF".charAt(v >>> 4))
                        .append("0123456789ABCDEF".charAt(v & 15));
            }
        }
        return out.toString();
    }

    private static String basePath(URI uri) {
        String path = uri.getPath();
        if (path == null || path.isEmpty()) return "";
        while (path.endsWith("/")) path = path.substring(0, path.length() - 1);
        return path;
    }

    static String webdav(String address, String username, String password) throws Exception {
        URI uri = endpoint(address);
        String path = encodedPath(basePath(uri) + "/" + FILE);
        HttpsURLConnection c = open(uri, path);
        String credentials = username + ":" + password;
        c.setRequestProperty("Authorization", "Basic " + Base64.encodeToString(
                credentials.getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP));
        return read(c);
    }

    static String s3(String address, String region, String bucket, String prefix,
                     String accessKey, String secret) throws Exception {
        URI uri = endpoint(address);
        if (!region.matches("[A-Za-z0-9-]{1,63}") || !bucket.matches("[A-Za-z0-9][A-Za-z0-9.-]{1,62}")
                || accessKey.isEmpty() || secret.isEmpty()) throw new IOException("Check S3 settings.");
        String cleanPrefix = prefix.trim().replaceAll("^/+|/+$", "");
        String path = encodedPath(basePath(uri) + "/" + bucket + "/"
                + (cleanPrefix.isEmpty() ? "" : cleanPrefix + "/") + FILE);
        Date now = new Date();
        SimpleDateFormat iso = new SimpleDateFormat("yyyyMMdd'T'HHmmss'Z'", Locale.US);
        iso.setTimeZone(TimeZone.getTimeZone("UTC"));
        String timestamp = iso.format(now);
        String day = timestamp.substring(0, 8);
        String host = uri.getHost().toLowerCase(Locale.ROOT);
        if (uri.getPort() != -1 && uri.getPort() != 443) host += ":" + uri.getPort();
        String emptyHash = hex(MessageDigest.getInstance("SHA-256").digest(new byte[0]));
        String headers = "host:" + host + "\nx-amz-content-sha256:" + emptyHash + "\nx-amz-date:" + timestamp + "\n";
        String signed = "host;x-amz-content-sha256;x-amz-date";
        String canonical = "GET\n" + path + "\n\n" + headers + "\n" + signed + "\n" + emptyHash;
        String scope = day + "/" + region + "/s3/aws4_request";
        String toSign = "AWS4-HMAC-SHA256\n" + timestamp + "\n" + scope + "\n"
                + hex(MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(StandardCharsets.UTF_8)));
        byte[] key = hmac(("AWS4" + secret).getBytes(StandardCharsets.UTF_8), day);
        key = hmac(key, region);
        key = hmac(key, "s3");
        key = hmac(key, "aws4_request");
        String signature = hex(hmac(key, toSign));
        java.util.Arrays.fill(key, (byte) 0);
        HttpsURLConnection c = open(uri, path);
        c.setRequestProperty("x-amz-date", timestamp);
        c.setRequestProperty("x-amz-content-sha256", emptyHash);
        c.setRequestProperty("Authorization", "AWS4-HMAC-SHA256 Credential=" + accessKey + "/" + scope
                + ", SignedHeaders=" + signed + ", Signature=" + signature);
        return read(c);
    }

    private static byte[] hmac(byte[] key, String data) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key, "HmacSHA256"));
        return mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
    }
    private static String hex(byte[] bytes) {
        StringBuilder result = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) result.append(String.format(Locale.ROOT, "%02x", b & 255));
        return result.toString();
    }
    private static HttpsURLConnection open(URI uri, String path) throws Exception {
        URL url = new URL("https", uri.getHost(), uri.getPort(), path);
        HttpsURLConnection c = (HttpsURLConnection) url.openConnection();
        c.setInstanceFollowRedirects(false);
        c.setConnectTimeout(15000);
        c.setReadTimeout(20000);
        c.setRequestProperty("Accept", "application/json");
        return c;
    }
    private static String read(HttpsURLConnection c) throws Exception {
        try {
            int status = c.getResponseCode();
            if (status != 200) throw new IOException("Server returned HTTP " + status + ".");
            try (InputStream input = c.getInputStream(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[8192];
                int n;
                while ((n = input.read(buffer)) != -1) {
                    if (Thread.currentThread().isInterrupted()) throw new IOException("Cancelled.");
                    if (out.size() + n > DesktopVault.MAX_ENVELOPE_BYTES) throw new IOException("Vault too large.");
                    out.write(buffer, 0, n);
                }
                return out.toString("UTF-8");
            }
        } finally { c.disconnect(); }
    }
}
