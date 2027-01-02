package io.github.shmelsiniy.netcatty.android;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.text.Editable;
import android.text.TextWatcher;
import android.text.TextUtils;
import android.util.Base64;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ImageView;
import android.widget.HorizontalScrollView;
import android.widget.ScrollView;
import android.widget.TextView;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;

public final class MainActivity extends Activity {
    private static final String SHOW_SETTINGS = "showSettings";
    private static final String TERMINAL_URL = "file:///android_asset/terminal/index.html";
    private static final int TERMINAL_BACKGROUND = 0xff0d1117;
    private static final int OUTPUT_BATCH_SIZE = 24 * 1024;
    private static final int OUTPUT_LIMIT = 1024 * 1024;
    private static final int HISTORY_LIMIT = 256 * 1024;
    private static final int REBUILD_LIMIT = 3;
    private static final long REBUILD_WINDOW_MS = 60_000;
    private boolean started;
    private int densityDpi;
    private float fontScale;

    private static final long RECONNECT_PATIENCE_MS = 20_000;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static MainActivity host;
    private static Context app;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private OrientationHold orientationHold;
    private TextView batteryState;
    private LinearLayout root;
    private AppUpdater updater;
    private enum Page { HOSTS, KEYCHAIN, SNIPPETS, WORKSPACES, CATTY, AI_SETTINGS, SETTINGS }
    private Page page = Page.HOSTS;
    private LinearLayout workspace;
    private TerminalDock dock;
    private android.view.ViewTreeObserver.OnGlobalLayoutListener keyboardWatcher;
    private boolean keyboardVisible;
    private int keyboardHeight;
    private static final Map<String, Connection> sessions = new LinkedHashMap<>();
    private static final Set<SshTerminalSession> closing = new HashSet<>();
    private static final int MAX_SESSIONS = 4;
    private static volatile Connection activeSession;
    private static Connection lastSession;
    private static boolean split;
    private static Connection splitPartner;
    private static boolean filesFront;
    private static Boolean filesWereBeside;
    private static float filesWeight = 0.42f;
    private SftpPanel filesPanel;
    private final LocalPickFlow localPicks = new LocalPickFlow(this, new LocalPickFlow.Host() {
        @Override public boolean holds(SftpClient client) { return MainActivity.holds(client); }
        @Override public void systemPick(SftpClient.Pick pick) { pickFiles(pick); }
    });
    private View filesDivider;
    private boolean restarting;
    private SshKeychain keychain;
    private AiPanel aiPanel;
    private WorkspacePanel workspacePanel;
    private LinearLayout hostList;
    private LinearLayout pageBody;
    private ScrollView formView;
    private TextView editorTitle;
    private Button removeHost;
    private int selectedLocalIndex = -1;
    private String selectedImportedId;
    private Profile editorProfile;
    private String editorHostName;
    private boolean editing;
    private boolean wideLayoutOnScreen;
    private String filter = "";
    private LinearLayout terminalView;
    private LinearLayout terminalStack;
    private LinearLayout terminalAi;
    private View aiDivider;
    private boolean aiOpen;
    private float aiWeight = 0.4f;
    private static float terminalsWeight = 0.5f;
    private boolean aiSideBySide;
    private boolean aiTyping;
    private boolean aiImeSeen;
    private boolean terminalSizeHeld;
    private int orientation;
    private View navigationView;
    private static boolean terminalsSideBySide;
    private View terminalsDivider;
    private TextView status;
    private StatsBar statsBar;
    private LinearLayout statusRow;
    private EditText hostField;
    private EditText portField;
    private EditText userField;
    private EditText passwordField;
    private android.widget.CheckBox rememberCredentials;
    private HostSecretStore hostSecrets;
    private VaultDialog approvalDialog;
    private Button connectButton;
    private GitHubSyncPanel githubPanel;
    private ObjectSyncPanel webdavPanel;
    private ObjectSyncPanel s3Panel;
    private SyncedDataStore desktopStore;
    private volatile JSONObject desktopData = new JSONObject();
    private volatile boolean hasNewDesktopData;
    private volatile boolean destroyed;

    @Override protected void attachBaseContext(Context base) {
        Lang.init(base);
        ThemePalette palette = Appearance.read(base)
                .palette(Appearance.night(base.getResources().getConfiguration()));
        VaultStyle.use(palette);
        Configuration override = new Configuration();
        int uiMode = base.getResources().getConfiguration().uiMode;
        override.uiMode = (uiMode & ~Configuration.UI_MODE_NIGHT_MASK)
                | (palette.dark ? Configuration.UI_MODE_NIGHT_YES : Configuration.UI_MODE_NIGHT_NO);
        super.attachBaseContext(base.createConfigurationContext(override));
    }

    private static final String BOOTSTRAP_NOTE = Tr.n("Auto mode: this terminal's shell is not verified yet. "
            + "Confirm this command once; it also marks this shell's prompt so further commands in this shell "
            + "run without confirmation. If you are inside a nested SSH/su/sudo shell, the prompt can only be "
            + "verified after you approve a command there.");

    /** Shows the command approval dialog and blocks until answered; true when the user chose Run. */
    private boolean askCommandApproval(String title, String command, String extra,
                                       java.util.function.BooleanSupplier active) throws InterruptedException {
        java.util.concurrent.CountDownLatch answered = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.atomic.AtomicBoolean allowed = new java.util.concurrent.atomic.AtomicBoolean();
        java.util.concurrent.atomic.AtomicReference<VaultDialog> dialog = new java.util.concurrent.atomic.AtomicReference<>();
        ui.post(() -> {
            if (!active.getAsBoolean() || isFinishing()) { answered.countDown(); return; }
            int lines = 1;
            for (int i = 0; i < command.length(); i++) if (command.charAt(i) == '\n') lines++;
            LinearLayout box = new LinearLayout(MainActivity.this);
            box.setOrientation(LinearLayout.VERTICAL);
            TextView header = VaultDialog.message(MainActivity.this,
                    lines == 1 ? Tr.f("%1$d line, %2$d characters", lines, command.length())
                            : Tr.f("%1$d lines, %2$d characters", lines, command.length()));
            box.addView(header);
            TextView body = new TextView(MainActivity.this);
            body.setTypeface(android.graphics.Typeface.MONOSPACE);
            body.setTextColor(VaultStyle.text(MainActivity.this));
            body.setTextIsSelectable(true);
            body.setText(command);
            body.setPadding(dp(10), dp(10), dp(10), dp(10));
            body.setBackground(VaultStyle.background(MainActivity.this, VaultStyle.control(MainActivity.this),
                    VaultStyle.border(MainActivity.this), 10));
            LinearLayout.LayoutParams bodyParams = new LinearLayout.LayoutParams(-1, -2);
            bodyParams.topMargin = dp(8);
            box.addView(body, bodyParams);
            TextView note = VaultDialog.message(MainActivity.this, (extra == null ? "" : extra + "\n\n")
                    + Tr.t("Runs in the current terminal. "
                    + "On shells without prompt integration, readiness is estimated. "
                    + "Check that the shell prompt is empty and no program is waiting for input. "
                    + "Scroll to the end to enable Run."));
            note.setPadding(0, dp(8), 0, 0);
            box.addView(note);
            ScrollView scroller = new ScrollView(MainActivity.this);
            scroller.addView(box);
            VaultDialog prompt = new VaultDialog.Builder(MainActivity.this)
                    .setTitle(title)
                    .setView(scroller)
                    .setNegativeButton(Tr.t("Deny"), (d, which) -> answered.countDown())
                    .setPositiveButton(Tr.t("Run"), (d, which) -> { allowed.set(true); answered.countDown(); })
                    .setOnCancelListener(d -> answered.countDown()).create();
            prompt.setOnShowListener(d -> {
                android.widget.Button run = prompt.getButton(android.content.DialogInterface.BUTTON_POSITIVE);
                run.setEnabled(false);
                Runnable check = () -> {
                    if (scroller.getHeight() > 0 && box.getHeight() > 0 && !scroller.canScrollVertically(1)) {
                        run.setEnabled(true);
                    }
                };
                scroller.getViewTreeObserver().addOnScrollChangedListener(check::run);
                scroller.getViewTreeObserver().addOnGlobalLayoutListener(check::run);
                scroller.post(check);
            });
            dialog.set(prompt);
            approvalDialog = prompt;
            prompt.show();
        });
        try {
            while (!answered.await(100, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                if (!active.getAsBoolean() || Thread.currentThread().isInterrupted()) throw new InterruptedException();
            }
        } finally {
            ui.post(() -> { VaultDialog prompt = dialog.get(); if (prompt != null) prompt.dismiss(); });
        }
        return allowed.get();
    }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        app = getApplicationContext();
        if (host != null && host != this) host.detachSessions();
        host = this;
        orientationHold = new OrientationHold(this);
        orientationHold.restore(state);
        orientation = getResources().getConfiguration().orientation;
        densityDpi = getResources().getConfiguration().densityDpi;
        fontScale = getResources().getConfiguration().fontScale;
        boolean landscape = orientation == Configuration.ORIENTATION_LANDSCAPE;
        aiSideBySide = landscape;
        if (sessions.isEmpty()) terminalsSideBySide = landscape;
        if (state != null && state.getBoolean(SHOW_SETTINGS)) page = Page.SETTINGS;
        root = column();
        root.setBackgroundColor(VaultStyle.backgroundColor(this));

        statusRow = row();
        status = label("", 12);
        status.setPadding(dp(12), dp(4), dp(8), dp(4));
        status.setSingleLine(true);
        status.setEllipsize(TextUtils.TruncateAt.END);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        statusRow.addView(status, new LinearLayout.LayoutParams(dp(190), -2));
        HorizontalScrollView statsScroll = new HorizontalScrollView(this);
        statsScroll.setHorizontalScrollBarEnabled(false);
        statsBar = new StatsBar(this);
        statsScroll.addView(statsBar, new android.widget.FrameLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT));
        statusRow.addView(statsScroll, new LinearLayout.LayoutParams(0, -2, 1));
        root.addView(statusRow, insetParams(-2, 0, 0));
        statusRow.setVisibility(View.GONE);
        status.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence value, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence value, int start, int before, int count) {
                refreshStatusRow();
            }
            @Override public void afterTextChanged(Editable value) {}
        });
        workspace = row();
        root.addView(workspace, insetParams(0, 1, dp(6)));
        terminalStack = column();
        root.addView(terminalStack, insetParams(0, 1, 0));
        dock = new TerminalDock(this, dockListener());
        dock.setVisibility(View.GONE);
        root.addView(dock, new LinearLayout.LayoutParams(-1, -2));
        terminalAi = column();
        terminalStack.addView(terminalAi, new LinearLayout.LayoutParams(-1, 0, aiWeight));
        aiDivider = new View(this);
        aiDivider.setBackgroundColor(VaultStyle.divider(this));
        aiDivider.setContentDescription(Tr.t("Drag to resize AI"));
        terminalStack.addView(aiDivider, new LinearLayout.LayoutParams(-1, dp(12)));
        aiDivider.setOnTouchListener((view, event) -> {
            switch (event.getActionMasked()) {
                case android.view.MotionEvent.ACTION_DOWN: return true;
                case android.view.MotionEvent.ACTION_MOVE:
                    int[] location = new int[2];
                    terminalStack.getLocationOnScreen(location);
                    int extent = aiSideBySide ? terminalStack.getWidth() - aiDivider.getWidth()
                            : terminalStack.getHeight() - aiDivider.getHeight();
                    float position = aiSideBySide ? event.getRawX() - location[0] : event.getRawY() - location[1];
                    if (extent > 0) {
                        aiWeight = Math.max(0.2f, Math.min(0.8f, position / extent));
                        updateAiSplit();
                    }
                    return true;
                case android.view.MotionEvent.ACTION_UP: view.performClick(); return true;
                case android.view.MotionEvent.ACTION_CANCEL: return true;
                default: return false;
            }
        });
        terminalView = row();
        terminalView.setBackgroundColor(TERMINAL_BACKGROUND);
        terminalStack.addView(terminalView, new LinearLayout.LayoutParams(-1, 0, 1));
        terminalsDivider = new View(this);
        terminalsDivider.setBackgroundColor(VaultStyle.divider(this));
        terminalsDivider.setContentDescription(Tr.t("Drag to resize terminal split"));
        terminalsDivider.setOnTouchListener((view, event) -> {
            switch (event.getActionMasked()) {
                case android.view.MotionEvent.ACTION_DOWN: return true;
                case android.view.MotionEvent.ACTION_MOVE:
                    int[] location = new int[2];
                    terminalView.getLocationOnScreen(location);
                    int extent = terminalsSideBySide ? terminalView.getWidth() - view.getWidth()
                            : terminalView.getHeight() - view.getHeight();
                    float position = terminalsSideBySide ? event.getRawX() - location[0] : event.getRawY() - location[1];
                    if (extent > 0) {
                        terminalsWeight = Math.max(0.2f, Math.min(0.8f, position / extent));
                        applyTerminalSplitSizes();
                    }
                    return true;
                case android.view.MotionEvent.ACTION_UP: view.performClick(); return true;
                case android.view.MotionEvent.ACTION_CANCEL: return true;
                default: return false;
            }
        });
        filesDivider = new View(this);
        filesDivider.setBackgroundColor(VaultStyle.divider(this));
        filesDivider.setContentDescription(Tr.t("Drag to resize files"));
        filesDivider.setVisibility(View.GONE);
        terminalStack.addView(filesDivider, new LinearLayout.LayoutParams(dp(12), -1));
        filesDivider.setOnTouchListener((view, event) -> {
            switch (event.getActionMasked()) {
                case android.view.MotionEvent.ACTION_DOWN: return true;
                case android.view.MotionEvent.ACTION_MOVE:
                    int[] location = new int[2];
                    terminalStack.getLocationOnScreen(location);
                    int extent = terminalStack.getWidth() - view.getWidth();
                    if (extent > 0) {
                        filesWeight = Math.max(0.25f, Math.min(0.7f, 1f - (event.getRawX() - location[0]) / extent));
                        updateAiSplit();
                    }
                    return true;
                case android.view.MotionEvent.ACTION_UP: view.performClick(); return true;
                case android.view.MotionEvent.ACTION_CANCEL: return true;
                default: return false;
            }
        });
        filesPanel = new SftpPanel(this, new SftpPanel.Host() {
            @Override public void pick(SftpClient.Pick pick) { localPicks.start(pick); }
            @Override public void closeFiles() {
                if (activeSession != null) MainActivity.this.closeFiles(activeSession);
            }
        });
        filesPanel.setVisibility(View.GONE);
        terminalStack.addView(filesPanel, new LinearLayout.LayoutParams(0, -1, filesWeight));
        keychain = new SshKeychain(this);
        hostSecrets = new HostSecretStore(this);
        aiPanel = new AiPanel(this, this::insertAgentCommand, new AiPanel.TerminalContext() {
            @Override public void capture(java.util.function.BiConsumer<String, String> callback) {
                Connection item = activeSession;
                if (item == null || !item.pageLive || !item.ownsWeb() || item.ended || !item.shellConnected) {
                    callback.accept(null, null);
                    return;
                }
                item.requestAiContext(value -> {
                    if (!item.ownsWeb() || item.ended || !item.shellConnected) {
                        callback.accept(null, null);
                        return;
                    }
                    callback.accept(item.id, value);
                });
            }
            @Override public AgentLoop.Actions bind(String sessionId, String context,
                    java.util.function.BooleanSupplier cancelled, java.util.function.Consumer<String> progress,
                    java.util.function.Consumer<String> ticker) {
                Connection item = sessions.get(sessionId);
                return new AgentLoop.Actions() {
                    @Override public boolean isActive() {
                        return !cancelled.getAsBoolean();
                    }
                    private boolean alive() {
                        return item != null && !item.ended && item.shellConnected;
                    }
                    @Override public String readContext() throws Exception {
                        if (!isActive() || !alive()) throw new IOException("Session is no longer active.");
                        java.util.concurrent.CountDownLatch completed = new java.util.concurrent.CountDownLatch(1);
                        java.util.concurrent.atomic.AtomicReference<String> result = new java.util.concurrent.atomic.AtomicReference<>();
                        ui.post(() -> {
                            if (!isActive() || !alive() || !item.ownsWeb()) { completed.countDown(); return; }
                            item.requestAiContext(value -> {
                                if (isActive() && alive() && value != null) result.set(value);
                                completed.countDown();
                            });
                        });
                        long deadline = android.os.SystemClock.elapsedRealtime() + 5000;
                        while (!completed.await(100, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                            if (!isActive() || Thread.currentThread().isInterrupted()) throw new InterruptedException();
                            if (android.os.SystemClock.elapsedRealtime() >= deadline) throw new IOException("Terminal context timed out.");
                        }
                        if (!isActive() || result.get() == null) throw new IOException("Terminal context unavailable.");
                        return result.get();
                    }
                    private boolean approve(String command, String extra) throws Exception {
                        String note = activeSession == item ? extra
                                : Tr.t("This terminal is not the one on screen now.") + (extra == null ? "" : "\n\n" + extra);
                        boolean allowed;
                        try {
                            allowed = askCommandApproval(Tr.f("Run on %s", item.hostLabel()), command, note,
                                    () -> isActive() && alive());
                        } catch (InterruptedException stopped) {
                            if (isActive() && !alive() && !Thread.currentThread().isInterrupted()) {
                                throw new AgentLoop.SessionClosed();
                            }
                            throw stopped;
                        }
                        if (!alive()) throw new AgentLoop.SessionClosed();
                        return allowed;
                    }
                    private String run(String command, boolean likelyPrompt) throws Exception {
                        return item.session.executeAgentInPty(command, this::isActive, likelyPrompt,
                                seconds -> ticker.accept(Tr.f("Command is running\u2026 %1$d:%2$02d",
                                        seconds / 60, seconds % 60)));
                    }
                    @Override public String execute(String command, boolean requireApproval) throws Exception {
                        if (!isActive()) throw new InterruptedException();
                        if (!alive()) throw new AgentLoop.SessionClosed();
                        if (requireApproval && !approve(command, null)) return null;
                        if (!isActive() || Thread.currentThread().isInterrupted()) throw new InterruptedException();
                        progress.accept(Tr.f("Preparing command for %1$s: %2$s", item.title(), command));
                        String result;
                        try {
                            try {
                                result = run(command, requireApproval);
                            } catch (AgentLoop.BootstrapRequired unverified) {
                                if (!approve(command, Tr.t(BOOTSTRAP_NOTE))) return null;
                                if (!isActive() || Thread.currentThread().isInterrupted()) throw new InterruptedException();
                                result = run(command, true);
                            }
                        } catch (AgentLoop.CommandInterrupted unfinished) {
                            progress.accept(Tr.f("Command on %s did not finish normally:", item.title())
                                    + "\n" + unfinished.getMessage());
                            throw unfinished;
                        }
                        if (!isActive() || Thread.currentThread().isInterrupted()) throw new InterruptedException();
                        progress.accept(Tr.f("Result from %s:", item.title()) + "\n" + result);
                        return result;
                    }
                };
            }
        });
        aiPanel.setPromptListener(() -> {
            aiImeSeen = false;
            ui.post(this::updateAiTyping);
        });
        workspacePanel = new WorkspacePanel(this, new WorkspacePanel.Listener() {
            @Override public void onOpen(String id) { showSession(sessions.get(id)); }
            @Override public void onClose(String id) {
                Connection item = sessions.get(id);
                if (item != null) requestClose(item);
            }
            @Override public void onOpenHosts() {
                page = Page.HOSTS;
                editing = false;
                renderWorkspace();
            }
        });

        desktopStore = new SyncedDataStore(this);
        Thread loadDesktop = new Thread(() -> {
            JSONObject stored = desktopStore.load();
            ui.post(() -> {
                if (!destroyed && !hasNewDesktopData) {
                    desktopData = stored;
                    refreshVisibleData();
                }
            });
        }, "load-desktop-settings");
        loadDesktop.start();
        buildForm();
        githubPanel = new GitHubSyncPanel(this,
                (body, passphrase) -> saveDesktopSnapshot(DesktopVault.decrypt(body, passphrase)));
        webdavPanel = new ObjectSyncPanel(this, false,
                (body, passphrase) -> saveDesktopSnapshot(DesktopVault.decrypt(body, passphrase)));
        s3Panel = new ObjectSyncPanel(this, true,
                (body, passphrase) -> saveDesktopSnapshot(DesktopVault.decrypt(body, passphrase)));
        Object retained = getLastNonConfigurationInstance();
        if (retained instanceof RetainedSync) {
            RetainedSync sync = (RetainedSync) retained;
            githubPanel.restoreToken(sync.githubToken);
            sync.githubToken = null;
            webdavPanel.restoreValues(sync.webdav);
            s3Panel.restoreValues(sync.s3);
        }
        renderWorkspace();
        adaptFiles();
        updateSessionViews();
        setContentView(root);
        adoptSessions();
        VaultStyle.applyWindow(getWindow());
        root.setFocusableInTouchMode(true);
        root.requestFocus();
        keyboardWatcher = this::watchKeyboard;
        root.getViewTreeObserver().addOnGlobalLayoutListener(keyboardWatcher);
        updater = new AppUpdater(this);
        if (state == null) updater.check(false);
    }

    private void buildForm() {
        formView = new ScrollView(this);
        formView.setFillViewport(true);
        LinearLayout form = column();
        form.setPadding(dp(16), dp(14), dp(16), dp(16));
        formView.addView(form);
        LinearLayout heading = row();
        editorTitle = heading(Tr.t("New Host"));
        heading.addView(editorTitle, new LinearLayout.LayoutParams(0, -2, 1));
        heading.addView(button(Tr.t("Close"), () -> {
            hideKeyboard();
            passwordField.setText("");
            editing = false;
            renderWorkspace();
        }));
        form.addView(heading);

        hostField = field(form, Tr.t("Hostname or IP address"),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        portField = field(form, Tr.t("Port"), InputType.TYPE_CLASS_NUMBER);
        portField.setText("22");
        userField = field(form, Tr.t("Username"),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        passwordField = field(form, Tr.t("SSH password"),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        passwordField.setSaveEnabled(false);
        form.addView(keychain.selector(passwordField));
        rememberCredentials = new android.widget.CheckBox(this);
        rememberCredentials.setText(Tr.t("Remember credentials for this host"));
        rememberCredentials.setTextColor(VaultStyle.text(this));
        VaultStyle.styleCheckBox(rememberCredentials);
        rememberCredentials.setMinHeight(dp(48));
        form.addView(rememberCredentials);
        TextWatcher identityWatcher = new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence value, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence value, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable value) {
                refreshSecretHint();
            }
        };
        hostField.addTextChangedListener(identityWatcher);
        portField.addTextChangedListener(identityWatcher);
        userField.addTextChangedListener(identityWatcher);
        rememberCredentials.setOnCheckedChangeListener((view, checked) -> refreshSecretHint());
        keychain.onSelectionChanged(this::refreshSecretHint);
        passwordField.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_GO);
        passwordField.setOnEditorActionListener((view, action, event) -> {
            if (action != android.view.inputmethod.EditorInfo.IME_ACTION_GO) return false;
            startConnection();
            return true;
        });

        LinearLayout actions = row();
        actions.setPadding(0, dp(12), 0, 0);
        connectButton = primaryButton(Tr.t("Connect"), this::startConnection);
        actions.addView(connectButton);
        actions.addView(button(Tr.t("Save host"), this::saveProfile));
        form.addView(actions);
        removeHost = button(Tr.t("Remove saved host"), this::removeSelectedProfile);
        VaultStyle.makeDestructive(removeHost);
        removeHost.setVisibility(View.GONE);
        form.addView(removeHost);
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
        // An explicit download restores imported hosts that were removed locally.
        java.util.Set<String> hidden = hiddenImportedHosts();
        for (int i = 0; i < hosts.length(); i++) {
            JSONObject host = hosts.optJSONObject(i);
            if (host != null) hidden.remove(host.optString("id"));
        }
        getPreferences(MODE_PRIVATE).edit().putStringSet("hidden_imported_hosts", hidden).apply();
        hasNewDesktopData = true;
        ui.post(() -> {
            if (!destroyed) {
                desktopData = imported;
                refreshVisibleData();
            }
        });
        return Tr.f("Downloaded %1$d SSH hosts and %2$d snippets. Terminal settings updated.",
                hosts.length(), snippets.length());
    }

    private void ensureActive() {
        if (destroyed) throw new IllegalStateException("Activity closed");
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (keychain.onActivityResult(requestCode, resultCode, data)) return;
        if (requestCode == SftpClient.PICK_ACCESS) {
            localPicks.returned();
            return;
        }
        if (requestCode >= SftpClient.PICK_UPLOAD && requestCode <= SftpClient.PICK_ACCESS) {
            filesPicked(requestCode, resultCode, data);
            return;
        }
        super.onActivityResult(requestCode, resultCode, data);
    }

    private boolean filesBeside() {
        return wideWorkspace() && getResources().getConfiguration().smallestScreenWidthDp >= 600;
    }

    private void adaptFiles() {
        boolean beside = filesBeside();
        if (filesWereBeside != null && filesWereBeside != beside) {
            Connection item = activeSession;
            filesFront = !beside && item != null && item.filesOpen && !aiOpen;
        }
        filesWereBeside = beside;
    }

    private void toggleFiles() {
        Connection item = activeSession;
        if (item == null) return;
        boolean beside = filesBeside();
        if (beside && item.filesOpen && !aiOpen) {
            closeFiles(item);
            return;
        }
        if (aiOpen) {
            aiOpen = false;
            detach(aiPanel.getView());
            renderWorkspace();
        }
        item.filesOpen = true;
        if (item.files == null) item.files = new SftpClient(app);
        if (item.shellConnected && !item.ended) item.files.connect(item.session);
        filesFront = !beside;
        dock.closePanel();
        hideKeyboard();
        updateSessionViews();
    }

    private void showFiles(Connection item) {
        if (item == null || !item.filesOpen) return;
        if (aiOpen) {
            aiOpen = false;
            detach(aiPanel.getView());
            renderWorkspace();
        }
        showSession(item, false);
        filesFront = !filesBeside();
        dock.closePanel();
        hideKeyboard();
        updateSessionViews();
    }

    private void closeFiles(Connection item) {
        item.filesOpen = false;
        if (activeSession == item) filesFront = false;
        updateSessionViews();
    }

    private static boolean holds(SftpClient client) {
        for (Connection item : sessions.values()) {
            if (client != null && item.files == client) return true;
        }
        return false;
    }

    /** The system pickers, which run in another app. */
    private void pickFiles(SftpClient.Pick pick) {
        Intent intent;
        if (pick.code == SftpClient.PICK_UPLOAD) {
            intent = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("*/*").putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        } else if (pick.code == SftpClient.PICK_SAVE) {
            String name = pick.retry != null ? pick.retry.name : pick.items.get(0).name;
            intent = new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("application/octet-stream").putExtra(Intent.EXTRA_TITLE, SftpPaths.localName(name));
        } else {
            // PICK_TREE and PICK_FOLDER.
            intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        }
        SftpClient.pending = pick;
        try {
            startActivityForResult(intent, pick.code);
        } catch (android.content.ActivityNotFoundException unavailable) {
            SftpClient.pending = null;
            pick.client.notice = Tr.t("No file picker is available.");
            if (pick.client.listener != null) pick.client.listener.run();
        }
    }

    private boolean pickedDocument(android.net.Uri uri) {
        return uri != null && "content".equals(uri.getScheme()) && uri.getAuthority() != null
                && !uri.getAuthority().startsWith(getPackageName());
    }

    private void filesPicked(int requestCode, int resultCode, Intent data) {
        SftpClient.Pick pick = SftpClient.pending;
        SftpClient.pending = null;
        if (resultCode != RESULT_OK || data == null) return;
        android.net.Uri chosen = data.getData();
        if (pick == null || !holds(pick.client) || pick.code != requestCode) {
            if (requestCode == SftpClient.PICK_SAVE && pickedDocument(chosen)) {
                android.content.ContentResolver resolver = app.getContentResolver();
                new Thread(() -> SftpClient.removeIfEmpty(resolver, chosen), "sftp-discard").start();
            }
            return;
        }
        if (requestCode == SftpClient.PICK_UPLOAD) {
            List<android.net.Uri> sources = new ArrayList<>();
            ClipData clip = data.getClipData();
            if (clip != null) {
                for (int i = 0; i < clip.getItemCount(); i++) {
                    if (clip.getItemAt(i).getUri() != null) sources.add(clip.getItemAt(i).getUri());
                }
            } else if (chosen != null) {
                sources.add(chosen);
            }
            pick.client.upload(sources, pick.directory);
        } else if (!pickedDocument(chosen)) {
            return;
        } else if (requestCode == SftpClient.PICK_FOLDER) {
            pick.client.uploadTree(chosen, pick.directory);
        } else if (requestCode == SftpClient.PICK_TREE) {
            pick.client.downloadTree(pick.directory, pick.items, chosen);
        } else if (pick.retry != null) {
            pick.client.retryInto(pick.retry, chosen);
        } else {
            pick.client.download(pick.directory, pick.items.get(0), chosen);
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
        VaultStyle.styleField(field);
        form.addView(field, new LinearLayout.LayoutParams(-1, -2));
        return field;
    }

    private Profile typedProfile() {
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
        return new Profile(host, port, user);
    }

    private Profile readProfile() {
        Profile profile = typedProfile();
        String host = profile.host;
        String user = profile.user;
        int port = profile.port;
        if (!host.matches("[A-Za-z0-9._:%-]+")) {
            hostField.setError(Tr.t("Enter a hostname or IP address"));
            hostField.requestFocus();
            return null;
        }
        if (port < 1 || port > 65535) {
            portField.setError(Tr.t("Enter a port from 1 to 65535"));
            portField.requestFocus();
            return null;
        }
        if (user.isEmpty() || user.matches(".*[\\p{Cntrl}].*")) {
            userField.setError(Tr.t("Enter a valid username"));
            userField.requestFocus();
            return null;
        }
        return profile;
    }

    private void refreshSecretHint() {
        String hint = "";
        if (rememberCredentials.isChecked() && !keychain.isSavedKeyUnavailable()
                && hostSecrets.find(keyPreference(typedProfile()), keychain.selectedKeyId()) != null) {
            hint = Tr.t("Saved \u2014 leave empty to use it");
        }
        passwordField.setHint(hint);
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
                if (i != selectedLocalIndex && profile.matches(Profile.fromJson(list.getJSONObject(i)))) {
                    status.setText(Tr.t("Host already saved"));
                    return;
                }
            }
            JSONObject replaced = selectedLocalIndex >= 0 ? list.optJSONObject(selectedLocalIndex) : null;
            Profile previous = replaced == null ? null : Profile.fromJson(replaced);
            if (!rememberCredentialsFor(profile)) return;
            JSONObject entry = new JSONObject().put("host", profile.host)
                    .put("port", profile.port).put("user", profile.user);
            if (selectedLocalIndex >= 0) list.put(selectedLocalIndex, entry);
            else list.put(entry);
            storeProfiles(list);
            if (previous != null && !keyPreference(previous).equals(keyPreference(profile))) {
                forgetCredentials(previous);
            }
            status.setText(Tr.t("Host saved"));
            editing = false;
            passwordField.setText("");
            hideKeyboard();
            renderWorkspace();
        } catch (JSONException ignored) {
            status.setText(Tr.t("Unable to save host"));
        }
    }

    private boolean wideWorkspace() {
        return getResources().getConfiguration().screenWidthDp >= 720;
    }

    @Override public void onConfigurationChanged(Configuration configuration) {
        super.onConfigurationChanged(configuration);
        VaultStyle.applyWindow(getWindow());
        boolean rescaled = configuration.densityDpi != densityDpi || configuration.fontScale != fontScale;
        densityDpi = configuration.densityDpi;
        fontScale = configuration.fontScale;
        if (configuration.orientation != orientation) {
            orientation = configuration.orientation;
            aiSideBySide = orientation == Configuration.ORIENTATION_LANDSCAPE;
        }
        adaptFiles();
        if (rescaled || wideWorkspace() != wideLayoutOnScreen) {
            boolean typed = aiPanel.promptFocused();
            boolean keyboard = keyboardVisible;
            renderWorkspace();
            if (typed) aiPanel.focusPrompt(keyboard);
        }
        updateSessionViews();
        followSystemTheme();
    }

    private static final class RetainedSync {
        String githubToken;
        String[] webdav;
        String[] s3;
    }

    @Override public Object onRetainNonConfigurationInstance() {
        RetainedSync retained = new RetainedSync();
        retained.githubToken = githubPanel.retainToken();
        retained.webdav = webdavPanel.retainValues();
        retained.s3 = s3Panel.retainValues();
        return retained;
    }

    private void showAbout() {
        new VaultDialog.Builder(this)
                .setTitle(Tr.t("About Netcatty"))
                .setMessage(Tr.f("Netcatty for Android\nVersion %s", BuildConfig.VERSION_NAME)
                        + "\n\nGitHub\nhttps://github.com/ShmelSiniy/Netcatty")
                .setNegativeButton(Tr.t("Close"), null)
                .setPositiveButton(Tr.t("Open GitHub"), (dialog, which) -> {
                    try {
                        startActivity(new Intent(Intent.ACTION_VIEW,
                                android.net.Uri.parse("https://github.com/ShmelSiniy/Netcatty")));
                    } catch (android.content.ActivityNotFoundException failure) {
                        status.setText(Tr.t("No browser available."));
                    }
                }).show();
    }

    private boolean syncBusy() {
        return githubPanel.isBusy() || webdavPanel.isBusy() || s3Panel.isBusy();
    }

    private void restartApp(Runnable write, String title, String message, String action) {
        if (syncBusy()) {
            new VaultDialog.Builder(this).setMessage(Tr.t("Wait for sync to finish before changing this setting."))
                    .setPositiveButton(Tr.t("OK"), null)
                    .show();
            return;
        }
        Runnable apply = () -> {
            write.run();
            restarting = true;
            for (Connection item : new ArrayList<>(sessions.values())) closeSession(item);
            recreate();
        };
        if (sessions.isEmpty()) {
            apply.run();
        } else {
            new VaultDialog.Builder(this).setTitle(title)
                    .setMessage(message)
                    .setNegativeButton(Tr.t("Cancel"), null)
                    .setPositiveButton(action, (dialog, choice) -> apply.run())
                    .show();
        }
    }

    private void followSystemTheme() {
        if (destroyed || isFinishing() || !sessions.isEmpty() || syncBusy()) return;
        ThemePalette next = Appearance.read(this)
                .palette(Appearance.night(android.content.res.Resources.getSystem().getConfiguration()));
        if (!next.signature().equals(VaultStyle.current().signature())) recreate();
    }

    private AppearancePanel.Host appearanceHost() {
        return new AppearancePanel.Host() {
            @Override public void restart(Runnable write, String title, String message, String action) {
                restartApp(write, title, message, action);
            }
            @Override public void refresh() { renderWorkspace(); }
            @Override public void terminalFontSizeChanged(int size) {
                for (Connection item : sessions.values()) {
                    if (item.ownsWeb()) item.web.evaluateJavascript(
                            "window.netcattySetFontSize && window.netcattySetFontSize(" + size + ")", null);
                }
            }
            @Override public void terminalThemeChanged(String id) {
                for (Connection item : sessions.values()) {
                    if (item.ownsWeb()) item.web.evaluateJavascript(
                            "window.netcattySetTheme && window.netcattySetTheme(" + JSONObject.quote(id) + ")", null);
                }
            }
        };
    }

    @Override protected void onStart() {
        super.onStart();
        started = true;
        orientationHold.start();
        if (host != this) return;
        for (Connection item : sessions.values()) item.session.setBackground(false);
        for (Connection item : new ArrayList<>(sessions.values())) item.rebuildWeb();
        resumeSessions();
    }

    @Override protected void onPause() {
        orientationHold.pause();
        super.onPause();
    }

    @Override protected void onStop() {
        started = false;
        orientationHold.stop();
        if (host == this && !isChangingConfigurations()) {
            for (Connection item : sessions.values()) item.session.setBackground(true);
        }
        super.onStop();
    }

    @Override protected void onResume() {
        super.onResume();
        if (updater != null) updater.onResume();
        showBatteryState();
    }

    @Override public void onMultiWindowModeChanged(boolean multiWindow, Configuration configuration) {
        super.onMultiWindowModeChanged(multiWindow, configuration);
        if (multiWindow) orientationHold.release();
    }

    private void showBatteryState() {
        if (batteryState == null) return;
        android.os.PowerManager power = getSystemService(android.os.PowerManager.class);
        batteryState.setText(power.isIgnoringBatteryOptimizations(getPackageName())
                ? Tr.t("Battery optimization exemption: allowed")
                : Tr.t("Battery optimization exemption: not allowed"));
    }

    @android.annotation.SuppressLint("BatteryLife")
    private void openBatterySettings() {
        android.net.Uri self = android.net.Uri.fromParts("package", getPackageName(), null);
        List<Intent> screens = new ArrayList<>();
        if (!getSystemService(android.os.PowerManager.class).isIgnoringBatteryOptimizations(getPackageName())) {
            screens.add(new Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, self));
        }
        screens.add(new Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
        screens.add(new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, self));
        screens.add(new Intent(android.provider.Settings.ACTION_SETTINGS));
        openSystemScreen(screens);
    }

    private static boolean huaweiDevice() {
        return "huawei".equalsIgnoreCase(android.os.Build.MANUFACTURER)
                || "honor".equalsIgnoreCase(android.os.Build.MANUFACTURER);
    }

    private void openHuaweiLaunchSettings() {
        String[] components = {
                "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity",
                "com.huawei.systemmanager.appcontrol.activity.StartupAppControlActivity",
                "com.huawei.systemmanager.optimize.process.ProtectActivity"};
        List<Intent> screens = new ArrayList<>();
        for (String component : components) {
            screens.add(new Intent().setClassName("com.huawei.systemmanager", component));
        }
        screens.add(new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                android.net.Uri.fromParts("package", getPackageName(), null)));
        openSystemScreen(screens);
    }

    private void openSystemScreen(List<Intent> screens) {
        for (Intent screen : screens) {
            try {
                startActivity(screen);
                return;
            } catch (android.content.ActivityNotFoundException | SecurityException unavailable) {
                batteryState.setText(Tr.t("Unable to open system settings."));
            }
        }
    }

    private void adoptSessions() {
        if (sessions.isEmpty()) return;
        for (Connection item : sessions.values()) showTerminal(item, -1);
        Connection active = activeSession;
        if (active != null) {
            aiPanel.onTerminalChanged(active.id);
            aiPanel.setTerminalTitle(active.title());
            status.setText(statusText(active));
            statsBar.show(active.stats, active.statsNote);
        }
        updateSessionViews();
        for (Connection item : new ArrayList<>(sessions.values())) {
            item.showTrust();
            if (item.ended && !item.reconnectPending) item.present();
        }
    }

    private void detachSessions() {
        filesPanel.unbind();
        for (Connection item : sessions.values()) item.detach();
        host = null;
    }

    static void closeAll() {
        OrientationHold.forget();
        MainActivity owner = host;
        for (Connection item : new ArrayList<>(sessions.values())) {
            if (owner != null) owner.closeSession(item);
            else item.release();
        }
        if (owner != null) return;
        sessions.clear();
        activeSession = null;
        lastSession = null;
        splitPartner = null;
        split = false;
    }

    private void resumeSessions() {
        for (Connection item : new ArrayList<>(sessions.values())) {
            if (!item.reconnectPending) continue;
            item.reconnectPending = false;
            Connection next = silentReplacement(item);
            if (next == null) {
                item.present();
                continue;
            }
            next.continueFrom(item);
            replaceSession(item, next);
        }
    }

    private Connection silentReplacement(Connection item) {
        String name = keyPreference(item.profile);
        String rememberedKey = getPreferences(MODE_PRIVATE).getString(name, null);
        boolean keyAuth = item.key != null;
        String secret = null;
        if (keyAuth && !item.secretGiven) secret = "";
        else if ((rememberedKey != null) == keyAuth) secret = hostSecrets.find(name, rememberedKey);
        return secret == null ? null : new Connection(item.profile, item.displayName, secret, item.key);
    }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == SftpClient.PICK_ACCESS) localPicks.returned();
        else if (githubPanel != null) githubPanel.onRequestPermissionsResult(requestCode);
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        orientationHold.save(state);
        state.putBoolean(SHOW_SETTINGS, page == Page.SETTINGS);
        super.onSaveInstanceState(state);
    }

    private void renderWorkspace() {
        if (formView.getParent() instanceof LinearLayout) {
            ((LinearLayout) formView.getParent()).removeView(formView);
        }
        detach(githubPanel.getView());
        detach(webdavPanel.getView());
        detach(s3Panel.getView());
        if (!aiOpen) detach(aiPanel.getView());
        detach(workspacePanel.getView());
        workspace.removeAllViews();
        hostList = null;
        batteryState = null;
        boolean wide = wideWorkspace();
        wideLayoutOnScreen = wide;
        workspace.setOrientation(wide ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        workspace.setGravity(Gravity.TOP);
        LinearLayout navigation = wide ? column() : row();
        navigation.setPadding(dp(6), dp(6), dp(6), dp(6));
        navigationView = navigation;
        navigation.setVisibility(aiTyping ? View.GONE : View.VISIBLE);
        if (wide) {
            workspace.addView(navigation, new LinearLayout.LayoutParams(dp(160), -1));
        } else {
            workspace.addView(navigation, new LinearLayout.LayoutParams(-1, -2));
        }
        if (wide) {
            LinearLayout brand = row();
            brand.setPadding(dp(7), dp(6), 0, dp(12));
            ImageView icon = new ImageView(this);
            icon.setImageResource(R.drawable.netcatty_icon);
            brand.addView(icon, new LinearLayout.LayoutParams(dp(30), dp(30)));
            TextView wordmark = heading("Netcatty");
            wordmark.setTypeface(Typeface.DEFAULT, Typeface.BOLD_ITALIC);
            wordmark.setPadding(dp(7), 0, 0, 0);
            brand.addView(wordmark);
            navigation.addView(brand);
        }
        navigate(navigation, Tr.t("Hosts"), Page.HOSTS, R.drawable.vault_host, wide);
        navigate(navigation, Tr.t("Keychain"), Page.KEYCHAIN, R.drawable.vault_key, wide);
        navigate(navigation, Tr.t("Snippets"), Page.SNIPPETS, R.drawable.vault_snippet, wide);
        navigate(navigation, Tr.t("Sessions"), Page.WORKSPACES, R.drawable.vault_host, wide);
        navigate(navigation, Tr.t("AI"), Page.CATTY, R.drawable.vault_snippet, wide);
        if (wide) navigation.addView(new View(this), new LinearLayout.LayoutParams(0, 0, 1));
        navigate(navigation, Tr.t("Settings"), Page.SETTINGS, R.drawable.vault_gear, wide);

        pageBody = column();
        pageBody.setBackground(VaultStyle.glass(this, true));
        pageBody.setClipToOutline(true);
        workspace.addView(pageBody, wide ? new LinearLayout.LayoutParams(0, -1, 1)
                : new LinearLayout.LayoutParams(-1, 0, 1));
        if (page == Page.SETTINGS) {
            LinearLayout content = scrollContent(pageBody);
            TextView title = heading(Tr.t("Settings"));
            title.setPadding(0, dp(4), 0, dp(12));
            content.addView(title);
            TextView appearance = label(Tr.t("Appearance"), 15);
            appearance.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
            appearance.setPadding(0, dp(8), 0, dp(8));
            content.addView(appearance);
            new AppearancePanel(this, appearanceHost()).render(content);
            TextView background = label(Tr.t("Background connections"), 15);
            background.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
            background.setPadding(0, dp(12), 0, dp(4));
            content.addView(background);
            batteryState = label("", 13);
            content.addView(batteryState);
            content.addView(label(Tr.t("If connections drop while the app is minimised, allow it to run without "
                    + "battery restrictions. Some devices, such as Huawei, also need background activity "
                    + "allowed in their app launch settings."), 13));
            content.addView(button(Tr.t("Open battery settings"), this::openBatterySettings));
            if (huaweiDevice()) {
                content.addView(label(Tr.t("Huawei app launch permission and the Android battery optimization "
                        + "exemption are separate settings: both are needed, and the tablet's Wi-Fi must stay on "
                        + "during sleep."), 13));
                content.addView(button(Tr.t("Open Huawei app launch settings"), this::openHuaweiLaunchSettings));
            }
            showBatteryState();
            content.addView(button(Tr.t("Check for updates"), () -> updater.check(true)));
            content.addView(button(Tr.t("About"), this::showAbout));
            content.addView(button(Tr.t("AI providers"), () -> {
                page = Page.AI_SETTINGS;
                renderWorkspace();
            }));
            TextView syncTitle = label(Tr.t("Cloud sync"), 15);
            syncTitle.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
            syncTitle.setPadding(0, dp(20), 0, dp(10));
            content.addView(syncTitle);
            content.addView(githubPanel.getView());
            LinearLayout.LayoutParams webdavSize = new LinearLayout.LayoutParams(-1, -2);
            webdavSize.topMargin = dp(12);
            content.addView(webdavPanel.getView(), webdavSize);
            LinearLayout.LayoutParams s3Size = new LinearLayout.LayoutParams(-1, -2);
            s3Size.topMargin = dp(12);
            content.addView(s3Panel.getView(), s3Size);

        } else if (page == Page.KEYCHAIN) {
            keychain.render(scrollContent(pageBody));
        } else if (page == Page.WORKSPACES) {
            pageBody.addView(workspacePanel.getView(), new LinearLayout.LayoutParams(-1, -1));
            refreshWorkspacePanel();
        } else if (page == Page.CATTY || page == Page.AI_SETTINGS) {
            if (!aiOpen) {
                pageBody.addView(aiPanel.getView(), new LinearLayout.LayoutParams(-1, -1));
                if (page == Page.AI_SETTINGS) aiPanel.showSettings();
                else aiPanel.showChat();
            }
        } else if (page == Page.SNIPPETS) {
            renderSnippets();
        } else if (editing && !wide) {
            pageBody.addView(formView, new LinearLayout.LayoutParams(-1, -1));
        } else {
            LinearLayout split = row();
            split.setGravity(Gravity.TOP);
            pageBody.addView(split, new LinearLayout.LayoutParams(-1, -1));
            LinearLayout hosts = column();
            split.addView(hosts, new LinearLayout.LayoutParams(0, -1, 1));
            renderHosts(hosts);
            if (editing) {
                formView.setBackground(VaultStyle.background(this, VaultStyle.surface(this), VaultStyle.border(this), 8));
                split.addView(formView, new LinearLayout.LayoutParams(dp(300), -1));
            }
        }
        connectButton.setEnabled(sessions.size() < MAX_SESSIONS);
    }

    private void navigate(LinearLayout navigation, String text, Page destination, int icon, boolean wide) {
        Button item = button(text, () -> {
            if (page == destination && !editing) return;
            hideKeyboard();
            status.setText("");
            page = destination;
            editing = false;
            passwordField.setText("");
            renderWorkspace();
        });
        item.setGravity(Gravity.CENTER_VERTICAL | (wide ? Gravity.START : Gravity.CENTER_HORIZONTAL));
        if (!wide) {
            item.setMinWidth(0);
            item.setMinimumWidth(0);
            item.setPadding(0, 0, 0, 0);
            item.setTextSize(12);
            item.setSingleLine(true);
            item.setAutoSizeTextTypeUniformWithConfiguration(8, 12, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
            if (destination == Page.SETTINGS) {
                item.setText("");
                item.setContentDescription(Tr.t("Settings"));
            }
        }
        if (wide) {
            android.graphics.drawable.Drawable drawable = getDrawable(icon).mutate();
            drawable.setTint(VaultStyle.text(this));
            drawable.setBounds(0, 0, dp(18), dp(18));
            item.setCompoundDrawablesRelative(drawable, null, null, null);
            item.setCompoundDrawablePadding(dp(8));
        }
        boolean selected = page == destination || (destination == Page.SETTINGS && page == Page.AI_SETTINGS);
        android.graphics.drawable.Drawable background = selected ? VaultStyle.glass(this, false)
                : VaultStyle.background(this, android.graphics.Color.TRANSPARENT, 0, 14);
        if (!wide && destination == Page.SETTINGS) {
            android.graphics.drawable.Drawable gear = getDrawable(icon).mutate();
            gear.setTint(VaultStyle.text(this));
            android.graphics.drawable.LayerDrawable layers = new android.graphics.drawable.LayerDrawable(
                    new android.graphics.drawable.Drawable[]{background, gear});
            layers.setLayerGravity(1, Gravity.CENTER);
            layers.setLayerSize(1, dp(20), dp(20));
            background = layers;
        }
        item.setBackground(background);
        item.setSelected(selected);
        LinearLayout.LayoutParams size = wide ? new LinearLayout.LayoutParams(-1, dp(48))
                : destination == Page.SETTINGS ? new LinearLayout.LayoutParams(dp(42), dp(48))
                : new LinearLayout.LayoutParams(0, dp(48), destination == Page.CATTY ? 0.6f : 1f);
        size.setMargins(dp(1), dp(1), dp(1), dp(1));
        navigation.addView(item, size);
    }

    private LinearLayout scrollContent(LinearLayout parent) {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        LinearLayout content = column();
        content.setPadding(dp(12), dp(10), dp(12), dp(12));
        scroll.addView(content);
        parent.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        return content;
    }

    private void renderHosts(LinearLayout hosts) {
        LinearLayout tools = row();
        tools.setPadding(dp(10), dp(7), dp(10), 0);
        EditText search = new EditText(this);
        search.setSingleLine(true);
        search.setHint(Tr.t("Find a host"));
        search.setContentDescription(Tr.t("Find a host"));
        VaultStyle.styleField(search);
        search.setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.vault_search, 0, 0, 0);
        search.setCompoundDrawableTintList(ColorStateList.valueOf(VaultStyle.muted(this)));
        search.setCompoundDrawablePadding(dp(7));
        search.setText(filter);
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence value, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence value, int start, int before, int count) {
                filter = value.toString();
                updateHostList();
            }
            @Override public void afterTextChanged(Editable value) {}
        });
        tools.addView(search, new LinearLayout.LayoutParams(0, -2, 1));
        tools.addView(primaryButton(Tr.t("+ New Host"), () -> openEditor(null, "", -1)));
        LinearLayout.LayoutParams selectSize = new LinearLayout.LayoutParams(dp(48), -1);
        selectSize.leftMargin = dp(6);
        tools.addView(VaultStyle.iconButton(this, R.drawable.vault_select, Tr.t("Select hosts"),
                this::selectHosts, false), selectSize);
        hosts.addView(tools);
        hostList = scrollContent(hosts);
        updateHostList();
    }

    private void updateHostList() {
        if (hostList == null) return;
        hostList.removeAllViews();
        String query = filter.trim().toLowerCase(Locale.ROOT);
        Map<String, List<Runnable>> grouped = new LinkedHashMap<>();
        JSONArray downloaded = desktopData.optJSONArray("profiles");
        java.util.Set<String> hiddenIds = hiddenImportedHosts();
        boolean hasHiddenHosts = false;
        for (int i = 0; downloaded != null && i < downloaded.length(); i++) {
            JSONObject host = downloaded.optJSONObject(i);
            if (host != null && hiddenIds.contains(host.optString("id"))) {
                hasHiddenHosts = true;
                break;
            }
        }
        if (hasHiddenHosts) {
            hostList.addView(button(Tr.t("Restore removed PC hosts"), () -> {
                java.util.Set<String> remaining = hiddenImportedHosts();
                JSONArray current = desktopData.optJSONArray("profiles");
                for (int i = 0; current != null && i < current.length(); i++) {
                    JSONObject host = current.optJSONObject(i);
                    if (host != null) remaining.remove(host.optString("id"));
                }
                getPreferences(MODE_PRIVATE).edit().putStringSet("hidden_imported_hosts", remaining).apply();
                updateHostList();
            }));
        }
        JSONArray local = profiles();
        for (int i = 0; i < local.length(); i++) {
            try {
                Profile profile = Profile.fromJson(local.getJSONObject(i));
                int index = i;
                addHostRow(grouped, Tr.n("Hosts"), profile.host, profile, query, index, false, detectedDistro(profile), null);
            } catch (JSONException ignored) {}
        }
        JSONArray imported = desktopData.optJSONArray("profiles");
        for (int i = 0; imported != null && i < imported.length(); i++) {
            JSONObject item = imported.optJSONObject(i);
            if (item == null || hiddenImportedHosts().contains(item.optString("id"))) continue;
            Profile profile = new Profile(item.optString("hostname"), item.optInt("port", 22), item.optString("username"));
            String group = item.optString("group");
            String distro = hostDistro(item);
            String detected = detectedDistro(profile);
            if (!"manual".equals(item.optString("distroMode")) && !detected.isEmpty()) distro = detected;
            addHostRow(grouped, group.isEmpty() ? Tr.n("PC hosts") : group,
                    item.optString("label", profile.host), profile, query, -1, true, distro, item.optString("id"));
        }
        if (grouped.isEmpty()) {
            hostList.addView(label(query.isEmpty() ? Tr.t("No hosts yet. Add a host or download your PC vault in Settings.")
                    : Tr.t("No matching hosts."), 14));
        }
        java.util.Set<String> collapsed = new java.util.HashSet<>(
                getPreferences(MODE_PRIVATE).getStringSet("collapsed_host_groups", java.util.Collections.emptySet()));
        for (Map.Entry<String, List<Runnable>> group : grouped.entrySet()) {
            boolean expanded = !query.isEmpty() || !collapsed.contains(group.getKey());
            LinearLayout heading = row();
            heading.setPadding(dp(2), dp(4), dp(6), dp(3));
            heading.setMinimumHeight(dp(48));
            heading.setFocusable(true);
            String groupName = "Hosts".equals(group.getKey()) || "PC hosts".equals(group.getKey())
                    ? Tr.t(group.getKey()) : group.getKey();
            heading.setContentDescription(expanded
                    ? Tr.f("%1$s, expanded, %2$d hosts", groupName, group.getValue().size())
                    : Tr.f("%1$s, collapsed, %2$d hosts", groupName, group.getValue().size()));
            heading.addView(label((expanded ? "▾  " : "▸  ") + groupName, 13),
                    new LinearLayout.LayoutParams(0, -2, 1));
            heading.addView(label(Integer.toString(group.getValue().size()), 12));
            heading.setOnClickListener(v -> {
                java.util.Set<String> next = new java.util.HashSet<>(
                        getPreferences(MODE_PRIVATE).getStringSet("collapsed_host_groups", java.util.Collections.emptySet()));
                if (!next.add(group.getKey())) next.remove(group.getKey());
                getPreferences(MODE_PRIVATE).edit().putStringSet("collapsed_host_groups", next).apply();
                updateHostList();
            });
            hostList.addView(heading);
            if (expanded) group.getValue().forEach(Runnable::run);
        }
    }

    private void addHostRow(Map<String, List<Runnable>> groups, String group, String title,
                            Profile profile, String query, int index, boolean imported, String distro, String importedId) {
        String searchable = title + " " + profile.title();
        if (!searchable.toLowerCase(Locale.ROOT).contains(query)) return;
        groups.computeIfAbsent(group, key -> new ArrayList<>()).add(() -> hostList.addView(
                vaultRow(title, profile.title(), distroIcon(distro),
                        distroColor(distro, imported), () -> { openEditor(profile, title, index); selectedImportedId = importedId;
                            removeHost.setVisibility(View.VISIBLE); })));
    }

    private String hostDistro(JSONObject host) {
        String detected = host.optString("distro", "").toLowerCase(Locale.ROOT).trim();
        String manual = host.optString("manualDistro", "").toLowerCase(Locale.ROOT).trim();
        String value = "manual".equals(host.optString("distroMode")) && !manual.isEmpty() ? manual : detected;
        if (value.isEmpty()) value = host.optString("os", "").toLowerCase(Locale.ROOT).trim();
        String[] ids = {"ubuntu", "debian", "centos", "rocky", "fedora", "alpine", "arch",
                "amazon", "opensuse", "redhat", "oracle", "kali", "almalinux", "alinux",
                "openeuler", "macos", "freebsd", "windows", "linux", "cisco", "juniper",
                "huawei", "h3c", "hpe", "mikrotik", "fortinet", "paloalto", "zyxel"};
        if (value.contains("manjaro")) return "arch";
        if (value.contains("darwin") || value.contains("mac os")) return "macos";
        if (value.contains("amzn")) return "amazon";
        if (value.contains("rhel") || value.contains("red hat")) return "redhat";
        if (value.contains("suse") || value.contains("sles")) return "opensuse";
        if (value.contains("aliyun") || value.contains("alibaba cloud")) return "alinux";
        for (String id : ids) if (value.contains(id)) return id;
        return "";
    }

    private int distroIcon(String distro) {
        int resource = getResources().getIdentifier("distro_" + distro, "drawable", getPackageName());
        return resource == 0 ? R.drawable.vault_host : resource;
    }

    private int distroColor(String distro, boolean imported) {
        switch (distro) {
            case "ubuntu": return 0xffe95420;
            case "debian": return 0xffa81d33;
            case "centos": return 0xff9c27b0;
            case "rocky": return 0xff0b9b69;
            case "fedora": return 0xff3c6eb4;
            case "arch": return 0xff1793d1;
            case "alpine": return 0xff0d597f;
            case "amazon": return 0xffff9900;
            case "opensuse": return 0xff73ba25;
            case "redhat": return 0xffee0000;
            case "oracle": return 0xffc74634;
            case "kali": return 0xff0f6db3;
            case "almalinux": return 0xff173b66;
            case "alinux": return 0xffff6a00;
            case "openeuler": return 0xff002fa7;
            case "windows": return 0xff0078d4;
            case "freebsd": return 0xffab2b28;
            case "macos": case "linux": return 0xff333333;
            case "cisco": return 0xff1ba0d7;
            case "juniper": return 0xff0a6eb4;
            case "huawei": return 0xffcf0a2c;
            case "h3c": return 0xff333333;
            case "hpe": return 0xff01a982;
            case "mikrotik": return 0xff293239;
            case "fortinet": return 0xffee3124;
            case "paloalto": return 0xfffa582d;
            case "zyxel": return 0xff00497a;
            default: return imported ? 0xff008779 : 0xff2e65ab;
        }
    }

    private View vaultRow(String title, String subtitle, int iconResource, int iconColor, Runnable action) {
        LinearLayout item = row();
        item.setPadding(dp(4), dp(4), dp(8), dp(4));
        item.setMinimumHeight(dp(54));
        item.setFocusable(true);
        item.setBackground(new android.graphics.drawable.RippleDrawable(
                ColorStateList.valueOf(VaultStyle.isDark(this) ? 0x20ffffff : 0x1711192d), null,
                VaultStyle.background(this, VaultStyle.surface(this), 0, 7)));
        item.setOnClickListener(view -> action.run());
        ImageView icon = new ImageView(this);
        icon.setImageResource(iconResource);
        icon.setPadding(dp(9), dp(9), dp(9), dp(9));
        icon.setBackground(VaultStyle.background(this, iconColor, 0, 9));
        item.addView(icon, new LinearLayout.LayoutParams(dp(37), dp(37)));
        LinearLayout text = column();
        text.setPadding(dp(10), 0, 0, 0);
        TextView name = label(title, 14);
        name.setTextColor(VaultStyle.text(this));
        name.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        text.addView(name);
        TextView detail = label(subtitle, 12);
        detail.setTypeface(Typeface.MONOSPACE);
        detail.setMaxLines(1);
        detail.setEllipsize(TextUtils.TruncateAt.END);
        text.addView(detail);
        item.addView(text, new LinearLayout.LayoutParams(0, -2, 1));
        return item;
    }

    private void openEditor(Profile profile, String title, int index) {
        selectedLocalIndex = index;
        selectedImportedId = null;
        editorProfile = profile;
        editorHostName = profile == null ? null : title;
        editing = true;
        hostField.setText(profile == null ? "" : profile.host);
        portField.setText(profile == null ? "22" : Integer.toString(profile.port));
        userField.setText(profile == null ? "" : profile.user);
        passwordField.setText("");
        String savedKey = profile == null ? null : getPreferences(MODE_PRIVATE)
                .getString(keyPreference(profile), null);
        rememberCredentials.setChecked(savedKey != null
                || profile != null && hostSecrets.contains(keyPreference(profile)));
        keychain.restoreSelection(savedKey);
        refreshSecretHint();
        removeHost.setVisibility(index >= 0 ? View.VISIBLE : View.GONE);
        editorTitle.setText(title.isEmpty() ? Tr.t("New Host") : title);
        hideKeyboard();
        renderWorkspace();
        root.requestFocus();
    }

    private java.util.Set<String> hiddenImportedHosts() {
        return new java.util.HashSet<>(getPreferences(MODE_PRIVATE)
                .getStringSet("hidden_imported_hosts", java.util.Collections.emptySet()));
    }

    private void selectHosts() {
        List<Profile> choices = new ArrayList<>();
        List<String> names = new ArrayList<>();
        List<String> ids = new ArrayList<>();
        JSONArray local = profiles();
        for (int i = 0; i < local.length(); i++) {
            try {
                Profile profile = Profile.fromJson(local.getJSONObject(i));
                choices.add(profile);
                names.add(profile.host);
                ids.add("local:" + i);
            } catch (JSONException ignored) {}
        }
        JSONArray imported = desktopData.optJSONArray("profiles");
        java.util.Set<String> hidden = hiddenImportedHosts();
        for (int i = 0; imported != null && i < imported.length(); i++) {
            JSONObject item = imported.optJSONObject(i);
            if (item == null || hidden.contains(item.optString("id"))) continue;
            Profile profile = new Profile(item.optString("hostname"), item.optInt("port", 22), item.optString("username"));
            choices.add(profile);
            names.add(item.optString("label", profile.host));
            ids.add("pc:" + item.optString("id"));
        }
        if (choices.isEmpty()) {
            new VaultDialog.Builder(this).setMessage(Tr.t("No hosts available.")).setPositiveButton(Tr.t("OK"), null).show();
            return;
        }
        boolean[] selected = new boolean[choices.size()];
        LinearLayout panel = column();
        TextView count = label(Tr.f("%d selected", 0), 13);
        LinearLayout selectionHeader = row();
        selectionHeader.setGravity(Gravity.CENTER_VERTICAL);
        selectionHeader.addView(count, new LinearLayout.LayoutParams(0, -2, 1));
        List<android.widget.CheckBox> checkboxes = new ArrayList<>();
        Button selectAll = button(Tr.t("Select all"), () -> {
            boolean allSelected = true;
            for (boolean choice : selected) {
                if (!choice) {
                    allSelected = false;
                    break;
                }
            }
            for (android.widget.CheckBox checkbox : checkboxes) checkbox.setChecked(!allSelected);
        });
        selectionHeader.addView(selectAll);
        panel.addView(selectionHeader);

        for (int i = 0; i < choices.size(); i++) {
            final int itemIndex = i;
            android.widget.CheckBox checkbox = new android.widget.CheckBox(this);
            checkbox.setText(names.get(i));
            checkbox.setTextSize(15);
            checkbox.setTextColor(VaultStyle.text(this));
            VaultStyle.styleCheckBox(checkbox);
            checkbox.setPadding(dp(12), dp(4), dp(12), dp(4));
            checkbox.setMinHeight(dp(56));
            checkbox.setBackground(VaultStyle.glass(this, false));
            LinearLayout.LayoutParams itemSize = new LinearLayout.LayoutParams(-1, -2);
            itemSize.topMargin = dp(6);
            panel.addView(checkbox, itemSize);
            checkboxes.add(checkbox);
            checkbox.setOnCheckedChangeListener((view, checked) -> {
                selected[itemIndex] = checked;
                int total = 0;
                for (boolean choice : selected) if (choice) total++;
                count.setText(Tr.f("%d selected", total));
                selectAll.setText(total == selected.length ? Tr.t("Clear all") : Tr.t("Select all"));
            });
        }
        VaultDialog selectionDialog = new VaultDialog.Builder(this)
                .setTitle(Tr.t("Select hosts"))
                .setView(panel)
                .setPositiveButton(Tr.t("Open terminals"), null)
                .setNegativeButton(Tr.t("Cancel"), null)
                .setNeutralButton(Tr.t("Delete"), (dialog, which) -> {
                    JSONArray saved = profiles();
                    java.util.Set<String> removed = hiddenImportedHosts();
                    int opened = selectedLocalIndex;
                    boolean openedRemoved = false;
                    for (int i = selected.length - 1; i >= 0; i--) {
                        if (!selected[i]) continue;
                        String id = ids.get(i);
                        forgetCredentials(choices.get(i));
                        if (id.startsWith("local:")) {
                            int position = Integer.parseInt(id.substring(6));
                            saved.remove(position);
                            if (position == opened) openedRemoved = true;
                            else if (position < opened) selectedLocalIndex--;
                        } else {
                            removed.add(id.substring(3));
                            if (id.substring(3).equals(selectedImportedId)) openedRemoved = true;
                        }
                    }
                    storeProfiles(saved);
                    getPreferences(MODE_PRIVATE).edit().putStringSet("hidden_imported_hosts", removed).apply();
                    if (openedRemoved) {
                        selectedLocalIndex = -1;
                        selectedImportedId = null;
                        editing = false;
                        passwordField.setText("");
                        renderWorkspace();
                    } else updateHostList();
                })
                .setDestructive(android.content.DialogInterface.BUTTON_NEUTRAL)
                .create();
        selectionDialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener(view -> {
            int total = 0;
            for (boolean choice : selected) if (choice) total++;
            if (total == 0) return;
            if (total > MAX_SESSIONS - sessions.size()) {
                new VaultDialog.Builder(this).setMessage(Tr.f("You can have up to %d terminal sessions open.",
                        MAX_SESSIONS)).setPositiveButton(Tr.t("OK"), null).show();
                return;
            }
            selectionDialog.dismiss();
            openSelectedHosts(choices, names, selected, 0);
        });
        selectionDialog.show();
    }

    private void openSelectedHosts(List<Profile> choices, List<String> names, boolean[] selected, int index) {
        while (index < selected.length && !selected[index]) index++;
        if (index >= selected.length) return;
        final int current = index;
        Profile profile = choices.get(current);
        String rememberedKey = getPreferences(MODE_PRIVATE).getString(keyPreference(profile), null);
        SshTerminalSession.KeySource key = keychain.savedKey(rememberedKey);
        if (rememberedKey != null && key == null) {
            status.setText(Tr.f("Saved SSH key unavailable for %s", names.get(current)));
            return;
        }
        String stored = hostSecrets.find(keyPreference(profile), rememberedKey);
        if (stored != null || key != null) {
            openHost(new Connection(profile, names.get(current), stored == null ? "" : stored, key));
            openSelectedHosts(choices, names, selected, current + 1);
            return;
        }
        askSecret(names.get(current), false, secret -> {
            openHost(new Connection(profile, names.get(current), secret, null));
            openSelectedHosts(choices, names, selected, current + 1);
        });
    }

    private VaultDialog askSecret(String title, boolean keyAuth, java.util.function.Consumer<String> open) {
        EditText password = new EditText(this);
        password.setSingleLine(true);
        password.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        password.setSaveEnabled(false);
        VaultStyle.styleField(password);
        return new VaultDialog.Builder(this).setTitle(title)
                .setMessage(keyAuth ? Tr.t("Enter the passphrase for the SSH key.") : Tr.t("Enter the SSH password."))
                .setView(password).setNegativeButton(Tr.t("Cancel"), null)
                .setPositiveButton(Tr.t("Connect"), (dialog, which) -> {
                    String secret = password.getText().toString();
                    password.setText("");
                    open.accept(secret);
                }).show();
    }

    private void openHost(Connection item) {
        sessions.put(item.id, item);
        startSshService();
        showTerminal(item, -1);
        showSession(item);
    }

    private void restartSession(Connection item) {
        if (destroyed || !sessions.containsKey(item.id) || !item.ended || item.restartDialog != null) return;
        boolean keyAuth = item.key != null;
        boolean locked = keyAuth && item.keyLocked();
        if (keyAuth ? !locked : !item.authenticationFailed()) {
            String name = keyPreference(item.profile);
            String rememberedKey = getPreferences(MODE_PRIVATE).getString(name, null);
            if ((rememberedKey != null) == keyAuth) {
                SshTerminalSession.KeySource source = keychain.savedKey(rememberedKey);
                if (rememberedKey == null || source != null) {
                    String secret = hostSecrets.find(name, rememberedKey);
                    if (secret != null) {
                        replaceSession(item, new Connection(item.profile, item.displayName, secret, source));
                        return;
                    }
                }
            }
            if (keyAuth && !item.secretGiven) {
                replaceSession(item, new Connection(item.profile, item.displayName, "", item.key));
                return;
            }
        }
        VaultDialog dialog = askSecret(item.title(), keyAuth, secret -> {
            if (destroyed || !sessions.containsKey(item.id)) return;
            Connection next = new Connection(item.profile, item.displayName, secret, item.key);
            next.secretPrompted = true;
            replaceSession(item, next);
        });
        item.restartDialog = dialog;
        dialog.setOnDismissListener(ignored -> item.restartDialog = null);
    }

    private void replaceSession(Connection old, Connection next) {
        boolean active = activeSession == old;
        boolean front = active && filesFront;
        if (active) aiPanel.onTerminalChanged(null);
        if (old.files != null) {
            old.files.disconnected();
            next.files = old.files;
            next.filesOpen = old.filesOpen;
            old.files = null;
        }
        startSshService();
        List<Connection> order = new ArrayList<>(sessions.values());
        sessions.clear();
        for (Connection item : order) {
            Connection kept = item == old ? next : item;
            sessions.put(kept.id, kept);
        }
        old.password = null;
        old.ended = true;
        old.session.close();
        old.dismissTrust();
        old.dismissRestart();
        terminalView.removeView(terminalsDivider);
        int index = terminalView.indexOfChild(old.view);
        if (old.view != null) terminalView.removeView(old.view);
        old.destroyWeb();
        if (splitPartner == old) splitPartner = next;
        if (lastSession == old) lastSession = next;
        showTerminal(next, index);
        if (active) showSession(next);
        else updateSessionViews();
        if (front) {
            filesFront = true;
            updateSessionViews();
            hideKeyboard();
        }
    }

    private void forgetCredentials(Profile profile) {
        String name = keyPreference(profile);
        getPreferences(MODE_PRIVATE).edit().remove(name).apply();
        hostSecrets.remove(name);
        refreshSecretHint();
    }

    private void removeSelectedProfile() {
        if (selectedImportedId != null) {
            if (editorProfile != null) forgetCredentials(editorProfile);
            java.util.Set<String> hidden = hiddenImportedHosts();
            hidden.add(selectedImportedId);
            getPreferences(MODE_PRIVATE).edit().putStringSet("hidden_imported_hosts", hidden).apply();
            selectedImportedId = null;
            editing = false;
            passwordField.setText("");
            renderWorkspace();
            return;
        }
        if (selectedLocalIndex < 0) return;
        JSONArray local = profiles();
        JSONObject saved = local.optJSONObject(selectedLocalIndex);
        if (saved == null) return;
        try {
            forgetCredentials(Profile.fromJson(saved));
        } catch (JSONException ignored) {}
        local.remove(selectedLocalIndex);
        storeProfiles(local);
        editing = false;
        selectedLocalIndex = -1;
        passwordField.setText("");
        status.setText(Tr.t("Host removed"));
        renderWorkspace();
    }

    private void refreshVisibleData() {
        if (page == Page.HOSTS) updateHostList();
        if (page == Page.SNIPPETS) renderWorkspace();
    }

    private void renderSnippets() {
        LinearLayout content = scrollContent(pageBody);
        content.addView(heading(Tr.t("Snippets")));
        JSONArray snippets = desktopData.optJSONArray("snippets");
        if (snippets == null || snippets.length() == 0) {
            content.addView(label(Tr.t("Download from PC in Settings to see your saved snippets."), 14));
            return;
        }
        for (int i = 0; i < snippets.length(); i++) {
            JSONObject snippet = snippets.optJSONObject(i);
            if (snippet == null) continue;
            String title = snippet.optString("label", Tr.t("Snippet"));
            String command = snippet.optString("command");
            content.addView(vaultRow(title, command, R.drawable.vault_snippet, 0xff596491,
                    () -> new VaultDialog.Builder(this).setTitle(title).setMessage(command)
                            .setNegativeButton(Tr.t("Cancel"), null)
                            .setNeutralButton(Tr.t("Copy"), (dialog, which) -> copySnippet(command))
                            .setPositiveButton(Tr.t("Insert into terminal"), (dialog, which) -> insertSnippet(command)).show()));
        }
    }

    private void insertSnippet(String command) {
        Connection target = lastSession;
        if (target == null || !sessions.containsKey(target.id) || !target.ownsWeb() || !target.ready || target.ended) {
            new VaultDialog.Builder(this).setMessage(Tr.t("Open a connected terminal before inserting a snippet."))
                    .setPositiveButton(Tr.t("OK"), null).show();
            return;
        }
        showSession(target);
        target.web.evaluateJavascript("window.netcattyPaste(" + JSONObject.quote(command) + ")", null);
    }

    private void showTerminalSnippets() {
        JSONArray snippets = desktopData.optJSONArray("snippets");
        if (snippets == null || snippets.length() == 0) {
            new VaultDialog.Builder(this).setTitle(Tr.t("Snippets"))
                    .setMessage(Tr.t("No snippets downloaded. In Settings, download the vault from your PC."))
                    .setPositiveButton(Tr.t("OK"), null).show();
            return;
        }
        List<JSONObject> items = new ArrayList<>();
        for (int i = 0; i < snippets.length(); i++) {
            JSONObject snippet = snippets.optJSONObject(i);
            if (snippet != null) items.add(snippet);
        }
        String[] names = new String[items.size()];
        for (int i = 0; i < items.size(); i++) names[i] = items.get(i).optString("label", Tr.t("Snippet"));
        new VaultDialog.Builder(this).setTitle(Tr.t("Snippets"))
                .setItems(names, (dialog, index) -> {
                    JSONObject item = items.get(index);
                    String command = item.optString("command");
                    new VaultDialog.Builder(this).setTitle(item.optString("label", Tr.t("Snippet")))
                            .setMessage(command)
                            .setNegativeButton(Tr.t("Cancel"), null)
                            .setNeutralButton(Tr.t("Copy"), (ignored, which) -> copySnippet(command))
                            .setPositiveButton(Tr.t("Insert into terminal"), (ignored, which) -> insertSnippet(command))
                            .show();
                }).setNegativeButton(Tr.t("Close"), null).show();

    }

    private void copySnippet(String command) {
        ClipboardManager clipboard = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        ClipData clip = ClipData.newPlainText(Tr.t("Netcatty snippet"), command);
        android.os.PersistableBundle extras = new android.os.PersistableBundle();
        extras.putBoolean("android.content.extra.IS_SENSITIVE", true);
        clip.getDescription().setExtras(extras);
        clipboard.setPrimaryClip(clip);
    }

    private String detectedDistro(Profile profile) {
        return getPreferences(MODE_PRIVATE).getString("distro_" + keyPreference(profile), "");
    }

    private String keyPreference(Profile profile) {
        try {
            java.security.MessageDigest digest = java.security.MessageDigest.getInstance("SHA-256");
            String identity = profile.host.toLowerCase(Locale.ROOT) + "\\n" + profile.port + "\\n" + profile.user;
            byte[] hash = digest.digest(identity.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return "ssh_key_" + android.util.Base64.encodeToString(hash,
                    android.util.Base64.URL_SAFE | android.util.Base64.NO_WRAP | android.util.Base64.NO_PADDING);
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private boolean rememberCredentialsFor(Profile profile) {
        if (keychain.isSavedKeyUnavailable()) {
            status.setText(Tr.t("Saved SSH key is unavailable. Select a key before connecting."));
            return false;
        }
        if (!rememberCredentials.isChecked()) {
            forgetCredentials(profile);
            return true;
        }
        String name = keyPreference(profile);
        String id = keychain.selectedKeyId();
        String secret = passwordField.getText().toString();
        if (secret.isEmpty() && hostSecrets.find(name, id) == null) {
            hostSecrets.remove(name);
            if (id == null) {
                status.setText(Tr.t("Enter the SSH password to remember."));
                refreshSecretHint();
                return false;
            }
        }
        android.content.SharedPreferences.Editor editor = getPreferences(MODE_PRIVATE).edit();
        if (id != null) editor.putString(name, id);
        else editor.remove(name);
        editor.apply();
        if (!secret.isEmpty()) {
            try {
                hostSecrets.save(name, id, secret);
            } catch (Exception failure) {
                hostSecrets.remove(name);
                android.widget.Toast.makeText(this, Tr.t("Could not save credentials on this device."),
                        android.widget.Toast.LENGTH_LONG).show();
            }
        }
        refreshSecretHint();
        return true;
    }

    private void startConnection() {
        if (sessions.size() >= MAX_SESSIONS) {
            status.setText(Tr.t("Close a workspace before opening another terminal."));
            return;
        }
        Profile profile = readProfile();
        if (profile == null) return;
        if (!rememberCredentialsFor(profile)) return;
        SshTerminalSession.KeySource key = keychain.selectedKey();
        String secret = passwordField.getText().toString();
        if (secret.isEmpty() && rememberCredentials.isChecked()) {
            String stored = hostSecrets.find(keyPreference(profile), keychain.selectedKeyId());
            if (stored != null) secret = stored;
        }
        String name = editorProfile != null && editorProfile.matches(profile) ? editorHostName : null;
        Connection item = new Connection(profile, name, secret, key);
        passwordField.setText("");
        hideKeyboard();
        openHost(item);
    }

    private void showTerminal(Connection item, int index) {
        LinearLayout content = column();
        content.setBackground(VaultStyle.background(this, item.paletteBackground, VaultStyle.border(this), 0));
        item.view = content;
        View title = terminalPaneTitle(item);
        content.addView(title);
        terminalView.addView(content, index, new LinearLayout.LayoutParams(0, -1, 1));
        FrameLayout stage = new FrameLayout(this);
        item.stage = stage;

        content.addView(stage, new LinearLayout.LayoutParams(-1, 0, 1));
        createWeb(item);
    }

    private void createWeb(Connection item) {
        WebView web = new WebView(this) {
            @Override
            public InputConnection onCreateInputConnection(EditorInfo attrs) {
                InputConnection connection = super.onCreateInputConnection(attrs);
                if (connection != null && (attrs.inputType & InputType.TYPE_MASK_CLASS)
                        == InputType.TYPE_CLASS_TEXT) {
                    // Some IMEs keep composing and replacing shell tokens even
                    // with the textarea's autocorrect attribute turned off.
                    attrs.inputType &= ~(InputType.TYPE_MASK_VARIATION | InputType.TYPE_TEXT_FLAG_AUTO_CORRECT
                            | InputType.TYPE_TEXT_FLAG_AUTO_COMPLETE);
                    attrs.inputType |= InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                            | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS;
                }
                return connection;
            }
        };
        item.web = web;
        web.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false);
        web.setOnTouchListener((view, event) -> {
            if (event.getActionMasked() == android.view.MotionEvent.ACTION_DOWN
                    && split && activeSession != item) {
                showSession(item, false);
            }
            return false;
        });
        web.setBackgroundColor(item.ready ? item.paletteBackground : TERMINAL_BACKGROUND);
        web.getSettings().setJavaScriptEnabled(true);
        web.getSettings().setTextZoom(100);
        web.getSettings().setAllowFileAccess(false);
        web.getSettings().setAllowContentAccess(false);
        web.getSettings().setBlockNetworkLoads(true);
        web.addJavascriptInterface(new TerminalBridge(item), "NetcattyTerminal");
        web.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return !TERMINAL_URL.equals(request.getUrl().toString());
            }

            @Override public boolean onRenderProcessGone(WebView view,
                    android.webkit.RenderProcessGoneDetail detail) {
                if (item.web == view) {
                    item.rendererGone();
                } else {
                    detach(view);
                    view.destroy();
                }
                return true;
            }
        });
        item.stage.addView(web, 0, new FrameLayout.LayoutParams(-1, -1));

        web.loadUrl(TERMINAL_URL);
        ui.postDelayed(new Runnable() {
            @Override public void run() {
                if (item.web != web || item.pageLive) return;
                if (!started) ui.postDelayed(this, 12_000);
                else item.finishRenderer(Tr.n("Unable to start the terminal renderer"));
            }
        }, 12_000);
    }

    private View endCard(Connection item, String title, String reason) {
        LinearLayout card = new VaultDialog.Panel(this, 340);
        card.setGravity(Gravity.CENTER_HORIZONTAL);

        ImageView icon = new ImageView(this);
        icon.setImageResource(R.drawable.dock_server);
        icon.setImageTintList(ColorStateList.valueOf(VaultStyle.accent(this)));
        icon.setScaleType(ImageView.ScaleType.CENTER);
        icon.setBackground(VaultStyle.background(this, VaultStyle.selected(this), 0, 24));
        card.addView(icon, new LinearLayout.LayoutParams(dp(48), dp(48)));

        TextView heading = VaultDialog.title(this, title);
        heading.setGravity(Gravity.CENTER);
        heading.setPadding(0, dp(12), 0, 0);
        card.addView(heading, new LinearLayout.LayoutParams(-1, -2));

        TextView host = VaultDialog.message(this, item.title());
        host.setTextColor(VaultStyle.text(this));
        host.setGravity(Gravity.CENTER);
        host.setPadding(0, dp(4), 0, 0);
        card.addView(host, new LinearLayout.LayoutParams(-1, -2));

        TextView detail = VaultDialog.message(this, reason);
        detail.setGravity(Gravity.CENTER);
        detail.setPadding(0, dp(8), 0, dp(18));
        card.addView(detail, new LinearLayout.LayoutParams(-1, -2));

        VaultDialog.Buttons actions = new VaultDialog.Buttons(this);
        actions.add(VaultStyle.button(this, Tr.t("Close"), () -> requestClose(item), false));
        actions.add(VaultStyle.button(this, Tr.t("Start over"), () -> restartSession(item), true));
        card.addView(actions, new LinearLayout.LayoutParams(-1, -2));

        FrameLayout holder = new FrameLayout(this);
        holder.setPadding(dp(16), dp(16), dp(16), dp(16));
        holder.addView(card, new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER));
        holder.setOnClickListener(view -> {
            if (split && activeSession != item) showSession(item, false);
        });
        ScrollView scrim = new ScrollView(this);
        scrim.setFillViewport(true);
        scrim.setBackgroundColor(0x99000000);
        scrim.addView(holder, new ScrollView.LayoutParams(-1, -2));

        scrim.setAlpha(0f);
        scrim.animate().alpha(1f).setDuration(180);
        card.setScaleX(0.94f);
        card.setScaleY(0.94f);
        card.animate().scaleX(1f).scaleY(1f).setDuration(180);
        return scrim;
    }

    private View terminalPaneTitle(Connection item) {
        LinearLayout strip = row();
        TextView name = label(item.title(), 13);
        name.setGravity(Gravity.CENTER_VERTICAL);
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.END);
        name.setPadding(dp(10), 0, dp(8), 0);
        name.setClickable(true);
        name.setFocusable(true);
        name.setOnClickListener(view -> showSession(item));
        strip.addView(name, new LinearLayout.LayoutParams(0, dp(32), 1));
        android.widget.ImageButton close = new android.widget.ImageButton(this);
        close.setImageResource(R.drawable.dock_close);
        close.setScaleType(ImageView.ScaleType.CENTER);
        close.setBackgroundColor(0);
        close.setPadding(0, 0, 0, 0);
        close.setContentDescription(Tr.f("Close %s", item.title()));
        close.setOnClickListener(view -> requestClose(item));
        strip.addView(close, new LinearLayout.LayoutParams(dp(40), dp(32)));
        item.titleName = name;
        item.titleClose = close;
        return strip;
    }

    private void stylePaneTitle(Connection item) {
        if (item.view == null) return;
        int text = TerminalDock.textColor(item.paletteBackground, item.paletteForeground);
        item.view.getChildAt(0).setBackgroundColor(
                TerminalDock.stripColor(item.paletteBackground, item.paletteForeground));
        item.titleName.setTextColor(item == activeSession ? item.paletteAccent : text);
        item.titleClose.setImageTintList(ColorStateList.valueOf(text));
    }

    private LinearLayout.LayoutParams insetParams(int height, float weight, int bottom) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, height, weight);
        params.setMargins(dp(6), 0, dp(6), bottom);
        return params;
    }

    private TerminalDock.Listener dockListener() {
        return new TerminalDock.Listener() {
            @Override public void back() { showVault(); }
            @Override public void add() {
                page = Page.HOSTS;
                editing = false;
                renderWorkspace();
                showVault();
            }
            @Override public void openSession(String id) { showSession(sessions.get(id)); }
            @Override public void closeSession(String id) {
                Connection item = sessions.get(id);
                if (item != null) requestClose(item);
            }
            @Override public void key(TerminalKeys.Key key) { sendKey(key); }
            @Override public void ai() { toggleTerminalAi(); }
            @Override public void files() { toggleFiles(); }
            @Override public void openFiles(String id) { showFiles(sessions.get(id)); }
            @Override public void closeFiles(String id) {
                Connection item = sessions.get(id);
                if (item != null) MainActivity.this.closeFiles(item);
            }
            @Override public void aiLayout() {
                aiSideBySide = !aiSideBySide;
                updateAiSplit();
            }
            @Override public void snippets() { showTerminalSnippets(); }
            @Override public void paste() {
                Connection item = activeSession;
                if (item != null) pasteInto(item);
            }
            @Override public void split() { changeSplit(); }
            @Override public void splitLayout() {
                terminalsSideBySide = !terminalsSideBySide;
                updateSessionViews();
            }
            @Override public void panelOpened() {
                hideKeyboard();
                Connection item = activeSession;
                if (item != null && item.ownsWeb() && !item.ended) item.web.requestFocus();
            }
            @Override public void keyboardRequested() {
                if (activeSession != null) focusTerminal(activeSession);
            }
        };
    }

    private void sendKey(TerminalKeys.Key key) {
        Connection item = activeSession;
        if (item == null || !item.ownsWeb() || !item.ready || item.ended) return;
        if (!item.web.hasFocus()) item.web.requestFocus();
        String script = key.kind == TerminalKeys.Kind.MODIFIER
                ? "window.netcattyModifier(" + JSONObject.quote(key.value) + ")"
                : "window.netcattyPress(" + JSONObject.quote(key.kind.name().toLowerCase(Locale.ROOT))
                        + "," + JSONObject.quote(key.value) + ")";
        item.web.evaluateJavascript(script, null);
    }

    private void pasteInto(Connection item) {
        if (!item.ownsWeb() || !item.web.isShown() || !item.ready || item.ended) return;
        ClipData clip = getSystemService(ClipboardManager.class).getPrimaryClip();
        if (clip == null || clip.getItemCount() == 0) return;
        CharSequence text = clip.getItemAt(0).coerceToText(this);
        if (text != null) {
            item.web.evaluateJavascript("window.netcattyPaste("
                    + JSONObject.quote(text.toString()) + ")", null);
        }
    }

    private void watchKeyboard() {
        View decor = getWindow().getDecorView();
        android.graphics.Rect frame = new android.graphics.Rect();
        decor.getWindowVisibleDisplayFrame(frame);
        int[] location = new int[2];
        decor.getLocationOnScreen(location);
        android.view.WindowInsets insets = decor.getRootWindowInsets();
        int navigation = insets == null ? 0 : insets.getStableInsetBottom();
        int covered = location[1] + decor.getHeight() - frame.bottom - navigation;
        boolean visible = covered > dp(120);
        if (visible) {
            keyboardHeight = covered;
            if (!keyboardVisible) dock.closePanel();
        }
        keyboardVisible = visible;
        dock.setPanelSize(keyboardHeight, root.getHeight() + (visible ? covered : 0));
        updateAiTyping();
    }

    private void updateAiTyping() {
        if (destroyed) return;
        boolean shown = activeSession != null ? aiOpen : page == Page.CATTY || page == Page.AI_SETTINGS;
        boolean focused = shown && aiPanel.promptFocused();
        if (!focused) aiImeSeen = false;
        else if (keyboardVisible) aiImeSeen = true;
        int height = root.getHeight();
        boolean typing = focused && keyboardVisible && (!wideWorkspace() || height < dp(480));
        aiPanel.setTyping(typing, typing && height < dp(300), orientation == Configuration.ORIENTATION_LANDSCAPE);
        boolean phone = getResources().getConfiguration().smallestScreenWidthDp < 600 || !wideWorkspace();
        holdTerminalSize(focused && phone && (keyboardVisible || !aiImeSeen));
        if (typing == aiTyping) return;
        aiTyping = typing;
        refreshStatusRow();
        if (navigationView != null) navigationView.setVisibility(typing ? View.GONE : View.VISIBLE);
        dock.setVisibility(activeSession != null && !typing ? View.VISIBLE : View.GONE);
        updateAiSplit();
    }

    private void holdTerminalSize(boolean hold) {
        if (hold == terminalSizeHeld) return;
        terminalSizeHeld = hold;
        for (Connection item : sessions.values()) {
            if (item.ownsWeb()) item.web.evaluateJavascript(
                    "window.netcattyHoldSize && window.netcattyHoldSize(" + hold + ")", null);
        }
    }

    private void showVault() {
        if (aiOpen) { aiOpen = false; detach(aiPanel.getView()); renderWorkspace(); }
        hideKeyboard();
        aiPanel.onTerminalChanged(null);
        activeSession = null;
        aiPanel.setTerminalTitle(null);
        statsBar.clear();
        status.setText("");
        updateSessionViews();
    }

    private void showSession(Connection item) {
        showSession(item, true);
    }

    private void showSession(Connection item, boolean resetKeyboard) {
        if (item == null || !sessions.containsKey(item.id)) return;
        if (resetKeyboard && activeSession != item) hideKeyboard();
        if (split && splitPartner == item) {
            splitPartner = activeSession;
            split = splitPartner != null;
        }
        filesFront = false;
        aiPanel.onTerminalChanged(item.id);
        activeSession = item;
        aiPanel.setTerminalTitle(item.title());
        lastSession = item;
        status.setText(statusText(item));
        statsBar.show(item.stats, item.statsNote);
        updateSessionViews();
        if (!item.ready) return;
        if (resetKeyboard) focusTerminal(item);
        else if (item.ownsWeb() && !item.ended) item.web.evaluateJavascript("window.netcattyFocus()", null);
    }

    private void changeSplit() {
        if (split) {
            split = false;
            splitPartner = null;
            updateSessionViews();
            return;
        }
        List<Connection> candidates = new ArrayList<>();
        for (Connection item : sessions.values()) {
            if (item != activeSession) candidates.add(item);
        }
        if (candidates.isEmpty()) return;
        if (candidates.size() == 1) {
            openSplit(candidates.get(0));
            return;
        }
        String[] names = new String[candidates.size()];
        for (int i = 0; i < names.length; i++) names[i] = candidates.get(i).title();
        new VaultDialog.Builder(this).setTitle(Tr.t("Split with terminal"))
                .setItems(names, (dialog, index) -> openSplit(candidates.get(index)))
                .setNegativeButton(Tr.t("Cancel"), null).show();
    }

    private void openSplit(Connection item) {
        if (!sessions.containsKey(item.id) || activeSession == null || activeSession == item) return;
        split = true;
        splitPartner = item;
        updateSessionViews();
    }

    private void insertAgentCommand(String command) {
        Connection item = activeSession != null ? activeSession : lastSession;
        if (item == null || !item.ownsWeb() || !item.ready || item.ended || !item.shellConnected) {
            new VaultDialog.Builder(this).setMessage(Tr.t("Open an SSH terminal before starting an agent."))
                    .setPositiveButton(Tr.t("OK"), null).show();
            return;
        }
        showSession(item);
        item.web.evaluateJavascript("window.netcattyPaste(" + JSONObject.quote(command) + ")", null);
    }

    private void toggleTerminalAi() {
        aiOpen = !aiOpen;
        if (aiOpen) {
            filesFront = false;
            if (filesBeside()) {
                for (Connection item : sessions.values()) item.filesOpen = false;
            }
            detach(aiPanel.getView());
            terminalAi.addView(aiPanel.getView(), new LinearLayout.LayoutParams(-1, -1));
            aiPanel.showChat();
        } else {
            detach(aiPanel.getView());
            renderWorkspace();
        }
        updateSessionViews();
    }

    private void updateAiSplit() {
        Connection active = activeSession;
        boolean beside = filesBeside();
        boolean tab = active != null && !beside && filesFront && active.filesOpen;
        boolean files = active != null && beside && active.filesOpen && !aiOpen;
        boolean visible = aiOpen && active != null && !tab;
        boolean horizontal = files || (!tab && aiSideBySide);
        terminalStack.setOrientation(horizontal
                ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        terminalAi.setVisibility(visible ? View.VISIBLE : View.GONE);
        aiDivider.setVisibility(visible ? View.VISIBLE : View.GONE);
        boolean collapsed = visible && aiTyping;
        float aiShare = collapsed ? 1f : aiWeight;
        int handle = collapsed ? 0 : dp(12);
        terminalAi.setLayoutParams(aiSideBySide ? new LinearLayout.LayoutParams(0, -1, aiShare)
                : new LinearLayout.LayoutParams(-1, 0, aiShare));
        aiDivider.setLayoutParams(aiSideBySide ? new LinearLayout.LayoutParams(handle, -1)
                : new LinearLayout.LayoutParams(-1, handle));
        float weight = collapsed ? 0f : visible ? 1f - aiWeight : files ? 1f - filesWeight : 1f;
        terminalView.setLayoutParams(horizontal
                ? new LinearLayout.LayoutParams(0, -1, weight) : new LinearLayout.LayoutParams(-1, 0, weight));
        terminalView.setVisibility(tab ? View.GONE : View.VISIBLE);
        filesDivider.setVisibility(files ? View.VISIBLE : View.GONE);
        filesPanel.setVisibility(files || tab ? View.VISIBLE : View.GONE);
        filesPanel.setLayoutParams(tab ? new LinearLayout.LayoutParams(-1, 0, 1)
                : new LinearLayout.LayoutParams(0, -1, filesWeight));
        dock.setState(visible, split, sessions.size() > 1);
        dock.setFiles(files || tab, tab);
        filesPanel.bind(files || tab ? active.files : null, active == null ? null : active.title(), files);
    }

    private void renderDock() {
        for (Connection item : sessions.values()) stylePaneTitle(item);
        Connection active = activeSession;
        if (active == null) return;
        dock.setPalette(active.paletteBackground, active.paletteForeground, active.paletteAccent);
        dock.setModifiers(active.ctrl, active.alt);
        List<TerminalDock.Session> items = new ArrayList<>();
        boolean beside = filesBeside();
        for (Connection item : sessions.values()) {
            items.add(new TerminalDock.Session(item.id, item.title(), false));
            if (item.filesOpen && !beside) items.add(new TerminalDock.Session(item.id, item.title(), true));
        }
        dock.setSessions(items, active.id, filesFront);
        for (Connection item : sessions.values()) dock.setBusy(item.id, item.busy);
    }

    private void applyTerminalSplitSizes() {
        int visibleIndex = 0;
        for (Connection item : sessions.values()) {
            if (item.view == null) continue;
            boolean visible = activeSession != null && (item == activeSession || (split && item == splitPartner));
            item.view.setVisibility(visible ? View.VISIBLE : View.GONE);
            item.view.getChildAt(0).setVisibility(split ? View.VISIBLE : View.GONE);
            float weight = !split ? 1f : visibleIndex == 0 ? terminalsWeight : 1f - terminalsWeight;
            item.view.setLayoutParams(terminalsSideBySide ? new LinearLayout.LayoutParams(0, -1, weight)
                    : new LinearLayout.LayoutParams(-1, 0, weight));
            if (visible) visibleIndex++;
        }
    }

    private void updateSessionViews() {
        boolean showing = activeSession != null;
        boolean canSplit = sessions.size() > 1;
        if (split && (!canSplit || splitPartner == null || !sessions.containsKey(splitPartner.id))) {
            split = false;
            splitPartner = null;
        }
        if (filesFront && (!showing || !activeSession.filesOpen || filesBeside())) filesFront = false;
        dock.setVisibility(showing && !aiTyping ? View.VISIBLE : View.GONE);
        if (!showing) dock.closePanel();
        workspace.setVisibility(showing ? View.GONE : View.VISIBLE);
        terminalStack.setVisibility(showing ? View.VISIBLE : View.GONE);
        updateAiSplit();
        terminalView.setOrientation(terminalsSideBySide ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        terminalView.removeView(terminalsDivider);
        if (split) {
            boolean firstFound = false;
            for (Connection item : sessions.values()) {
                if (item.view == null || (item != activeSession && item != splitPartner)) continue;
                if (firstFound) {
                    int index = terminalView.indexOfChild(item.view);
                    terminalView.addView(terminalsDivider, index, terminalsSideBySide
                            ? new LinearLayout.LayoutParams(dp(12), -1)
                            : new LinearLayout.LayoutParams(-1, dp(12)));
                    break;
                }
                firstFound = true;
            }
        }
        applyTerminalSplitSizes();
        renderDock();
        connectButton.setEnabled(sessions.size() < MAX_SESSIONS);
        refreshWorkspacePanel();
        updateAiTyping();
    }

    private void refreshWorkspacePanel() {
        List<WorkspacePanel.SessionItem> items = new ArrayList<>();
        for (Connection item : sessions.values()) {
            items.add(new WorkspacePanel.SessionItem(item.id, item.title(), item.shown,
                    item == activeSession));
        }
        workspacePanel.render(items);
    }

    private void focusTerminal(Connection item) {
        if (!item.ownsWeb() || item.ended || (filesFront && item == activeSession)) return;
        item.web.requestFocus();
        item.web.evaluateJavascript("window.netcattyFocus()", ignored -> {
            if (activeSession != item || !item.ownsWeb() || item.ended) return;
            if (dock.isPanelOpen()) return;
            InputMethodManager keyboard = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
            keyboard.showSoftInput(item.web, InputMethodManager.SHOW_IMPLICIT);
        });
    }

    private void hideKeyboard() {
        InputMethodManager keyboard = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        keyboard.hideSoftInputFromWindow(root.getWindowToken(), 0);
    }

    private void requestClose(Connection item) {
        if (item.files == null || !item.files.transferring()) {
            closeSession(item);
            return;
        }
        String id = item.id;
        new VaultDialog.Builder(this)
                .setMessage(Tr.t("Transfers are still running. Closing the terminal stops them."))
                .setNegativeButton(Tr.t("Cancel"), null)
                .setPositiveButton(Tr.t("Close anyway"), (dialog, choice) -> {
                    Connection current = sessions.get(id);
                    if (current != null) closeSession(current);
                })
                .setDestructive(android.content.DialogInterface.BUTTON_POSITIVE)
                .show();
    }

    private void closeSession(Connection item) {
        if (activeSession == item) aiPanel.onTerminalChanged(null);
        if (lastSession == item) lastSession = null;
        if (sessions.remove(item.id) == null) return;
        item.password = null;
        item.ended = true;
        item.needsWeb = false;
        endSession(item.session, item.files);
        if (activeSession == item) filesFront = false;
        item.dismissTrust();
        item.dismissRestart();
        if (item.view != null) terminalView.removeView(item.view);
        item.destroyWeb();
        if (activeSession == item) {
            activeSession = splitPartner != null && sessions.containsKey(splitPartner.id)
                    ? splitPartner : sessions.isEmpty() ? null : sessions.values().iterator().next();
            split = false;
            splitPartner = null;
            aiPanel.setTerminalTitle(activeSession == null ? null : activeSession.title());
            status.setText(activeSession == null ? "" : statusText(activeSession));
            if (activeSession == null) statsBar.clear();
            else statsBar.show(activeSession.stats, activeSession.statsNote);
            hideKeyboard();
        }
        if (activeSession == null && aiOpen) { aiOpen = false; detach(aiPanel.getView()); renderWorkspace(); }
        updateSessionViews();
        updateSshService();
        if (sessions.isEmpty() && !destroyed && !restarting) ui.post(this::followSystemTheme);
    }

    private void startSshService() {
        SshForegroundService.start(this);
    }

    private static void endSession(SshTerminalSession session, SftpClient files) {
        if (files == null) {
            session.close();
            return;
        }
        closing.add(session);
        files.close(() -> {
            session.close();
            closing.remove(session);
            updateSshService();
        });
    }

    private static void updateSshService() {
        if (!closing.isEmpty()) return;
        for (Connection item : sessions.values()) {
            if (!item.ended) return;
        }
        SshForegroundService.stop(app);
    }

    private static String statusText(Connection item) {
        return item.shellConnected && !item.ended && "Connected".equals(item.message) ? "" : item.shown;
    }

    private void refreshStatusRow() {
        Connection item = activeSession;
        boolean metrics = item != null && item.shellConnected && !item.ended;
        status.setVisibility(status.length() == 0 ? View.GONE : View.VISIBLE);
        statusRow.setVisibility(!aiTyping && (status.length() > 0 || metrics) ? View.VISIBLE : View.GONE);
    }

    private void detach(View view) {
        if (view.getParent() instanceof android.view.ViewGroup) {
            ((android.view.ViewGroup) view.getParent()).removeView(view);
        }
    }

    @Override public void onBackPressed() {
        if (activeSession != null && dock.isPanelOpen()) dock.closePanel();
        else if (activeSession != null && filesPanel.clearSelection()) return;
        else if (activeSession != null && filesFront) {
            filesFront = false;
            updateSessionViews();
        } else if (activeSession != null) showVault();
        else if (editing || page != Page.HOSTS) {
            hideKeyboard();
            passwordField.setText("");
            editing = false;
            page = page == Page.AI_SETTINGS ? Page.SETTINGS : Page.HOSTS;
            renderWorkspace();
        } else if (hasLiveSession()) moveTaskToBack(true);
        else super.onBackPressed();
    }

    private static boolean hasLiveSession() {
        for (Connection item : sessions.values()) {
            if (!item.ended) return true;
        }
        return false;
    }

    @Override protected void onDestroy() {
        destroyed = true;
        localPicks.dismiss();
        if (keyboardWatcher != null) root.getViewTreeObserver().removeOnGlobalLayoutListener(keyboardWatcher);
        if (updater != null) updater.close();
        githubPanel.close();
        webdavPanel.close();
        s3Panel.close();
        aiPanel.close();
        keychain.close();
        if (host == this) {
            if (isFinishing()) {
                OrientationHold.forget();
                for (Connection item : new ArrayList<>(sessions.values())) closeSession(item);
                host = null;
            } else {
                detachSessions();
            }
        }
        if (approvalDialog != null) approvalDialog.dismiss();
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
        label.setTextColor(VaultStyle.muted(this));
        return label;
    }

    private TextView heading(String text) {
        TextView result = label(text, 18);
        result.setTextColor(VaultStyle.text(this));
        result.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return result;
    }

    private Button button(String text, Runnable action) {
        return VaultStyle.button(this, text, action, false);
    }

    private Button primaryButton(String text, Runnable action) {
        return VaultStyle.button(this, text, action, true);
    }

    private int dp(int count) {
        return Math.round(count * getResources().getDisplayMetrics().density);
    }

    public final class TerminalBridge {
        private final Connection owner;

        TerminalBridge(Connection owner) {
            this.owner = owner;
        }

        private boolean current() {
            return host == MainActivity.this && owner.ownsWeb();
        }

        @JavascriptInterface public void aiContext(int requestId, String value) {
            MAIN.post(() -> { if (current()) owner.completeAiContext(requestId, value); });
        }

        @JavascriptInterface public String themeOverride() {
            return Appearance.terminalTheme(MainActivity.this);
        }

        @JavascriptInterface public String strings() {
            JSONObject strings = new JSONObject();
            try {
                strings.put("language", Lang.current(MainActivity.this))
                        .put("Terminal", Tr.t("Terminal"))
                        .put("Snippet suggestions", Tr.t("Snippet suggestions"))
                        .put("Snippet", Tr.t("Snippet"))
                        .put("Copy", Tr.t("Copy"))
                        .put("Paste", Tr.t("Paste"))
                        .put("Selection start", Tr.t("Selection start"))
                        .put("Selection end", Tr.t("Selection end"));
            } catch (JSONException impossible) {
                return "{}";
            }
            return strings.toString();
        }

        @JavascriptInterface public String preferences() {
            JSONObject settings = desktopData.optJSONObject("terminal");
            try {
                JSONObject result = settings == null ? new JSONObject() : new JSONObject(settings.toString());
                return result.put("fontSize", Appearance.terminalFontSize(MainActivity.this))
                        .put("cols", owner.columns).put("rows", owner.rows).toString();
            } catch (JSONException impossible) {
                return "{}";
            }
        }

        @JavascriptInterface public void fontSize(int size) {
            if (size < Appearance.FONT_MIN || size > Appearance.FONT_MAX) return;
            MAIN.post(() -> {
                if (current()) Appearance.setTerminalFontSize(MainActivity.this, size);
            });
        }

        @JavascriptInterface public String snippets() {
            JSONArray snippets = desktopData.optJSONArray("snippets");
            return snippets == null ? "[]" : snippets.toString();
        }

        @JavascriptInterface public void copyText(String text) {
            MAIN.post(() -> {
                if (!current() || !owner.web.isShown() || text.isEmpty()) return;
                getSystemService(ClipboardManager.class).setPrimaryClip(
                        ClipData.newPlainText(Tr.t("Terminal"), text));
            });
        }

        @JavascriptInterface public void pasteText() {
            MAIN.post(() -> { if (current()) pasteInto(owner); });
        }

        @JavascriptInterface public void modifiers(boolean ctrl, boolean alt) {
            MAIN.post(() -> {
                if (!current()) return;
                owner.ctrl = ctrl;
                owner.alt = alt;
                if (activeSession == owner) dock.setModifiers(ctrl, alt);
            });
        }

        @JavascriptInterface public void palette(String background, String foreground, String cursor) {
            MAIN.post(() -> {
                if (!current()) return;
                owner.paletteBackground = parseColor(background, TerminalDock.BACKGROUND);
                owner.paletteForeground = parseColor(foreground, TerminalDock.FOREGROUND);
                owner.paletteAccent = parseColor(cursor, TerminalDock.ACCENT);
                if (owner.view != null) owner.view.setBackgroundColor(owner.paletteBackground);
                owner.web.setBackgroundColor(owner.paletteBackground);
                renderDock();
            });
        }

        @JavascriptInterface public void ready() {
            MAIN.post(() -> {
                if (!current() || owner.pageLive) return;
                owner.pageLive = true;
                owner.replayHistory();
                if (terminalSizeHeld) owner.web.evaluateJavascript(
                        "window.netcattyHoldSize && window.netcattyHoldSize(true)", null);
                if (owner.ready || owner.ended) {
                    if (activeSession == owner && !owner.ended && !aiPanel.promptFocused()) {
                        owner.web.requestFocus();
                        owner.web.evaluateJavascript("window.netcattyFocus()", null);
                    }
                    return;
                }
                owner.ready = true;
                if (activeSession == owner) focusTerminal(owner);
                String password = owner.password;
                owner.password = null;
                Profile profile = owner.profile;
                owner.updateStatus("Connecting", Tr.f("Connecting to %s", profile.title()));
                owner.session.connect(profile.host, profile.port, profile.user, password,
                        owner.columns, owner.rows, owner.key);
            });
        }

        @JavascriptInterface public void input(String value) {
            if (!owner.session.noteUserInput()) return;
            boolean posted = MAIN.post(() -> {
                try {
                    if (value != null && current() && owner.ready && !owner.ended) {
                        owner.session.write(value.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                    }
                } finally { owner.session.finishNotedInput(); }
            });
            if (!posted) owner.session.finishNotedInput();
        }

        @JavascriptInterface public void reply(String value) {
            if (!TerminalReplies.matches(value)) {
                input(value);
                return;
            }
            MAIN.post(() -> {
                if (current() && owner.ready && !owner.ended) {
                    owner.session.writeReply(value.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                }
            });
        }

        @JavascriptInterface public void resize(int width, int height) {
            MAIN.post(() -> {
                if (!current()) return;
                owner.columns = Math.max(2, Math.min(1000, width));
                owner.rows = Math.max(1, Math.min(500, height));
                if (owner.ready && !owner.ended) owner.session.resize(owner.columns, owner.rows);
            });
        }

        @JavascriptInterface public void webViewTooOld() {
            MAIN.post(() -> { if (current()) owner.finishRenderer(Tr.n("Update Android System WebView to use the SSH terminal")); });
        }
    }

    private static int parseColor(String value, int fallback) {
        if (value == null || !value.matches("#[0-9a-fA-F]{6}")) return fallback;
        return 0xff000000 | Integer.parseInt(value.substring(1), 16);
    }

    private static final class Connection implements SshTerminalSession.Listener {
        final String id = UUID.randomUUID().toString();
        final Profile profile;
        final String displayName;
        final SshTerminalSession session;
        final SshTerminalSession.KeySource key;
        String password;
        String message = "Preparing terminal";
        String shown = Tr.t("Preparing terminal");
        ServerStats stats;
        String statsNote = "";
        boolean busy = true;
        LinearLayout view;
        FrameLayout stage;
        View endCard;
        VaultDialog restartDialog;
        final boolean secretGiven;
        boolean secretPrompted;
        WebView web;
        TextView titleName;
        android.widget.ImageButton titleClose;
        int paletteBackground = TerminalDock.BACKGROUND;
        int paletteForeground = TerminalDock.FOREGROUND;
        int paletteAccent = TerminalDock.ACCENT;
        boolean ctrl;
        boolean alt;
        VaultDialog trustDialog;
        private String trustMessage;
        private AtomicBoolean trustAnswer;
        private CountDownLatch trustWaiting;
        private String endTitle;
        private String endReason;
        private String lossReason;
        private boolean retrySecret;
        boolean reconnectPending;
        SftpClient files;
        boolean filesOpen;
        private boolean silent;
        private volatile byte[] resumeNotice;
        int columns = 80;
        int rows = 24;
        volatile boolean ready;
        volatile boolean ended;
        volatile boolean shellConnected;
        private final Object outputLock = new Object();
        private final OutputRing output = new OutputRing(OUTPUT_LIMIT);
        private final OutputRing history = new OutputRing(HISTORY_LIMIT);
        private boolean flushPending;
        boolean pageLive;
        boolean needsWeb;
        private final java.util.ArrayDeque<Long> rebuilds = new java.util.ArrayDeque<>();
        private int nextAiContextId;
        private final java.util.HashMap<Integer, java.util.function.Consumer<String>> pendingAiContexts = new java.util.HashMap<>();

        Connection(Profile profile, String displayName, String password, SshTerminalSession.KeySource key) {
            this.profile = profile;
            this.displayName = displayName;
            this.password = password;
            this.key = key;
            secretGiven = !password.isEmpty();
            session = new SshTerminalSession(new File(app.getFilesDir(), "ssh_host_pins"), this);
        }

        private boolean alive() {
            return sessions.get(id) == this;
        }

        void continueFrom(Connection old) {
            silent = true;
            lossReason = old.lossText();
            session.setConnectPatience(RECONNECT_PATIENCE_MS);
            byte[] earlier;
            synchronized (old.outputLock) { earlier = old.history.snapshot(); }
            synchronized (outputLock) {
                history.add(earlier);
                history.add("\u001b[?1047l\u001b[!p\u001b[?1000l\u001b[?1002l\u001b[?1003l\u001b[?2004l\r\n"
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
            resumeNotice = ("\u001b[0;33m\u2014 "
                    + Tr.t("Connection was lost in the background, reconnected. This is a new shell.")
                    + " \u2014\r\n" + lossReason.replace("\n", "\r\n") + "\u001b[0m\r\n").getBytes(java.nio.charset.StandardCharsets.UTF_8);
        }

        void release() {
            password = null;
            ended = true;
            needsWeb = false;
            reconnectPending = false;
            endSession(session, files);
            dismissTrust();
            dismissRestart();
        }

        void detach() {
            if (trustDialog != null) {
                trustDialog.setOnDismissListener(null);
                trustDialog.dismiss();
                trustDialog = null;
            }
            if (restartDialog != null) {
                restartDialog.setOnDismissListener(null);
                restartDialog.dismiss();
                restartDialog = null;
            }
            destroyWeb();
            view = null;
            stage = null;
            endCard = null;
            titleName = null;
            titleClose = null;
            needsWeb = false;
            ctrl = false;
            alt = false;
            rebuilds.clear();
        }

        void present() {
            MainActivity screen = host;
            if (screen == null || endTitle == null) return;
            showEndCard(endTitle, endReason);
            if (retrySecret && activeSession == this && !screen.isFinishing()) {
                retrySecret = false;
                screen.restartSession(this);
            }
        }

        String title() {
            return displayName == null || displayName.isEmpty() ? profile.title() : displayName;
        }

        String hostLabel() {
            String address = profile.title();
            return title().equals(address) ? address : title() + " (" + address + ")";
        }

        boolean ownsWeb() {
            return host != null && alive() && web != null;
        }

        void requestAiContext(java.util.function.Consumer<String> callback) {
            if (!ownsWeb() || !pageLive || ended) { callback.accept(null); return; }
            // Deliver bytes already received by Java before queuing the xterm barrier.
            flushOutput();
            int requestId = ++nextAiContextId;
            Runnable timeout = () -> completeAiContext(requestId, null);
            pendingAiContexts.put(requestId, value -> {
                MAIN.removeCallbacks(timeout);
                callback.accept(value);
            });
            MAIN.postDelayed(timeout, 5000);
            try {
                web.evaluateJavascript("window.netcattyCaptureAiContext(" + requestId + ")", null);
            } catch (RuntimeException unavailable) {
                completeAiContext(requestId, null);
            }
        }

        void completeAiContext(int requestId, String value) {
            java.util.function.Consumer<String> callback = pendingAiContexts.remove(requestId);
            if (callback != null) callback.accept(value == null || value.length() > 12000 ? null : value);
        }

        void updateStatus(String next, String display) {
            message = next;
            shown = display;
            MainActivity screen = host;
            if (screen == null) return;
            if (activeSession == this) screen.status.setText(statusText(this));
            screen.refreshWorkspacePanel();
        }

        void showTrust() {
            MainActivity screen = host;
            if (screen == null || screen.isFinishing() || trustWaiting == null || trustDialog != null) return;
            AtomicBoolean trusted = trustAnswer;
            trustDialog = new VaultDialog.Builder(screen)
                    .setTitle(Tr.t("Verify SSH host key"))
                    .setMessage(profile.title() + "\n\n" + trustMessage)
                    .setNegativeButton(Tr.t("Cancel"), null)
                    .setPositiveButton(Tr.t("Trust and connect"), (dialog, which) -> trusted.set(true))
                    .create();
            trustDialog.setOnDismissListener(dialog -> {
                trustDialog = null;
                answerTrust();
            });
            trustDialog.show();
        }

        private void answerTrust() {
            CountDownLatch waiting = trustWaiting;
            trustWaiting = null;
            trustAnswer = null;
            trustMessage = null;
            if (waiting != null) waiting.countDown();
        }

        void dismissTrust() {
            if (trustDialog != null) trustDialog.dismiss();
            else answerTrust();
        }

        void dismissRestart() {
            if (restartDialog != null) restartDialog.dismiss();
        }

        boolean authenticationFailed() {
            return message.contains("Auth fail") || message.contains("Auth cancel");
        }

        boolean keyLocked() {
            return message.startsWith("Cannot unlock SSH key");
        }

        void showEndCard(String title, String reason) {
            endTitle = title;
            endReason = reason;
            MainActivity screen = host;
            if (screen == null || endCard != null || stage == null || !alive()) return;
            if (activeSession == this) {
                screen.hideKeyboard();
                screen.dock.closePanel();
            }
            endCard = screen.endCard(this, title, reason);
            stage.addView(endCard, new FrameLayout.LayoutParams(-1, -1));
        }

        void rendererGone() {
            MainActivity screen = host;
            if (screen == null || !alive()) return;
            long now = android.os.SystemClock.elapsedRealtime();
            while (!rebuilds.isEmpty() && now - rebuilds.peekFirst() > REBUILD_WINDOW_MS) rebuilds.removeFirst();
            if (rebuilds.size() >= REBUILD_LIMIT) {
                finishRenderer(Tr.n("Terminal renderer closed"));
                return;
            }
            rebuilds.addLast(now);
            destroyWeb();
            needsWeb = true;
            ctrl = false;
            alt = false;
            if (activeSession == this) screen.dock.setModifiers(false, false);
            if (screen.started) MAIN.post(this::rebuildWeb);
        }

        void rebuildWeb() {
            MainActivity screen = host;
            if (screen == null || !needsWeb || stage == null || !alive()) return;
            needsWeb = false;
            screen.createWeb(this);
        }

        void destroyWeb() {
            pageLive = false;
            if (web == null) return;
            java.util.ArrayList<java.util.function.Consumer<String>> pending = new java.util.ArrayList<>(pendingAiContexts.values());
            pendingAiContexts.clear();
            for (java.util.function.Consumer<String> callback : pending) callback.accept(null);
            web.removeJavascriptInterface("NetcattyTerminal");
            if (web.getParent() instanceof android.view.ViewGroup) {
                ((android.view.ViewGroup) web.getParent()).removeView(web);
            }
            web.destroy();
            web = null;
        }

        void finishRenderer(String message) {
            MainActivity screen = host;
            if (screen == null || !alive() || (web == null && !needsWeb)) return;
            needsWeb = false;
            password = null;
            ended = true;
            updateSshService();
            dismissTrust();
            session.close();
            if (files != null) files.disconnected();
            destroyWeb();
            busy = false;
            screen.dock.setBusy(id, false);
            updateStatus(message, Tr.t(message));
            showEndCard(Tr.t("Session stopped"), Tr.t(message));
        }

        @Override public void onOutput(byte[] data) {
            synchronized (outputLock) {
                history.add(data);
                output.add(data);
                if (flushPending) return;
                flushPending = true;
            }
            MAIN.post(this::flushOutput);
        }

        private void flushOutput() {
            byte[] data;
            synchronized (outputLock) {
                data = output.drain();
                flushPending = false;
            }
            if (ownsWeb() && pageLive) writeToPage(data);
        }

        void replayHistory() {
            byte[] data;
            synchronized (outputLock) {
                data = history.snapshot();
                output.clear();
            }
            if (data.length == 0) return;
            web.evaluateJavascript("window.netcattyReplayBegin()", null);
            writeToPage(data);
            web.evaluateJavascript("window.netcattyReplayEnd()", null);
        }

        private void writeToPage(byte[] data) {
            for (int offset = 0; offset < data.length; offset += OUTPUT_BATCH_SIZE) {
                int length = Math.min(OUTPUT_BATCH_SIZE, data.length - offset);
                String encoded = Base64.encodeToString(data, offset, length, Base64.NO_WRAP);
                web.evaluateJavascript("window.netcattyWrite('" + encoded + "')", null);
            }
        }

        @Override public void onStatus(String message) {
            byte[] notice = resumeNotice;
            if (notice != null && "Connected".equals(message)) {
                resumeNotice = null;
                onOutput(notice);
            }
            MAIN.post(() -> {
                if (!alive() || ended) return;
                MainActivity screen = host;
                if ("Connected".equals(message)) {
                    shellConnected = true;
                    lossReason = null;
                    if (files != null) files.connect(session);
                    statsNote = Tr.t("Loading server stats…");
                    if (screen != null && activeSession == this) {
                        if (!screen.aiOpen && ready) screen.focusTerminal(this);
                        screen.statsBar.show(stats, statsNote);
                    }
                    updateSshService();
                }
                String display = shellConnected && "Connected".equals(message)
                        ? Tr.f("Connected to %s", profile.title())
                        : message.startsWith("SSH error: ") ? Tr.f("SSH error: %s", message.substring(11))
                        : Tr.t(message);
                updateStatus(message, display);
            });
        }

        @Override public void onDistro(String value) {
            MAIN.post(() -> {
                MainActivity screen = host;
                if (screen == null || !alive() || ended) return;
                screen.rememberDistro(profile, value);
            });
        }

        @Override public void onStats(ServerStats value) {
            MAIN.post(() -> {
                if (!alive() || ended) return;
                stats = value;
                statsNote = value == null ? Tr.t("Server stats unavailable") : "";
                MainActivity screen = host;
                if (screen != null && activeSession == this) screen.statsBar.show(stats, statsNote);
            });
        }

        @Override public void onBusy(boolean value) {
            MAIN.post(() -> {
                if (!alive()) return;
                busy = value && !ended;
                MainActivity screen = host;
                if (screen != null) screen.dock.setBusy(id, busy);
            });
        }

        @Override public boolean confirmHost(String message) {
            if (silent) return false;
            CountDownLatch answered = new CountDownLatch(1);
            AtomicBoolean trusted = new AtomicBoolean(false);
            MAIN.post(() -> {
                if (!alive() || ended) {
                    answered.countDown();
                    return;
                }
                trustMessage = message;
                trustAnswer = trusted;
                trustWaiting = answered;
                showTrust();
            });
            try {
                answered.await();
                return trusted.get();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return false;
            }
        }

        private String lossText() {
            SshTerminalSession.Loss loss = session.loss();
            String text = loss == SshTerminalSession.Loss.NO_RESPONSE ? Tr.t("The server stopped responding.")
                    : loss == SshTerminalSession.Loss.ABORTED
                    ? Tr.t("The network connection was aborted by the system.")
                    : Tr.t("The server closed the connection.");
            if (!session.lostInBackground()) return text;
            BackgroundTrace trace = session.trace();
            long away = trace.backgroundMillis();
            StringBuilder result = new StringBuilder(text).append('\n')
                    .append(away < 0 ? Tr.t("This happened while the app was in the background.")
                            : Tr.f("Lost after %s in the background.", BackgroundTrace.duration(away)));
            if (trace.pauseMillis() > 0) {
                result.append('\n').append(Tr.f("The system paused the app for %s.",
                        BackgroundTrace.duration(trace.pauseMillis())));
            }
            if (trace.networkChanged()) {
                result.append('\n').append(Tr.t("The network was switched off or changed."));
            }
            return result.toString();
        }

        @Override public void onClosed() {
            MAIN.post(() -> {
                if (!alive() || ended) return;
                password = null;
                ended = true;
                if (files != null) files.disconnected();
                stats = null;
                statsNote = "";
                MainActivity screen = host;
                if (screen != null && activeSession == this) screen.statsBar.clear();
                updateSshService();
                dismissTrust();
                String title = Tr.t("Could not connect");
                String reason = Connection.this.shown;
                if (session.endedByRemoteShell()) {
                    title = Tr.t("Session ended");
                    reason = Tr.t("The remote shell was closed.");
                } else if (shellConnected) {
                    title = Tr.t("Connection lost");
                    reason = lossText();
                    reconnectPending = session.lostInBackground();
                } else if (lossReason != null) {
                    title = Tr.t("Connection lost");
                    reason = lossReason + "\n\n" + Tr.t("Automatic reconnect failed.");
                }
                if (shellConnected) updateStatus("SSH session ended", Tr.t("SSH session ended"));
                else if (screen != null) screen.refreshWorkspacePanel();
                endTitle = title;
                endReason = reason;
                retrySecret = !silent && key != null && !secretGiven && !secretPrompted && keyLocked();
                if (!reconnectPending) present();
                else if (screen != null && screen.started) screen.resumeSessions();
            });
        }
    }

    private void rememberDistro(Profile profile, String value) {
        JSONObject detected = new JSONObject();
        try { detected.put("distro", value); } catch (JSONException ignored) { return; }
        String normalized = hostDistro(detected);
        if (normalized.isEmpty() || normalized.equals(detectedDistro(profile))) return;
        getPreferences(MODE_PRIVATE).edit().putString("distro_" + keyPreference(profile), normalized).apply();
        if (page == Page.HOSTS && hostList != null) updateHostList();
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
