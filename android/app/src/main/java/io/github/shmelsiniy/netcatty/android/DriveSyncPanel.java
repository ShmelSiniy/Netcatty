package io.github.shmelsiniy.netcatty.android;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.graphics.Typeface;
import android.text.InputType;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Activity-owned presentation for explicit Google Drive sync actions. */
final class DriveSyncPanel implements AutoCloseable {
    interface Listener {
        void onConnect(boolean chooseAccount);
        /** The listener owns and must wipe the passphrase array after use. */
        void onSync(char[] passphrase, boolean upload);
    }

    private final Activity activity;
    private final Listener listener;
    private final LinearLayout view;
    private final TextView authorizationStatus;
    private final TextView syncStatus;
    private final Button connect;
    private final Button chooseAccount;
    private final Button download;
    private final Button upload;
    private boolean authorizing;
    private boolean syncing;
    private boolean connected;
    private boolean uploadAvailable = true;
    private AlertDialog setupDialog;
    private AlertDialog passphraseDialog;
    private EditText passphraseField;

    DriveSyncPanel(Activity activity, Listener listener) {
        this.activity = activity;
        this.listener = listener;
        view = new LinearLayout(activity);
        view.setOrientation(LinearLayout.VERTICAL);
        view.setBackground(VaultStyle.background(activity, VaultStyle.surface(activity), VaultStyle.border(activity), 12));
        view.setPadding(dp(16), dp(16), dp(16), dp(16));
        TextView heading = text("Google Drive", 17);
        heading.setTextColor(VaultStyle.text(activity));
        heading.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        heading.setPadding(0, 0, 0, dp(4));
        view.addView(heading);
        authorizationStatus = text("Connect to access Netcatty's folder in Google Drive.", 14);
        authorizationStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        view.addView(authorizationStatus);
        connect = VaultStyle.button(activity, "Connect Google Drive", () -> listener.onConnect(false), true);
        addButton(connect);
        chooseAccount = VaultStyle.button(activity, "Choose Google account", () -> listener.onConnect(true), false);
        addButton(chooseAccount);
        addButton(VaultStyle.button(activity, "Google Drive setup", this::showSetup, false));
        syncStatus = text("Download hosts, snippets and terminal settings from your PC, or send new hosts.", 14);
        syncStatus.setPadding(0, dp(14), 0, 0);
        syncStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        view.addView(syncStatus);
        download = VaultStyle.button(activity, "Download from PC", () -> requestPassphrase(false), false);
        addButton(download);
        upload = VaultStyle.button(activity, "Send new hosts to PC", () -> requestPassphrase(true), false);
        addButton(upload);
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
        chooseAccount.setEnabled(enabled);
        connect.setText(connected ? "Reconnect Google Drive" : "Connect Google Drive");
        download.setEnabled(enabled);
        upload.setEnabled(enabled && uploadAvailable);
    }

    private void showSetup() {
        if (setupDialog != null) return;
        String registration = "Android package\n" + activity.getPackageName()
                + "\n\nSigning certificate SHA-1\n" + DriveAuthorization.signingFingerprint(activity);
        String instructions = "Use Choose Google account to select the account you use in Netcatty on your PC. "
                + "Allow access to app data. If Google ends authorization after account selection, "
                + "ask the desktop app owner to verify the Android OAuth registration below.\n\n"
                + registration
                + "\n\nFor the project owner\n"
                + "1. In Google Cloud, select the project used by the desktop OAuth client. "
                + "Another project cannot see the same private Drive folder.\n\n"
                + "2. Enable Google Drive API. In Google Auth Platform → Clients, create an Android "
                + "client with this package and SHA-1.\n\n"
                + "3. In Data Access, configure drive.appdata. If the app is in testing, add the "
                + "account under Audience → Test users. Then reconnect in Netcatty.";
        AlertDialog dialog = new AlertDialog.Builder(activity)
                .setTitle("Google Drive setup")
                .setMessage(instructions)
                .setNegativeButton("Close", null)
                .setPositiveButton("Copy details", null)
                .create();
        setupDialog = dialog;
        dialog.setOnDismissListener(ignored -> setupDialog = null);
        dialog.show();
        Button copy = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        copy.setTextColor(VaultStyle.text(activity));
        copy.setOnClickListener(v -> {
            ClipboardManager clipboard = activity.getSystemService(ClipboardManager.class);
            clipboard.setPrimaryClip(ClipData.newPlainText("Netcatty Android OAuth", registration));
            copy.setText("Copied");
        });
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setTextColor(VaultStyle.muted(activity));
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
        label.setPadding(0, dp(12), 0, dp(6));
        label.setTextColor(VaultStyle.text(activity));
        content.addView(label);
        EditText field = new EditText(activity);
        passphraseField = field;
        field.setId(View.generateViewId());
        label.setLabelFor(field.getId());
        field.setSingleLine(true);
        field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        field.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        field.setSaveEnabled(false);
        VaultStyle.styleField(field);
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
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setTextColor(VaultStyle.muted(activity));
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(VaultStyle.text(activity));
    }

    private TextView text(String value, int size) {
        TextView result = new TextView(activity);
        result.setText(value);
        result.setTextSize(size);
        result.setTextColor(VaultStyle.muted(activity));
        return result;
    }

    private void addButton(Button button) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        params.topMargin = dp(8);
        view.addView(button, params);
    }

    private int dp(int value) {
        return VaultStyle.dp(activity, value);
    }

    @Override public void close() {
        if (setupDialog != null) setupDialog.dismiss();
        if (passphraseField != null) passphraseField.getText().clear();
        if (passphraseDialog != null) passphraseDialog.dismiss();
    }
}
