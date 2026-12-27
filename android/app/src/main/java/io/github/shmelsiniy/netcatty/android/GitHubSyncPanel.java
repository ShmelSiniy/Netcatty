package io.github.shmelsiniy.netcatty.android;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONException;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;

/** Activity-owned GitHub sign-in and explicit vault downloads. */
final class GitHubSyncPanel implements AutoCloseable {
    interface Importer {
        String save(String envelope, char[] passphrase)
                throws IOException, GeneralSecurityException, JSONException;
    }

    private static final String ACTIVATION = "https://github.com/login/device";
    private static final int NOTIFICATION_REQUEST = 4023;
    private static final String NOTIFICATION_CHANNEL = "github_signin";
    private static final int NOTIFICATION_ID = 4023;
    private final Activity activity;
    private final Importer importer;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final LinearLayout view;
    private final TextView status;
    private final Button connect;
    private final Button useToken;
    private final Button download;
    private final Button disconnect;
    private String token;
    private final SyncedDataStore tokenStore;
    private Future<?> running;
    private int authorizationAttempt;
    private VaultDialog dialog;
    private boolean blocked;
    private boolean closed;

    GitHubSyncPanel(Activity activity, Importer importer) {
        this.activity = activity;
        this.importer = importer;
        view = new LinearLayout(activity);
        view.setOrientation(LinearLayout.VERTICAL);
        view.setBackground(VaultStyle.glass(activity, false));
        int padding = VaultStyle.dp(activity, 16);
        view.setPadding(padding, padding, padding, padding);
        TextView title = new TextView(activity);
        title.setText("GitHub Gist");
        title.setTextSize(17);
        title.setTextColor(VaultStyle.text(activity));
        view.addView(title);
        status = new TextView(activity);
        status.setTextColor(VaultStyle.muted(activity));
        tokenStore = SyncedDataStore.forGitHub(activity);
        token = tokenStore.load().optString("token", "");
        if (token.isEmpty()) token = null;
        status.setText(token == null ? Tr.t("Download the encrypted vault synced by Netcatty on your PC.") : Tr.t("GitHub connected on this device."));
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        view.addView(status);
        connect = addButton(Tr.t("Connect GitHub"), this::connect, true);
        useToken = addButton(Tr.t("Use GitHub access token"), this::configureToken, false);
        download = addButton(Tr.t("Download from GitHub"), this::requestPassphrase, false);
        disconnect = addButton(Tr.t("Disconnect GitHub"), () -> {
            if (!storeToken(null)) return;
            token = null;
            status.setText(Tr.t("Disconnected from GitHub."));
            updateButtons();
        }, false);
        VaultStyle.makeDestructive(disconnect);
        updateButtons();
    }

    private boolean storeToken(String value) {
        try {
            org.json.JSONObject data = new org.json.JSONObject();
            if (value != null) data.put("token", value);
            tokenStore.save(data);
            return true;
        } catch (Exception failure) {
            status.setText(Tr.t("Could not save GitHub authorization on this device."));
            return false;
        }
    }

    View getView() { return view; }

    boolean isBusy() { return running != null; }

    String retainToken() { return token; }

    void restoreToken(String value) {
        token = value;
        if (token != null) status.setText(Tr.t("GitHub connected on this device."));
        updateButtons();
    }

    void setBlocked(boolean blocked) {
        this.blocked = blocked;
        updateButtons();
    }

    private void connect() {
        if (closed || blocked || isBusy() || dialog != null) return;
        if (android.os.Build.VERSION.SDK_INT >= 33
                && activity.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            if (activity.shouldShowRequestPermissionRationale(android.Manifest.permission.POST_NOTIFICATIONS)) {
                new VaultDialog.Builder(activity)
                        .setMessage(Tr.t("Allow notifications to return to Netcatty after GitHub sign-in. You can also return manually."))
                        .setPositiveButton(Tr.t("Continue"), (dialog, which) -> activity.requestPermissions(
                                new String[] {android.Manifest.permission.POST_NOTIFICATIONS}, NOTIFICATION_REQUEST))
                        .setNegativeButton(Tr.t("Not now"), (dialog, which) -> beginAuthorization(BuildConfig.GITHUB_OAUTH_CLIENT_ID))
                        .show();
            } else {
                activity.requestPermissions(new String[] {android.Manifest.permission.POST_NOTIFICATIONS}, NOTIFICATION_REQUEST);
            }
        } else {
            beginAuthorization(BuildConfig.GITHUB_OAUTH_CLIENT_ID);
        }
    }

    boolean onRequestPermissionsResult(int requestCode) {
        if (requestCode != NOTIFICATION_REQUEST) return false;
        if (!closed && !blocked && !isBusy()) beginAuthorization(BuildConfig.GITHUB_OAUTH_CLIENT_ID);
        return true;
    }

    private void configureToken() {
        if (closed || blocked || isBusy() || dialog != null) return;
        prompt(Tr.t("GitHub access token"),
                Tr.t("Enter a classic personal access token with the gist scope for the account used on your PC."),
                Tr.t("Use token"), input -> {
                    String candidate = new String(input).trim();
                    Arrays.fill(input, '\0');
                    if (!candidate.matches("[A-Za-z0-9_]{20,255}")) {
                        status.setText(Tr.t("Enter a valid GitHub access token."));
                        return;
                    }
                    if (!storeToken(candidate)) return;
                    token = candidate;
                    status.setText(Tr.t("Access token saved on this device. Download to verify access."));
                    updateButtons();
                });
    }

    private void beginAuthorization(String clientId) {
        if (blocked || closed || isBusy()) return;
        int attempt = ++authorizationAttempt;
        status.setText(Tr.t("Requesting a GitHub activation code…"));
        FutureTask<Void> task = new FutureTask<>(() -> {
            boolean waitingForApproval = false;
            try {
                GitHubVaultClient.DeviceGrant grant = GitHubVaultClient.start(clientId);
                waitingForApproval = true;
                main.post(() -> {
                    if (!closed && attempt == authorizationAttempt) showActivation(grant.userCode);
                });
                String accessToken = GitHubVaultClient.awaitToken(clientId, grant);
                main.post(() -> {
                    if (!closed && attempt == authorizationAttempt) {
                        if (!storeToken(accessToken)) { finish(Tr.t("Could not save GitHub authorization on this device.")); return; }
                        token = accessToken;
                        finish(Tr.t("GitHub connected on this device."));
                        notifyConnected();
                    }
                });
            } catch (GitHubVaultClient.Failure failure) {
                main.post(() -> {
                    if (attempt == authorizationAttempt) finish(failure.getMessage());
                });
            } catch (IOException | JSONException failure) {
                String reason;
                if (failure instanceof javax.net.ssl.SSLException) reason = Tr.t("Secure connection failed");
                else if (failure instanceof java.net.UnknownHostException) reason = Tr.t("GitHub DNS lookup failed");
                else if (failure instanceof java.net.SocketTimeoutException) reason = Tr.t("Connection to GitHub timed out");
                else if (failure instanceof java.net.ConnectException) reason = Tr.t("Could not connect to GitHub");
                else if (failure instanceof JSONException) reason = Tr.t("Unexpected response from GitHub");
                else reason = Tr.f("Network error (%s)", failure.getClass().getSimpleName());
                String stage = waitingForApproval ? Tr.t("waiting for approval") : Tr.t("requesting activation code");
                android.util.Log.w("NetcattyGitHub", "Authorization failed while " + stage
                        + "; error type: " + failure.getClass().getSimpleName());
                String message = Tr.f("%1$s (%2$s). Check the device network and try again.", reason, stage);
                main.post(() -> {
                    if (attempt == authorizationAttempt) finish(message);
                });
            } catch (InterruptedException cancelled) {
                Thread.currentThread().interrupt();
            }
            return null;
        });
        launch(task);
    }

    private void showActivation(String userCode) {
        TextView code = new TextView(activity);
        code.setText(userCode);
        code.setTextSize(30);
        code.setTypeface(android.graphics.Typeface.MONOSPACE, android.graphics.Typeface.BOLD);
        code.setTextColor(VaultStyle.text(activity));
        code.setGravity(android.view.Gravity.CENTER);
        code.setTextIsSelectable(true);
        int space = VaultStyle.dp(activity, 12);
        code.setPadding(space, space, space, space);
        code.setBackground(VaultStyle.background(activity, VaultStyle.control(activity), VaultStyle.border(activity), 10));
        VaultDialog activation = new VaultDialog.Builder(activity)
                .setTitle(Tr.t("Activate GitHub"))
                .setMessage(Tr.t("Open GitHub, sign in with the account used on your PC, and enter this code. "
                        + "Return here after approving access."))
                .setView(code)
                .setPositiveButton(Tr.t("Open GitHub"), null)
                .setNeutralButton(Tr.t("Copy code"), null)
                .setNegativeButton(Tr.t("Cancel"), (ignored, which) -> cancelAuthorization())
                .create();
        dialog = activation;
        activation.setOnCancelListener(ignored -> cancelAuthorization());
        activation.show();
        activation.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener(v -> {
            try {
                Intent browser = new Intent(Intent.ACTION_VIEW, Uri.parse(ACTIVATION))
                        .addCategory(Intent.CATEGORY_BROWSABLE)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                activity.startActivity(browser);
            } catch (ActivityNotFoundException | SecurityException unavailable) {
                activation.setMessage(Tr.f("Visit %1$s in a browser and enter %2$s.", ACTIVATION, userCode));
            }
        });
        activation.getButton(android.content.DialogInterface.BUTTON_NEUTRAL).setOnClickListener(v -> {
            ClipboardManager clipboard = activity.getSystemService(ClipboardManager.class);
            if (clipboard != null) clipboard.setPrimaryClip(ClipData.newPlainText(Tr.t("GitHub activation code"), userCode));
        });
        status.setText(Tr.t("Waiting for approval on GitHub…"));
    }

    private void notifyConnected() {
        android.app.NotificationManager manager = activity.getSystemService(android.app.NotificationManager.class);
        if (manager == null || !manager.areNotificationsEnabled()) return;
        if (android.os.Build.VERSION.SDK_INT >= 33
                && activity.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) return;
        manager.createNotificationChannel(new android.app.NotificationChannel(
                NOTIFICATION_CHANNEL, Tr.t("GitHub sign-in"), android.app.NotificationManager.IMPORTANCE_DEFAULT));
        Intent back = new Intent(activity, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
        android.app.PendingIntent pending = android.app.PendingIntent.getActivity(activity, 0, back,
                android.app.PendingIntent.FLAG_UPDATE_CURRENT | android.app.PendingIntent.FLAG_IMMUTABLE);
        android.app.Notification notification = new android.app.Notification.Builder(activity, NOTIFICATION_CHANNEL)
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle(Tr.t("GitHub connected"))
                .setContentText(Tr.t("Tap to return to Netcatty and download your vault."))
                .setContentIntent(pending)
                .setAutoCancel(true)
                .build();
        try {
            manager.notify(NOTIFICATION_ID, notification);
        } catch (SecurityException ignored) {
            // The user can still return manually if notification permission was revoked.
        }
    }

    private void cancelAuthorization() {
        if (running != null) {
            authorizationAttempt++;
            running.cancel(true);
            finish(Tr.t("GitHub sign-in cancelled."));
        }
    }

    private void requestPassphrase() {
        if (closed || blocked || isBusy() || token == null || dialog != null) return;
        prompt(Tr.t("Sync passphrase"), Tr.t("Enter the PC sync passphrase to download hosts, snippets and terminal settings."),
                Tr.t("Download"), this::startDownload);
    }

    private void startDownload(char[] passphrase) {
        if (closed || blocked || isBusy() || token == null || passphrase.length == 0) {
            if (passphrase.length == 0) status.setText(Tr.t("Enter the PC sync passphrase."));
            Arrays.fill(passphrase, '\0');
            return;
        }
        status.setText(Tr.t("Downloading the GitHub vault…"));
        String accessToken = token;
        FutureTask<Void> task = new FutureTask<Void>(() -> {
            try {
                String body = GitHubVaultClient.download(accessToken);
                if (Thread.currentThread().isInterrupted()) return null;
                String message = importer.save(body, passphrase);
                main.post(() -> finish(message));
            } catch (GitHubVaultClient.Failure failure) {
                main.post(() -> {
                    if (failure.unauthorized && accessToken.equals(token) && storeToken(null)) token = null;
                    finish(failure.getMessage());
                });
            } catch (GeneralSecurityException | JSONException failure) {
                main.post(() -> finish(Tr.t("Could not unlock the PC vault. Check the sync passphrase and try again.")));
            } catch (IOException failure) {
                main.post(() -> finish(Tr.t("Could not download or save the GitHub vault. Try again.")));
            } finally {
                Arrays.fill(passphrase, '\0');
            }
            return null;
        }) {
            @Override protected void done() {
                if (isCancelled()) Arrays.fill(passphrase, '\0');
            }
        };
        launch(task);
    }

    private interface Input {
        void accept(char[] value);
    }

    private void prompt(String title, String explanation, String action, Input handler) {
        EditText field = new EditText(activity);
        field.setSingleLine(true);
        field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        field.setSaveEnabled(false);
        field.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        VaultStyle.styleField(field);
        VaultDialog prompt = new VaultDialog.Builder(activity).setTitle(title).setMessage(explanation).setView(field)
                .setNegativeButton(Tr.t("Cancel"), null)
                .setPositiveButton(action, (ignored, which) -> {
                    char[] value = new char[field.length()];
                    field.getText().getChars(0, field.length(), value, 0);
                    field.getText().clear();
                    handler.accept(value);
                }).create();
        dialog = prompt;
        prompt.setOnDismissListener(ignored -> {
            field.getText().clear();
            if (dialog == prompt) dialog = null;
        });
        prompt.show();
    }

    private Button addButton(String label, Runnable action, boolean primary) {
        Button button = VaultStyle.button(activity, label, action, primary);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = VaultStyle.dp(activity, 8);
        view.addView(button, params);
        return button;
    }

    private void launch(FutureTask<Void> task) {
        running = task;
        updateButtons();
        worker.execute(task);
    }

    private void finish(String message) {
        if (closed || running == null) return;
        running = null;
        if (dialog != null) {
            dialog.dismiss();
            dialog = null;
        }
        status.setText(message);
        updateButtons();
    }

    private void updateButtons() {
        boolean enabled = !closed && !blocked && !isBusy();
        connect.setEnabled(enabled);
        connect.setText(token == null ? Tr.t("Connect GitHub") : Tr.t("Reconnect GitHub"));
        useToken.setEnabled(enabled);
        download.setEnabled(enabled && token != null);
        disconnect.setVisibility(token == null ? View.GONE : View.VISIBLE);
        disconnect.setEnabled(enabled);
    }

    @Override public void close() {
        android.app.NotificationManager manager = activity.getSystemService(android.app.NotificationManager.class);
        if (manager != null) manager.cancel(NOTIFICATION_ID);
        closed = true;
        token = null;
        if (running != null) running.cancel(true);
        if (dialog != null) dialog.dismiss();
        worker.shutdownNow();
        main.removeCallbacksAndMessages(null);
    }
}
