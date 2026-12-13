package io.github.shmelsiniy.netcatty.android;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Color;
import android.text.InputType;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Activity-owned presentation for explicit Google Drive sync actions. */
final class DriveSyncPanel implements AutoCloseable {
    interface Listener {
        void onConnect();
        /** The listener owns and must wipe the passphrase array after use. */
        void onSync(char[] passphrase, boolean upload);
    }

    private final Activity activity;
    private final Listener listener;
    private final LinearLayout view;
    private final TextView authorizationStatus;
    private final TextView syncStatus;
    private final Button connect;
    private final Button download;
    private final Button upload;
    private boolean authorizing;
    private boolean syncing;
    private boolean connected;
    private boolean uploadAvailable = true;
    private AlertDialog passphraseDialog;
    private EditText passphraseField;

    DriveSyncPanel(Activity activity, Listener listener) {
        this.activity = activity;
        this.listener = listener;
        view = new LinearLayout(activity);
        view.setOrientation(LinearLayout.VERTICAL);
        TextView heading = text("Google Drive", 18);
        heading.setPadding(0, dp(18), 0, dp(4));
        view.addView(heading);
        authorizationStatus = text("Connect to authorize access to Netcatty's application folder.", 14);
        authorizationStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        view.addView(authorizationStatus);
        connect = button("Connect Google Drive", () -> listener.onConnect());
        view.addView(connect);
        syncStatus = text("Sync is manual. Download hosts, snippets and terminal settings, or send new hosts to the PC.", 14);
        syncStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        view.addView(syncStatus);
        download = button("Download from PC", () -> requestPassphrase(false));
        view.addView(download);
        upload = button("Send new hosts to PC", () -> requestPassphrase(true));
        view.addView(upload);
    }

    View getView() { return view; }

    void setAuthorizationStatus(String message, boolean busy, boolean connected) {
        authorizationStatus.setText(message);
        authorizing = busy;
        this.connected = connected;
        updateButtons();
    }

    void setSyncStatus(String message, boolean busy) {
        syncStatus.setText(message);
        syncing = busy;
        updateButtons();
    }

    void setUploadAvailable(boolean available) {
        uploadAvailable = available;
        upload.setVisibility(available ? View.VISIBLE : View.GONE);
        updateButtons();
    }

    private void updateButtons() {
        boolean enabled = !authorizing && !syncing;
        connect.setEnabled(enabled);
        connect.setText(connected ? "Check Google Drive access" : "Connect Google Drive");
        download.setEnabled(enabled);
        upload.setEnabled(enabled && uploadAvailable);
    }

    private void requestPassphrase(boolean send) {
        if (passphraseDialog != null) return;
        LinearLayout content = new LinearLayout(activity);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(24), dp(8), dp(24), 0);
        TextView explanation = text(send
                ? "Send new hosts to the PC sync file. Existing desktop fields are preserved. Enter your sync passphrase."
                : "Download hosts, snippets and terminal settings from your PC. Enter your sync passphrase.", 14);
        content.addView(explanation);
        TextView label = text("Sync passphrase", 14);
        label.setPadding(0, dp(12), 0, 0);
        content.addView(label);
        EditText field = new EditText(activity);
        passphraseField = field;
        field.setId(View.generateViewId());
        label.setLabelFor(field.getId());
        field.setSingleLine(true);
        field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        field.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        field.setSaveEnabled(false);
        content.addView(field);
        AlertDialog dialog = new AlertDialog.Builder(activity)
                .setTitle(send ? "Send new hosts to PC" : "Download from PC")
                .setView(content)
                .setNegativeButton("Cancel", null)
                .setPositiveButton(send ? "Send" : "Download", (ignored, which) -> {
                    char[] secret = new char[field.length()];
                    field.getText().getChars(0, field.length(), secret, 0);
                    field.getText().clear();
                    listener.onSync(secret, send);
                }).create();
        passphraseDialog = dialog;
        dialog.setOnDismissListener(ignored -> {
            field.getText().clear();
            passphraseField = null;
            passphraseDialog = null;
        });
        dialog.show();
    }

    private TextView text(String value, int size) {
        TextView result = new TextView(activity);
        result.setText(value);
        result.setTextSize(size);
        result.setTextColor(Color.rgb(201, 209, 217));
        return result;
    }

    private Button button(String value, Runnable action) {
        Button result = new Button(activity);
        result.setText(value);
        result.setMinHeight(dp(48));
        result.setOnClickListener(v -> action.run());
        return result;
    }

    private int dp(int value) {
        return Math.round(value * activity.getResources().getDisplayMetrics().density);
    }

    @Override public void close() {
        if (passphraseField != null) passphraseField.getText().clear();
        if (passphraseDialog != null) passphraseDialog.dismiss();
    }
}
