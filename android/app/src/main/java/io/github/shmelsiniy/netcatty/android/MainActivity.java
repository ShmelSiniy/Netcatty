package io.github.shmelsiniy.netcatty.android;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.util.Base64;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;

public final class MainActivity extends Activity {
    private static final String TERMINAL_URL = "file:///android_asset/terminal/index.html";
    private static final int BACKGROUND = Color.rgb(17, 22, 32);
    private static final int SECONDARY = Color.rgb(177, 191, 210);
    private static final int OUTPUT_BATCH_SIZE = 24 * 1024;
    private static final int OUTPUT_LIMIT = 1024 * 1024;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private LinearLayout root;
    private ScrollView formView;
    private LinearLayout terminalView;
    private WebView terminal;
    private TextView status;
    private EditText hostField;
    private EditText portField;
    private EditText userField;
    private EditText passwordField;
    private Button connectButton;
    private Button stopButton;
    private DriveAuthorization driveAuthorization;
    private DriveSyncPanel drivePanel;
    private SyncedDataStore desktopStore;
    private VaultMerge vaultMerge;
    private volatile JSONObject desktopData = new JSONObject();
    private volatile boolean hasNewDesktopData;
    private volatile boolean destroyed;
    private boolean syncing;
    private Connection connection;
    private AlertDialog trustDialog;
    private Runnable dismissTrust;
    private boolean terminalReady;
    private int columns = 80;
    private int rows = 24;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().setStatusBarColor(BACKGROUND);
        getWindow().setNavigationBarColor(BACKGROUND);
        root = column();
        root.setBackgroundColor(BACKGROUND);
        root.setPadding(dp(12), dp(6), dp(12), dp(4));

        LinearLayout toolbar = row();
        TextView title = label("Netcatty", 24);
        title.setTextColor(Color.WHITE);
        toolbar.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        stopButton = button("Disconnect", this::disconnect);
        stopButton.setVisibility(View.GONE);
        toolbar.addView(stopButton);
        root.addView(toolbar);
        status = label("SSH connections", 14);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        root.addView(status);
        desktopStore = new SyncedDataStore(this);
        vaultMerge = new VaultMerge(this);
        Thread loadDesktop = new Thread(() -> {
            JSONObject stored = desktopStore.load();
            ui.post(() -> {
                if (!destroyed && !hasNewDesktopData) desktopData = stored;
            });
        }, "load-desktop-settings");
        loadDesktop.start();
        buildForm();
        driveAuthorization = new DriveAuthorization(this, this::updateDriveStatus);
        setContentView(root);
        root.setFocusableInTouchMode(true);
        root.requestFocus();
    }

    private void buildForm() {
        formView = new ScrollView(this);
        formView.setFillViewport(true);
        LinearLayout form = column();
        form.setPadding(0, dp(12), 0, dp(12));
        formView.addView(form);
        root.addView(formView, new LinearLayout.LayoutParams(-1, 0, 1));

        form.addView(button("Saved hosts", this::showProfiles));
        form.addView(button("PC hosts", this::showDesktopProfiles));
        hostField = field(form, "Hostname or IP address",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        portField = field(form, "Port", InputType.TYPE_CLASS_NUMBER);
        portField.setText("22");
        userField = field(form, "Username",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        passwordField = field(form, "SSH password",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        passwordField.setSaveEnabled(false);
        passwordField.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_GO);
        passwordField.setOnEditorActionListener((view, action, event) -> {
            if (action != android.view.inputmethod.EditorInfo.IME_ACTION_GO) return false;
            startConnection();
            return true;
        });

        connectButton = button("Connect", this::startConnection);
        form.addView(connectButton);
        form.addView(button("Save host", this::saveProfile));
        form.addView(label("Saved hosts contain the address, port and username.", 13));

        form.addView(button("PC snippets", this::showDesktopSnippets));
        drivePanel = new DriveSyncPanel(this, new DriveSyncPanel.Listener() {
            @Override public void onConnect() {
                hideKeyboard();
                driveAuthorization.connect();
            }

            @Override public void onSync(char[] passphrase, boolean upload) {
                startDriveSync(passphrase, upload);
            }
        });
        form.addView(drivePanel.getView());
    }

    private void updateDriveStatus(String message, boolean busy, boolean connected) {
        if (syncing) {
            drivePanel.setSyncStatus(message, busy);
            if (!busy) {
                syncing = false;
                drivePanel.setAuthorizationStatus(connected ? "Google Drive connected."
                        : "Google Drive authorization is required to sync.", false, connected);
            }
        } else {
            drivePanel.setAuthorizationStatus(message, busy, connected);
        }
    }

    private void startDriveSync(char[] passphrase, boolean upload) {
        JSONArray local = upload ? profiles() : null;
        if (passphrase.length == 0 || (upload && local.length() == 0)) {
            Arrays.fill(passphrase, '\0');
            drivePanel.setSyncStatus(passphrase.length == 0 ? "Enter the PC sync passphrase."
                    : "Save at least one host before sending hosts to the PC.", false);
            return;
        }
        syncing = true;
        String actorId = syncActorId();
        driveAuthorization.authorize(new DriveAuthorization.Operation() {
            @Override public String run(String token) throws IOException, GeneralSecurityException {
                DriveVaultClient client = new DriveVaultClient(token);
                DriveVaultClient.Snapshot remote = client.download();
                JSONObject payload = DesktopVault.decrypt(remote.body, passphrase);
                try {
                    if (upload) return sendNewProfiles(client, remote, payload, local, actorId, passphrase);
                    return saveDesktopSnapshot(payload);
                } catch (JSONException malformed) {
                    throw new DriveVaultClient.SyncFailure("The desktop vault contains unsupported data.");
                }
            }

            @Override public void clear() {
                Arrays.fill(passphrase, '\0');
            }
        });
    }

    private String syncActorId() {
        String actor = getPreferences(MODE_PRIVATE).getString("sync_actor_id", null);
        if (actor == null) {
            actor = UUID.randomUUID().toString();
            getPreferences(MODE_PRIVATE).edit().putString("sync_actor_id", actor).apply();
        }
        return actor;
    }

    private String sendNewProfiles(DriveVaultClient client, DriveVaultClient.Snapshot remote,
                                   JSONObject payload, JSONArray local, String actorId, char[] passphrase)
            throws IOException, JSONException, GeneralSecurityException {
        JSONObject merged = vaultMerge.merge(payload, local, actorId);
        int added = merged.getInt("added");
        if (added == 0) return "All saved Android hosts already exist on the PC.";
        JSONObject metadata = new JSONObject(remote.body).getJSONObject("meta");
        String encrypted = DesktopVault.encrypt(merged.getJSONObject("payload"), metadata, passphrase, actorId);
        client.update(remote, encrypted, this::ensureActive);
        return "Sent " + added + " new SSH hosts. Sync Google Drive on the PC to receive them.";
    }

    private String saveDesktopSnapshot(JSONObject payload)
            throws JSONException, IOException, GeneralSecurityException {
        JSONArray hosts = DesktopVault.profiles(payload);
        JSONArray snippets = new JSONArray();
        JSONArray source = payload.optJSONArray("snippets");
        for (int i = 0; source != null && i < source.length(); i++) {
            JSONObject item = source.optJSONObject(i);
            if (item == null || "script".equals(item.optString("kind"))) continue;
            Object command = item.opt("command");
            if (command instanceof String && !((String) command).isEmpty()
                    && ((String) command).length() <= 65_536) {
                snippets.put(new JSONObject().put("label", item.optString("label", "Snippet"))
                        .put("command", command));
            }
        }
        JSONObject imported = new JSONObject().put("profiles", hosts).put("snippets", snippets)
                .put("terminal", DesktopVault.terminalSettings(payload));
        ensureActive();
        desktopStore.save(imported);
        hasNewDesktopData = true;
        ui.post(() -> {
            if (!destroyed) desktopData = imported;
        });
        return "Downloaded " + hosts.length() + " SSH hosts and " + snippets.length()
                + " snippets. Terminal settings updated.";
    }

    private void ensureActive() {
        if (destroyed) throw new IllegalStateException("Activity closed");
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (!driveAuthorization.onActivityResult(requestCode, resultCode, data)) {
            super.onActivityResult(requestCode, resultCode, data);
        }
    }

    private EditText field(LinearLayout form, String name, int type) {
        TextView label = label(name, 14);
        label.setPadding(0, dp(10), 0, 0);
        form.addView(label);
        EditText field = new EditText(this);
        field.setId(View.generateViewId());
        label.setLabelFor(field.getId());
        field.setSingleLine(true);
        field.setInputType(type);
        form.addView(field, new LinearLayout.LayoutParams(-1, -2));
        return field;
    }

    private Profile readProfile() {
        String host = hostField.getText().toString().trim();
        if (host.startsWith("[") && host.endsWith("]")) {
            host = host.substring(1, host.length() - 1);
        }
        String user = userField.getText().toString().trim();
        int port;
        try {
            port = Integer.parseInt(portField.getText().toString().trim());
        } catch (NumberFormatException ignored) {
            port = 0;
        }
        if (!host.matches("[A-Za-z0-9._:%-]+")) {
            hostField.setError("Enter a hostname or IP address");
            hostField.requestFocus();
            return null;
        }
        if (port < 1 || port > 65535) {
            portField.setError("Enter a port from 1 to 65535");
            portField.requestFocus();
            return null;
        }
        if (user.isEmpty() || user.matches(".*[\\p{Cntrl}].*")) {
            userField.setError("Enter a valid username");
            userField.requestFocus();
            return null;
        }
        return new Profile(host, port, user);
    }

    private JSONArray profiles() {
        String saved = getPreferences(MODE_PRIVATE).getString("ssh_profiles", "[]");
        try {
            return new JSONArray(saved);
        } catch (JSONException ignored) {
            return new JSONArray();
        }
    }

    private void storeProfiles(JSONArray profiles) {
        getPreferences(MODE_PRIVATE).edit().putString("ssh_profiles", profiles.toString()).apply();
    }

    private void saveProfile() {
        Profile profile = readProfile();
        if (profile == null) return;
        JSONArray list = profiles();
        try {
            for (int i = 0; i < list.length(); i++) {
                if (profile.matches(Profile.fromJson(list.getJSONObject(i)))) {
                    status.setText("Host already saved");
                    return;
                }
            }
            list.put(new JSONObject().put("host", profile.host).put("port", profile.port)
                    .put("user", profile.user));
            storeProfiles(list);
            status.setText("Host saved");
        } catch (JSONException ignored) {
            status.setText("Unable to save host");
        }
    }

    private void showProfiles() {
        JSONArray list = profiles();
        if (list.length() == 0) {
            new AlertDialog.Builder(this).setTitle("Saved hosts")
                    .setMessage("Enter a hostname, port and username, then tap Save host.")
                    .setPositiveButton("OK", null).show();
            return;
        }
        String[] names = new String[list.length()];
        Profile[] entries = new Profile[list.length()];
        try {
            for (int i = 0; i < entries.length; i++) {
                entries[i] = Profile.fromJson(list.getJSONObject(i));
                names[i] = entries[i].title();
            }
        } catch (JSONException ignored) {
            status.setText("Unable to read saved hosts");
            return;
        }
        new AlertDialog.Builder(this).setTitle("Saved hosts")
                .setItems(names, (dialog, index) -> chooseProfile(entries[index], list, index))
                .setNegativeButton("Cancel", null).show();
    }

    private void chooseProfile(Profile profile, JSONArray list, int index) {
        new AlertDialog.Builder(this).setTitle(profile.title())
                .setPositiveButton("Use host", (dialog, which) -> applyProfile(profile))
                .setNeutralButton("Remove", (dialog, which) -> {
                    list.remove(index);
                    storeProfiles(list);
                    status.setText("Host removed");
                })
                .setNegativeButton("Cancel", null).show();
    }

    private void applyProfile(Profile profile) {
        hostField.setText(profile.host);
        portField.setText(Integer.toString(profile.port));
        userField.setText(profile.user);
        passwordField.setText("");
        if (profile.user.isEmpty()) userField.requestFocus();
        else passwordField.requestFocus();
    }

    private void showDesktopProfiles() {
        JSONArray hosts = desktopData.optJSONArray("profiles");
        List<String> names = new ArrayList<>();
        List<Profile> options = new ArrayList<>();
        for (int i = 0; hosts != null && i < hosts.length(); i++) {
            JSONObject host = hosts.optJSONObject(i);
            if (host == null) continue;
            Profile option = new Profile(host.optString("hostname"), host.optInt("port", 22),
                    host.optString("username"));
            String name = host.optString("label", option.host);
            String group = host.optString("group");
            names.add((group.isEmpty() ? "" : group + " / ") + name + "\n" + option.title());
            options.add(option);
        }
        AlertDialog.Builder dialog = new AlertDialog.Builder(this).setTitle("PC hosts")
                .setNegativeButton("Close", null);
        if (options.isEmpty()) dialog.setMessage("Use Download from PC to import your SSH hosts.");
        else dialog.setItems(names.toArray(new String[0]), (window, index) -> applyProfile(options.get(index)));
        dialog.show();
    }

    private void showDesktopSnippets() {
        JSONArray snippets = desktopData.optJSONArray("snippets");
        List<String> labels = new ArrayList<>();
        List<String> commands = new ArrayList<>();
        for (int i = 0; snippets != null && i < snippets.length(); i++) {
            JSONObject snippet = snippets.optJSONObject(i);
            if (snippet == null) continue;
            labels.add(snippet.optString("label", "Snippet"));
            commands.add(snippet.optString("command"));
        }
        AlertDialog.Builder dialog = new AlertDialog.Builder(this).setTitle("PC snippets")
                .setNegativeButton("Close", null);
        if (labels.isEmpty()) dialog.setMessage("Use Download from PC to import saved snippets.");
        else dialog.setItems(labels.toArray(new String[0]), (window, index) ->
                new AlertDialog.Builder(this).setTitle(labels.get(index)).setMessage(commands.get(index))
                        .setNegativeButton("Cancel", null)
                        .setPositiveButton("Copy", (snippet, which) -> copySnippet(commands.get(index))).show());
        dialog.show();
    }

    private void copySnippet(String command) {
        ClipboardManager clipboard = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        ClipData clip = ClipData.newPlainText("Netcatty snippet", command);
        android.os.PersistableBundle extras = new android.os.PersistableBundle();
        extras.putBoolean("android.content.extra.IS_SENSITIVE", true);
        clip.getDescription().setExtras(extras);
        clipboard.setPrimaryClip(clip);
    }

    private void startConnection() {
        if (connection != null) return;
        Profile profile = readProfile();
        if (profile == null) return;
        String password = passwordField.getText().toString();
        passwordField.setText("");
        hideKeyboard();
        connectButton.setEnabled(false);
        connection = new Connection(profile, password);
        stopButton.setText("Disconnect");
        stopButton.setVisibility(View.VISIBLE);
        status.setText("Preparing terminal");
        showTerminal();
    }

    private void showTerminal() {
        formView.setVisibility(View.GONE);
        LinearLayout content = column();
        terminalView = content;
        root.addView(content, new LinearLayout.LayoutParams(-1, 0, 1));

        WebView web = new WebView(this);
        terminal = web;
        web.setBackgroundColor(BACKGROUND);
        web.getSettings().setJavaScriptEnabled(true);
        web.getSettings().setAllowFileAccess(false);
        web.getSettings().setAllowContentAccess(false);
        web.getSettings().setBlockNetworkLoads(true);
        web.addJavascriptInterface(new TerminalBridge(web), "NetcattyTerminal");
        web.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return !TERMINAL_URL.equals(request.getUrl().toString());
            }

            @Override public boolean onRenderProcessGone(WebView view,
                    android.webkit.RenderProcessGoneDetail detail) {
                if (terminal == view) {
                    disconnect();
                    status.setText("Terminal renderer closed");
                }
                return true;
            }
        });
        content.addView(web, new LinearLayout.LayoutParams(-1, 0, 1));

        web.loadUrl(TERMINAL_URL);
        ui.postDelayed(() -> {
            if (terminal == web && !terminalReady) {
                disconnect();
                status.setText("Unable to start the terminal renderer");
            }
        }, 12_000);
    }

    private void sendInput(String value) {
        Connection current = connection;
        if (current != null) current.session.write(value.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    private void hideKeyboard() {
        InputMethodManager keyboard = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        keyboard.hideSoftInputFromWindow(root.getWindowToken(), 0);
    }

    private void disconnect() {
        Connection old = connection;
        connection = null;
        if (dismissTrust != null) dismissTrust.run();
        if (old != null) {
            old.password = null;
            old.session.close();
        }
        hideKeyboard();
        removeTerminal();
        stopButton.setVisibility(View.GONE);
        formView.setVisibility(View.VISIBLE);
        connectButton.setEnabled(true);
        root.requestFocus();
        status.setText("Disconnected");
    }

    private void removeTerminal() {
        WebView old = terminal;
        terminal = null;
        terminalReady = false;
        if (terminalView != null) {
            root.removeView(terminalView);
            terminalView.removeAllViews();
            terminalView = null;
        }
        if (old != null) {
            old.removeJavascriptInterface("NetcattyTerminal");
            old.destroy();
        }
    }

    @Override public void onBackPressed() {
        if (connection != null || terminal != null) disconnect();
        else super.onBackPressed();
    }

    @Override protected void onDestroy() {
        destroyed = true;
        drivePanel.close();
        vaultMerge.close();
        driveAuthorization.close();
        disconnect();
        ui.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    private LinearLayout column() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private LinearLayout row() {
        LinearLayout layout = new LinearLayout(this);
        layout.setGravity(Gravity.CENTER_VERTICAL);
        return layout;
    }

    private TextView label(String name, int size) {
        TextView label = new TextView(this);
        label.setText(name);
        label.setTextSize(size);
        label.setTextColor(SECONDARY);
        return label;
    }

    private Button button(String text, Runnable action) {
        Button button = new Button(this);
        button.setText(text);
        button.setAllCaps(false);
        button.setOnClickListener(view -> action.run());
        return button;
    }

    private int dp(int count) {
        return Math.round(count * getResources().getDisplayMetrics().density);
    }

    public final class TerminalBridge {
        private final WebView owner;

        TerminalBridge(WebView owner) {
            this.owner = owner;
        }

        @JavascriptInterface public String preferences() {
            JSONObject settings = desktopData.optJSONObject("terminal");
            return settings == null ? "{}" : settings.toString();
        }

        @JavascriptInterface public void ready() {
            ui.post(() -> {
                if (terminal != owner || terminalReady || connection == null) return;
                terminalReady = true;
                Connection current = connection;
                String password = current.password;
                current.password = null;
                Profile profile = current.profile;
                status.setText("Connecting to " + profile.title());
                current.session.connect(profile.host, profile.port, profile.user, password, columns, rows);
            });
        }

        @JavascriptInterface public void input(String value) {
            ui.post(() -> {
                if (terminal == owner && terminalReady) sendInput(value);
            });
        }

        @JavascriptInterface public void resize(int width, int height) {
            ui.post(() -> {
                if (terminal != owner) return;
                columns = Math.max(2, Math.min(1000, width));
                rows = Math.max(1, Math.min(500, height));
                if (terminalReady && connection != null) connection.session.resize(columns, rows);
            });
        }

        @JavascriptInterface public void webViewTooOld() {
            ui.post(() -> {
                if (terminal != owner) return;
                disconnect();
                status.setText("Update Android System WebView to use the SSH terminal");
            });
        }
    }

    private final class Connection implements SshTerminalSession.Listener {
        final Profile profile;
        final SshTerminalSession session;
        String password;
        private final Object outputLock = new Object();
        private final ByteArrayOutputStream output = new ByteArrayOutputStream();
        private boolean flushPending;
        private boolean outputOverflow;
        private boolean shellConnected;

        Connection(Profile profile, String password) {
            this.profile = profile;
            this.password = password;
            session = new SshTerminalSession(new File(getFilesDir(), "ssh_host_pins"), this);
        }

        @Override public void onOutput(byte[] data) {
            synchronized (outputLock) {
                if (outputOverflow) return;
                if (data.length > OUTPUT_LIMIT - output.size()) {
                    outputOverflow = true;
                    ui.post(() -> {
                        if (connection != this) return;
                        disconnect();
                        status.setText("Disconnected because terminal output exceeded the buffer");
                    });
                    return;
                }
                output.write(data, 0, data.length);
                if (flushPending) return;
                flushPending = true;
            }
            ui.post(this::flushOutput);
        }

        private void flushOutput() {
            byte[] data;
            synchronized (outputLock) {
                data = output.toByteArray();
                output.reset();
                flushPending = false;
            }
            if (connection != this || terminal == null) return;
            for (int offset = 0; offset < data.length; offset += OUTPUT_BATCH_SIZE) {
                int length = Math.min(OUTPUT_BATCH_SIZE, data.length - offset);
                String encoded = Base64.encodeToString(data, offset, length, Base64.NO_WRAP);
                terminal.evaluateJavascript("window.netcattyWrite('" + encoded + "')", null);
            }
        }

        @Override public void onStatus(String message) {
            ui.post(() -> {
                if (connection != this) return;
                shellConnected = "Connected".equals(message);
                status.setText(shellConnected ? "Connected to " + profile.title() : message);
            });
        }

        @Override public boolean confirmHost(String message) {
            CountDownLatch answered = new CountDownLatch(1);
            AtomicBoolean trusted = new AtomicBoolean(false);
            ui.post(() -> {
                if (connection != this || isFinishing()) {
                    answered.countDown();
                    return;
                }
                trustDialog = new AlertDialog.Builder(MainActivity.this)
                        .setTitle("Verify SSH host key")
                        .setMessage(message)
                        .setNegativeButton("Cancel", null)
                        .setPositiveButton("Trust and connect", (dialog, which) -> trusted.set(true))
                        .create();
                dismissTrust = () -> trustDialog.dismiss();
                trustDialog.setOnDismissListener(dialog -> {
                    trustDialog = null;
                    dismissTrust = null;
                    answered.countDown();
                });
                trustDialog.show();
            });
            try {
                answered.await();
                return trusted.get();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return false;
            }
        }

        @Override public void onClosed() {
            ui.post(() -> {
                if (connection != this) return;
                password = null;
                connection = null;
                if (dismissTrust != null) dismissTrust.run();
                if (shellConnected) status.setText("SSH session ended");
                stopButton.setText("Close");
            });
        }
    }

    private static final class Profile {
        final String host;
        final int port;
        final String user;

        Profile(String host, int port, String user) {
            this.host = host;
            this.port = port;
            this.user = user;
        }

        boolean matches(Profile other) {
            return port == other.port && host.equals(other.host) && user.equals(other.user);
        }

        static Profile fromJson(JSONObject json) throws JSONException {
            return new Profile(json.getString("host"), json.getInt("port"), json.getString("user"));
        }

        String title() {
            String address = host.contains(":") ? "[" + host + "]" : host;
            return (user.isEmpty() ? "" : user + "@") + address + ":" + port;
        }
    }
}
