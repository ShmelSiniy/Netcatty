package io.github.shmelsiniy.netcatty.android;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Runs the desktop reconciliation code in an isolated offline WebView. */
final class VaultMerge {
    private static final String PAGE = "file:///android_asset/vault-sync/index.html";
    private static final int CHUNK = 16_384;
    private static final String MERGE =
            "(function() { try {"
            + "function read(part) { var chunks = []; var offset = 0; var value;"
            + "while ((value = VaultTransport.read(part, offset)) !== '') {"
            + "chunks.push(value); offset += value.length; } return chunks.join(''); }"
            + "var result = window.netcattyMergeVault(read(0), read(1), read(2));"
            + "result = result.replace(/[\\uD800-\\uDFFF]/g, function(character) {"
            + "return '\\\\u' + character.charCodeAt(0).toString(16); });"
            + "for (var start = 0; start < result.length; start += " + CHUNK + ") {"
            + "if (!VaultTransport.write(result.slice(start, start + " + CHUNK + "))) return; }"
            + "VaultTransport.complete(true);"
            + "} catch (error) { VaultTransport.complete(false); } })()";

    private final Activity activity;
    private final Handler main = new Handler(Looper.getMainLooper());
    private Job pending;
    private boolean closed;

    VaultMerge(Activity activity) {
        this.activity = activity;
    }

    JSONObject merge(JSONObject payload, JSONArray profiles, String actorId) throws IOException {
        Job job = new Job(payload.toString(), profiles.toString(), actorId);
        synchronized (this) {
            if (closed || pending != null) throw failure();
            pending = job;
        }
        main.post(job::start);
        try {
            if (!job.finished.await(45, TimeUnit.SECONDS) || !job.success) throw failure();
            return new JSONObject(job.result.toString());
        } catch (JSONException invalid) {
            throw failure();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw failure();
        } finally {
            synchronized (this) {
                pending = null;
            }
            main.post(job::destroy);
        }
    }

    synchronized void close() {
        closed = true;
        Job job = pending;
        if (job != null) job.complete(false);
    }

    private static DriveVaultClient.SyncFailure failure() {
        return new DriveVaultClient.SyncFailure(
                "The desktop vault could not be merged safely. The PC vault was left unchanged.");
    }

    public final class Job {
        private final String[] inputs;
        private final StringBuilder result = new StringBuilder();
        private final CountDownLatch finished = new CountDownLatch(1);
        private boolean success;
        private WebView web;

        Job(String payload, String profiles, String actorId) {
            inputs = new String[] { escapedSurrogates(payload), escapedSurrogates(profiles), actorId };
        }

        private String escapedSurrogates(String value) {
            StringBuilder output = null;
            for (int i = 0; i < value.length(); i++) {
                char character = value.charAt(i);
                if (Character.isSurrogate(character)) {
                    if (output == null) output = new StringBuilder(value.length()).append(value, 0, i);
                    output.append("\\u").append(Integer.toHexString(character));
                } else if (output != null) {
                    output.append(character);
                }
            }
            return output == null ? value : output.toString();
        }

        void start() {
            if (finished.getCount() == 0) return;
            try {
                web = new WebView(activity);
                web.getSettings().setJavaScriptEnabled(true);
                web.getSettings().setAllowFileAccess(false);
                web.getSettings().setAllowContentAccess(false);
                web.getSettings().setBlockNetworkLoads(true);
                web.addJavascriptInterface(this, "VaultTransport");
                web.setWebViewClient(new WebViewClient() {
                    @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                        return true;
                    }

                    @Override public void onPageFinished(WebView view, String url) {
                        if (PAGE.equals(url) && finished.getCount() != 0) {
                            view.evaluateJavascript(MERGE, null);
                        }
                    }

                    @Override public boolean onRenderProcessGone(WebView view,
                            android.webkit.RenderProcessGoneDetail detail) {
                        complete(false);
                        return true;
                    }
                });
                web.loadUrl(PAGE);
            } catch (RuntimeException unavailable) {
                complete(false);
            }
        }

        @JavascriptInterface public synchronized String read(int part, int offset) {
            if (finished.getCount() == 0 || part < 0 || part >= inputs.length || offset < 0) return "";
            String data = inputs[part];
            if (offset >= data.length()) return "";
            return data.substring(offset, Math.min(data.length(), offset + CHUNK));
        }

        @JavascriptInterface public synchronized boolean write(String chunk) {
            if (finished.getCount() == 0) return false;
            if (chunk.length() > CHUNK || chunk.length() > DesktopVault.MAX_ENVELOPE_BYTES - result.length()) {
                complete(false);
                return false;
            }
            result.append(chunk);
            return true;
        }

        @JavascriptInterface public synchronized void complete(boolean ok) {
            if (finished.getCount() == 0) return;
            success = ok;
            finished.countDown();
        }

        void destroy() {
            complete(false);
            if (web != null) {
                web.removeJavascriptInterface("VaultTransport");
                web.destroy();
                web = null;
            }
        }
    }
}
