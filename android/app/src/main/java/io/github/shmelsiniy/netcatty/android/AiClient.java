package io.github.shmelsiniy.netcatty.android;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;

import javax.net.ssl.HttpsURLConnection;

/** One OpenAI-compatible provider. Only explicit text messages go on the wire. */
final class AiClient {
    final String baseUrl;
    final String model;
    private final String key;
    private final URL endpoint;

    AiClient(String baseUrl, String model, String key) {
        this.baseUrl = baseUrl.trim().replaceFirst("/+$", "");
        this.model = model.trim();
        this.key = key.trim();
        try {
            URI uri = new URI(this.baseUrl);
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null ||
                    uri.getRawUserInfo() != null || uri.getRawQuery() != null ||
                    uri.getRawFragment() != null || uri.getPort() > 65535 || uri.getPort() == 0) {
                throw new IllegalArgumentException();
            }
            endpoint = (this.baseUrl.endsWith("/chat/completions")
                    ? uri : new URI(this.baseUrl + "/chat/completions")).toURL();
        } catch (Exception invalid) {
            throw new IllegalArgumentException("Enter an HTTPS base URL without credentials, query or fragment.");
        }
        if (this.model.isEmpty()) throw new IllegalArgumentException("Enter a model ID.");
        if (!this.key.matches("[!-~]*")) throw new IllegalArgumentException("Check the API key for spaces or line breaks.");
    }

    JSONObject settings() throws JSONException {
        return new JSONObject().put("url", baseUrl).put("model", model).put("key", key);
    }

    static JSONObject message(String role, String content) throws JSONException {
        return new JSONObject().put("role", role).put("content", content);
    }

    String reply(JSONArray messages) throws IOException, JSONException {
        byte[] body = new JSONObject().put("model", model).put("messages", messages)
                .toString().getBytes(StandardCharsets.UTF_8);
        HttpsURLConnection connection = (HttpsURLConnection) endpoint.openConnection();
        try {
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(15000);
            connection.setReadTimeout(60000);
            connection.setUseCaches(false);
            connection.setRequestMethod("POST");
            connection.setDoOutput(true);
            connection.setFixedLengthStreamingMode(body.length);
            connection.setRequestProperty("Content-Type", "application/json");
            if (!key.isEmpty()) connection.setRequestProperty("Authorization", "Bearer " + key);
            try (OutputStream out = connection.getOutputStream()) {
                out.write(body);
            }
            int status = connection.getResponseCode();
            if (status != 200) throw new ProviderError("Provider returned HTTP " + status + ". Check AI settings.");
            try (InputStream input = connection.getInputStream()) {
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                byte[] buffer = new byte[8192];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    if (bytes.size() + count > 1024 * 1024) throw new ProviderError("Response exceeds 1 MB.");
                    bytes.write(buffer, 0, count);
                }
                JSONObject response = new JSONObject(bytes.toString("UTF-8"));
                Object content = response.getJSONArray("choices").getJSONObject(0)
                        .getJSONObject("message").get("content");
                if (!(content instanceof String) || ((String) content).trim().isEmpty()) {
                    throw new ProviderError("The provider returned no text.");
                }
                return (String) content;
            }
        } finally {
            connection.disconnect();
        }
    }

    static final class ProviderError extends IOException {
        ProviderError(String message) { super(message); }
    }
}
