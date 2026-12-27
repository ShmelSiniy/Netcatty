package io.github.shmelsiniy.netcatty.android;

import android.app.Activity;
import android.text.InputType;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.Arrays;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Explicit read-only imports. Credentials are kept only in the current screen instance. */
final class ObjectSyncPanel implements AutoCloseable {
    private final Activity activity;
    private final GitHubSyncPanel.Importer importer;
    private final LinearLayout view;
    private final TextView status;
    private final EditText endpoint, username, secret, region, bucket, prefix, passphrase;
    private final android.widget.Button download;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final boolean s3;
    private volatile boolean closed;

    ObjectSyncPanel(Activity activity, boolean s3, GitHubSyncPanel.Importer importer) {
        this.activity = activity;
        this.s3 = s3;
        this.importer = importer;
        view = new LinearLayout(activity);
        view.setOrientation(LinearLayout.VERTICAL);
        view.setBackground(VaultStyle.glass(activity, false));
        int pad = VaultStyle.dp(activity, 16);
        view.setPadding(pad, pad, pad, pad);
        TextView title = new TextView(activity);
        title.setText(s3 ? Tr.t("S3 compatible") : "WebDAV");
        title.setTextSize(17);
        title.setTextColor(VaultStyle.text(activity));
        view.addView(title);
        status = new TextView(activity);
        status.setTextColor(VaultStyle.muted(activity));
        status.setText(s3 ? Tr.t("Download from an HTTPS S3 endpoint (path-style).") : Tr.t("Download from an HTTPS WebDAV endpoint (Basic authentication)."));
        view.addView(status);
        endpoint = field(Tr.t("HTTPS endpoint"), false);
        username = field(s3 ? Tr.t("Access key ID") : Tr.t("Username"), false);
        secret = field(s3 ? Tr.t("Secret access key") : Tr.t("Password"), true);
        region = s3 ? field(Tr.t("Region (for example, us-east-1)"), false) : null;
        bucket = s3 ? field(Tr.t("Bucket"), false) : null;
        prefix = s3 ? field(Tr.t("Prefix (optional)"), false) : null;
        passphrase = field(Tr.t("PC sync passphrase"), true);
        download = VaultStyle.button(activity, Tr.t("Download vault"), this::download, false);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = VaultStyle.dp(activity, 8);
        view.addView(download, params);
    }

    private EditText field(String hint, boolean sensitive) {
        EditText field = new EditText(activity);
        field.setSingleLine(true);
        field.setHint(hint);
        field.setContentDescription(hint);
        if (sensitive) {
            field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
            field.setSaveEnabled(false);
            field.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        }
        VaultStyle.styleField(field);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = VaultStyle.dp(activity, 8);
        view.addView(field, params);
        return field;
    }

    View getView() { return view; }

    boolean isBusy() { return !download.isEnabled(); }

    String[] retainValues() {
        return new String[] {endpoint.getText().toString(), username.getText().toString(),
                secret.getText().toString(), s3 ? region.getText().toString() : "",
                s3 ? bucket.getText().toString() : "", s3 ? prefix.getText().toString() : "",
                passphrase.getText().toString()};
    }

    void restoreValues(String[] values) {
        if (values == null || values.length != 7) return;
        endpoint.setText(values[0]);
        username.setText(values[1]);
        secret.setText(values[2]);
        if (s3) {
            region.setText(values[3]);
            bucket.setText(values[4]);
            prefix.setText(values[5]);
        }
        passphrase.setText(values[6]);
        Arrays.fill(values, null);
    }

    private void download() {
        String address = endpoint.getText().toString().trim();
        String user = username.getText().toString();
        String password = secret.getText().toString();
        String regionValue = s3 ? region.getText().toString().trim() : "";
        String bucketValue = s3 ? bucket.getText().toString().trim() : "";
        String prefixValue = s3 ? prefix.getText().toString().trim() : "";
        char[] phrase = new char[passphrase.length()];
        passphrase.getText().getChars(0, phrase.length, phrase, 0);
        passphrase.getText().clear();
        if (address.isEmpty() || phrase.length == 0) {
            Arrays.fill(phrase, (char) 0);
            status.setText(Tr.t("Enter the HTTPS endpoint and PC sync passphrase."));
            return;
        }
        download.setEnabled(false);
        status.setText(Tr.t("Downloading encrypted vault…"));
        worker.execute(() -> {
            String result;
            try {
                String body = s3 ? ObjectVaultClient.s3(address, regionValue, bucketValue, prefixValue, user, password)
                        : ObjectVaultClient.webdav(address, user, password);
                if (closed || Thread.currentThread().isInterrupted()) return;
                result = importer.save(body, phrase);
            } catch (java.security.GeneralSecurityException | org.json.JSONException failure) {
                result = Tr.t("Could not unlock the PC vault. Check the sync passphrase.");
            } catch (Exception failure) {
                result = failure instanceof java.io.IOException && failure.getMessage() != null
                        && failure.getMessage().startsWith("Server returned HTTP ")
                        ? Tr.f("Server returned HTTP %s.", failure.getMessage().replaceAll("[^0-9]", ""))
                        : Tr.t("Download failed. Check settings, HTTPS connection, and credentials.");
            } finally {
                Arrays.fill(phrase, (char) 0);
            }
            String message = result;
            activity.runOnUiThread(() -> {
                if (!closed) { status.setText(message); download.setEnabled(true); }
            });
        });
    }

    @Override public void close() {
        closed = true;
        secret.getText().clear();
        passphrase.getText().clear();
        worker.shutdownNow();
    }
}
