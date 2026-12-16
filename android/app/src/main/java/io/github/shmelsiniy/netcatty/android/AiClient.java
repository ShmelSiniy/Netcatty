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
    final String format;
    private final String key;
    private final URL endpoint;

    AiClient(String baseUrl, String model, String key, String format) {
        if (!"openai".equals(format) && !"anthropic".equals(format)) throw new IllegalArgumentException("Unsupported API format.");
        this.format = format;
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
            String suffix = "anthropic".equals(format)
                    ? (this.baseUrl.endsWith("/messages") ? "" : this.baseUrl.endsWith("/v1") ? "/messages" : "/v1/messages")
                    : (this.baseUrl.endsWith("/chat/completions") ? "" : "/chat/completions");
            endpoint = suffix.isEmpty() ? uri.toURL() : new URI(this.baseUrl + suffix).toURL();
        } catch (Exception invalid) {
            throw new IllegalArgumentException("Enter an HTTPS base URL without credentials, query or fragment.");
        }
        if (this.model.isEmpty()) throw new IllegalArgumentException("Enter a model ID.");
        if (!this.key.matches("[!-~]*")) throw new IllegalArgumentException("Check the API key for spaces or line breaks.");
    }

    JSONObject settings() throws JSONException {
        return new JSONObject().put("url", baseUrl).put("model", model).put("key", key).put("format", format);
    }

    static JSONObject message(String role, String content) throws JSONException {
        return new JSONObject().put("role", role).put("content", content);
    }

    String reply(JSONArray messages) throws IOException, JSONException {
        JSONObject payload = new JSONObject().put("model", model).put("messages", messages);
        if ("anthropic".equals(format)) payload.put("max_tokens", 4096);
        byte[] body = payload.toString().getBytes(StandardCharsets.UTF_8);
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
            if ("anthropic".equals(format)) {
                connection.setRequestProperty("anthropic-version", "2023-06-01");
                if (!key.isEmpty()) connection.setRequestProperty("x-api-key", key);
            } else if (!key.isEmpty()) connection.setRequestProperty("Authorization", "Bearer " + key);
            try (OutputStream out = connection.getOutputStream()) {
                out.write(body);
            }
            int status = connection.getResponseCode();
            if (status != 200) {
                String detail;
                switch (status) {
                    case 400: detail = "Check the model ID and request settings."; break;
                    case 401: case 403: detail = "Check the API key and account permissions."; break;
                    case 402: detail = "Check the provider account balance."; break;
                    case 404: detail = "Check the base URL and model ID."; break;
                    case 429: detail = "Rate limit reached. Try again later."; break;
                    default: detail = "Check the provider status and settings.";
                }
                throw new ProviderError("Provider returned HTTP " + status + ". " + detail);
            }
            try (InputStream input = connection.getInputStream()) {
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                byte[] buffer = new byte[8192];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    if (bytes.size() + count > 1024 * 1024) throw new ProviderError("Response exceeds 1 MB.");
                    bytes.write(buffer, 0, count);
                }
                JSONObject response = new JSONObject(bytes.toString("UTF-8"));
                Object content;
                if ("anthropic".equals(format)) {
                    JSONArray blocks = response.getJSONArray("content");
                    StringBuilder text = new StringBuilder();
                    for (int i = 0; i < blocks.length(); i++) {
                        JSONObject block = blocks.getJSONObject(i);
                        if ("text".equals(block.optString("type"))) text.append(block.optString("text", ""));
                    }
                    content = text.toString();
                } else {
                    content = response.getJSONArray("choices").getJSONObject(0)
                            .getJSONObject("message").get("content");
                }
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
