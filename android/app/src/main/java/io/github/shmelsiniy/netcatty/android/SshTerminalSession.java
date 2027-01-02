package io.github.shmelsiniy.netcatty.android;

import com.jcraft.jsch.ChannelShell;
import com.jcraft.jsch.ChannelExec;
import com.jcraft.jsch.HostKey;
import com.jcraft.jsch.HostKeyRepository;
import com.jcraft.jsch.JSch;
import com.jcraft.jsch.Session;
import com.jcraft.jsch.UserInfo;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Base64;
import java.util.Locale;
import java.util.Properties;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;

/** Single-use SSH shell. Callbacks run on the connection thread. */
public final class SshTerminalSession implements AutoCloseable {
    /** Returns an owned private-key buffer on the connection thread. */
    interface KeySource {
        byte[] read() throws IOException, java.security.GeneralSecurityException;
    }

    public interface Listener {
        void onOutput(byte[] data);
        void onStatus(String status);
        void onStats(ServerStats stats);
        void onBusy(boolean busy);
        void onDistro(String distro);
        boolean confirmHost(String message);
        void onClosed();
    }

    enum Loss { NO_RESPONSE, ABORTED, SERVER_CLOSED }

    private static final int TIMEOUT_MS = 15000;
    private static final int ALIVE_INTERVAL_MS = 10000;
    private static final int ALIVE_VISIBLE_COUNT = 2;
    private static final int ALIVE_BACKGROUND_COUNT = 60;
    private static final long ALIVE_GRACE_MS = 30000;
    private volatile boolean background;
    private volatile boolean unverified;
    private volatile IOException socketFailure;
    private volatile boolean socketEnded;
    private volatile boolean socketSilent;
    private volatile boolean lostInBackground;
    private volatile long connectPatienceMs;
    private java.util.concurrent.ScheduledFuture<?> aliveRestore;
    private java.util.concurrent.ScheduledFuture<?> backgroundTick;
    private final BackgroundTrace trace = new BackgroundTrace();
    private volatile FilesAccess files;
    private final java.util.List<RemoteFiles> openedFiles = new java.util.concurrent.CopyOnWriteArrayList<>();
    private boolean statsWorked;
    private static final Object PIN_LOCK = new Object();
    private final File knownHosts;
    private final Listener listener;
    private final AtomicBoolean closed = new AtomicBoolean();
    private final PtyReadiness ptyReadiness = new PtyReadiness();
    private final PtyPromptHeuristic ptyPrompt = new PtyPromptHeuristic();
    private final Object ptyStateLock = new Object();
    private final ShellActivity activity = new ShellActivity();
    private boolean reportedBusy;
    private java.util.concurrent.ScheduledFuture<?> quietCheck;
    private long userInputGeneration;
    private int pendingUserWrites;
    private boolean dirtyUserEdit;
    private boolean awaitingSubmittedPrompt;
    private boolean submissionSawBusy;
    private long submissionBusyGeneration;
    private volatile PtyCommandCapture ptyCapture;
    private boolean captureUserTyped;
    private boolean captureInputSubmitted;
    private boolean captureInterrupted;
    private boolean strayReply;
    private boolean redrawnEdit; // the shell may reprint its prompt while the edited line is still there
    private static final long COMPLETION_LIMIT_MS = 30 * 60 * 1000L;
    private static final long DISPATCH_LIMIT_MS = 30000;
    private static final long PROMPT_BACK_MS = 2000;
    private PtyDisplayFilter ptyDisplayFilter;
    private final java.util.concurrent.ScheduledExecutorService displayTimer = Executors.newSingleThreadScheduledExecutor();
    private java.util.concurrent.ScheduledFuture<?> displayFlush;
    private final ExecutorService writer = Executors.newSingleThreadExecutor();
    private volatile Session session;
    private volatile OutputStream input;
    private volatile ChannelShell shell;
    private volatile Thread worker;
    private volatile int[] size;
    private volatile boolean remoteShellExited;
    private final java.util.concurrent.ScheduledExecutorService stats = Executors.newSingleThreadScheduledExecutor();

    private final String promptNonce;

    public SshTerminalSession(File knownHosts, Listener listener) {
        this.knownHosts = knownHosts;
        this.listener = listener;
        byte[] random = new byte[16];
        new java.security.SecureRandom().nextBytes(random);
        StringBuilder hex = new StringBuilder();
        for (byte value : random) hex.append(String.format(Locale.ROOT, "%02x", value & 0xff));
        promptNonce = hex.toString();
        // Only OSC 133 prompt markers tagged with this per-session nonce can mark the shell ready.
        synchronized (ptyStateLock) { ptyReadiness.requireNonce(promptNonce); }
    }

    /** Per-session secret that OSC 133 A/B markers must carry (nc=NONCE) to count as shell readiness. */
    String promptNonce() { return promptNonce; }

    boolean endedByRemoteShell() { return remoteShellExited; }

    boolean lostInBackground() { return lostInBackground; }

    void setConnectPatience(long millis) { connectPatienceMs = millis; }

    BackgroundTrace trace() { return trace; }

    RemoteFiles openFiles() throws Exception {
        Session active = session;
        if (closed.get() || shell == null || active == null || !active.isConnected()) {
            throw new IOException("Not connected");
        }
        FilesAccess access;
        synchronized (ptyStateLock) {
            if (files == null) files = new FilesAccess(active);
            access = files;
        }
        RemoteFiles opened = access.open();
        if (closed.get()) {
            opened.close();
            throw new IOException("Not connected");
        }
        openedFiles.removeIf(item -> !item.alive());
        openedFiles.add(opened);
        return opened;
    }

    private boolean filesOpen() {
        for (RemoteFiles item : openedFiles) {
            if (item.alive()) return true;
        }
        return false;
    }

    private void filesLost() {
        FilesAccess access = files;
        if (access != null) access.lost();
    }

    Loss loss() {
        IOException failure = socketFailure;
        if (failure != null) {
            String text = String.valueOf(failure.getMessage()).toLowerCase(Locale.ROOT);
            if (text.contains("reset") || text.contains("broken pipe")) return Loss.SERVER_CLOSED;
            if (text.contains("timed out")) return Loss.NO_RESPONSE;
            return Loss.ABORTED;
        }
        if (socketEnded) return Loss.SERVER_CLOSED;
        return socketSilent ? Loss.NO_RESPONSE : Loss.SERVER_CLOSED;
    }

    synchronized void setBackground(boolean value) {
        if (background == value) return;
        background = value;
        unverified = !value;
        if (aliveRestore != null) aliveRestore.cancel(false);
        aliveRestore = null;
        traceBackground(value);
        Session active = session;
        if (active == null || closed.get()) return;
        if (value) {
            active.setServerAliveCountMax(ALIVE_BACKGROUND_COUNT);
            return;
        }
        queue(() -> {
            try {
                if (active.isConnected()) active.sendKeepAliveMsg();
            } catch (Exception ignored) { }
        });
        try {
            aliveRestore = displayTimer.schedule(this::restoreAliveCount, ALIVE_GRACE_MS,
                    java.util.concurrent.TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException ignored) { }
    }

    private void traceBackground(boolean entered) {
        if (backgroundTick != null) backgroundTick.cancel(false);
        backgroundTick = null;
        long now = android.os.SystemClock.elapsedRealtime();
        if (!entered) {
            trace.leave(now);
            return;
        }
        if (closed.get()) return;
        trace.enter(now);
        try {
            backgroundTick = displayTimer.scheduleWithFixedDelay(
                    () -> trace.tick(android.os.SystemClock.elapsedRealtime()),
                    BackgroundTrace.TICK_MS, BackgroundTrace.TICK_MS, java.util.concurrent.TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException ignored) { }
    }

    private synchronized void restoreAliveCount() {
        Session active = session;
        if (!background && active != null) active.setServerAliveCountMax(ALIVE_VISIBLE_COUNT);
    }

    private synchronized void applyAliveCount() {
        session.setServerAliveCountMax(background ? ALIVE_BACKGROUND_COUNT : ALIVE_VISIBLE_COUNT);
    }

    private void socketReceived() {
        socketSilent = false;
        if (!unverified) return;
        unverified = false;
        Session active = session;
        if (!background && active != null) active.setServerAliveCountMax(ALIVE_VISIBLE_COUNT);
    }

    private void socketClosed(IOException failure) {
        if (closed.get() || socketEnded || socketFailure != null) return;
        lostInBackground = background || unverified;
        if (lostInBackground) trace.lost(android.os.SystemClock.elapsedRealtime());
        filesLost();
        if (failure == null) socketEnded = true;
        else socketFailure = failure;
    }

    public void connect(String host, int port, String username, String password, int columns, int rows) {
        connect(host, port, username, password, columns, rows, null);
    }

    synchronized void connect(String host, int port, String username, String password,
                              int columns, int rows, KeySource key) {
        if (worker != null || closed.get()) throw new IllegalStateException("Session already used");
        synchronized (ptyStateLock) {
            ptyPrompt.setUser(username);
            activity.connecting();
            reportBusy();
        }
        size = new int[] { columns, rows };
        byte[] secret = password.getBytes(StandardCharsets.UTF_8);
        worker = new Thread(() -> run(host, port, username, secret, key), "ssh-shell");
        worker.start();
    }

    private void run(String host, int port, String username, byte[] secret, KeySource key) {
        try {
            if (closed.get()) return;
            listener.onStatus(Tr.n("Connecting..."));
            JSch client = new JSch();
            client.setHostKeyRepository(new Pins());
            session = client.getSession(username, host, port);
            session.setSocketFactory(new Sockets());
            session.setConfig("StrictHostKeyChecking", "yes");
            session.setConfig("PreferredAuthentications", key == null ? "password" : "publickey");
            session.setServerAliveInterval(ALIVE_INTERVAL_MS);
            applyAliveCount();
            if (closed.get()) return;
            try {
                if (key == null) {
                    session.setPassword(secret);
                } else {
                    byte[] privateKey = null;
                    try {
                        privateKey = key.read();
                        requireUnlockable(client, privateKey, secret);
                        client.addIdentity("Keychain", privateKey, null, secret);
                    } catch (Exception | LinkageError failure) {
                        if (!closed.get()) listener.onStatus(Tr.n("Cannot unlock SSH key. Check its format and passphrase."));
                        return;
                    } finally {
                        if (privateKey != null) Arrays.fill(privateKey, (byte) 0);
                    }
                }
                Arrays.fill(secret, (byte) 0);
                if (closed.get()) return;
                session.connect(TIMEOUT_MS);
                applyAliveCount();
            } finally {
                if (key != null) client.removeAllIdentity();
            }
            if (closed.get()) return;

            ChannelShell channel = (ChannelShell) session.openChannel("shell");
            int[] initial = size;
            channel.setPtyType("xterm-256color", initial[0], initial[1], 0, 0);
            try (InputStream output = channel.getInputStream()) {
                OutputStream stdin = channel.getOutputStream();
                channel.connect(TIMEOUT_MS);
                if (closed.get()) return;
                shell = channel;
                input = stdin;
                if (initial != size) queue(this::applySize);
                listener.onStatus("Connected");
                stats.scheduleWithFixedDelay(this::pollStats, 0, 4, java.util.concurrent.TimeUnit.SECONDS);
                byte[] buffer = new byte[8192];
                int count;
                while (!closed.get() && (count = output.read(buffer)) != -1) {
                    synchronized (ptyStateLock) {
                        ptyReadiness.output(buffer, count);
                        ptyPrompt.output(buffer, count);
                        activity.output(buffer, count, android.os.SystemClock.elapsedRealtime());
                        if (ptyReadiness.readyGeneration() >= 0 || ptyPrompt.readyGeneration() >= 0) activity.prompt();
                        reportBusy();
                        scheduleQuietCheck(ShellActivity.QUIET_MS);
                        clearFinishedEdit();
                        if (awaitingSubmittedPrompt) {
                            if (ptyReadiness.isHardBusy() || ptyReadiness.busyGeneration() != submissionBusyGeneration)
                                submissionSawBusy = true;
                            boolean integratedPrompt = submissionSawBusy && ptyReadiness.readyGeneration() >= 0;
                            boolean bashPrompt = ptyPrompt.sawSubmitCycle()
                                    && (ptyReadiness.readyGeneration() >= 0 || ptyPrompt.readyGeneration() >= 0);
                            if (integratedPrompt || bashPrompt) {
                                dirtyUserEdit = false;
                                awaitingSubmittedPrompt = false;
                                submissionSawBusy = false;
                            }
                        }
                        PtyCommandCapture capture = ptyCapture;
                        byte[] shown = ptyDisplayFilter == null ? Arrays.copyOf(buffer, count)
                                : ptyDisplayFilter.accept(buffer, count);
                        if (ptyDisplayFilter != null && ptyDisplayFilter.isFinished()) ptyDisplayFilter = null;
                        scheduleDisplayFlush();
                        if (shown.length > 0) listener.onOutput(shown);
                        // Queue the terminal output before exposing completion to the AI worker.
                        if (capture != null) capture.accept(buffer, count);
                    }
                }
                if (!closed.get()) {
                    long deadline = android.os.SystemClock.elapsedRealtime() + 500;
                    while (!closed.get() && !channel.isClosed()
                            && android.os.SystemClock.elapsedRealtime() < deadline) {
                        Thread.sleep(25);
                    }
                    remoteShellExited = !closed.get() && channel.getExitStatus() >= 0;
                }
            }
        } catch (Exception failure) {
            if (!closed.get()) listener.onStatus("SSH error: " + failure.getMessage());
        } finally {
            Arrays.fill(secret, (byte) 0);
            if (!closed.get()) filesLost();
            if (!socketEnded && socketFailure == null) lostInBackground = background || unverified;
            if (lostInBackground) trace.lost(android.os.SystemClock.elapsedRealtime());
            closed.set(true);
            synchronized (ptyStateLock) {
                activity.closed();
                reportBusy();
                if (ptyDisplayFilter != null) {
                    byte[] remaining = ptyDisplayFilter.drain();
                    ptyDisplayFilter = null;
                    if (remaining.length > 0) listener.onOutput(remaining);
                }
            }
            writer.shutdownNow();
            displayTimer.shutdownNow();
            stats.shutdownNow();
            input = null;
            shell = null;
            if (session != null) session.disconnect();
            listener.onClosed();
        }
    }

    private static void requireUnlockable(JSch client, byte[] privateKey, byte[] secret)
            throws com.jcraft.jsch.JSchException {
        byte[] keyCopy = privateKey.clone();
        byte[] passphrase = secret.clone();
        com.jcraft.jsch.KeyPair pair = null;
        try {
            pair = com.jcraft.jsch.KeyPair.load(client, keyCopy, null);
            if (pair.isEncrypted() && !pair.decrypt(passphrase)) {
                throw new com.jcraft.jsch.JSchException("Key passphrase rejected");
            }
        } finally {
            Arrays.fill(keyCopy, (byte) 0);
            Arrays.fill(passphrase, (byte) 0);
            if (pair != null) pair.dispose();
        }
    }

    private void reportBusy() {
        boolean busy = activity.busy();
        if (busy == reportedBusy) return;
        reportedBusy = busy;
        listener.onBusy(busy);
    }

    private void scheduleQuietCheck(long delay) {
        if (quietCheck != null || !activity.awaitingPrompt() || displayTimer.isShutdown()) return;
        try {
            quietCheck = displayTimer.schedule(() -> {
                synchronized (ptyStateLock) {
                    quietCheck = null;
                    long now = android.os.SystemClock.elapsedRealtime();
                    long remaining = activity.quietRemaining(now);
                    if (remaining > 0) scheduleQuietCheck(remaining);
                    else {
                        activity.quiet(now);
                        reportBusy();
                    }
                }
            }, delay, java.util.concurrent.TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException ignored) { }
    }

    /** Called under ptyStateLock; a slow peer must not hide an ordinary partial prompt. */
    private void scheduleDisplayFlush() {
        if (displayFlush != null) displayFlush.cancel(false);
        PtyDisplayFilter current = ptyDisplayFilter;
        if (current == null || !current.hasPending() || displayTimer.isShutdown()) return;
        try {
            long delay = current.hasEchoPrefix() ? 2000 : 150;
            displayFlush = displayTimer.schedule(() -> {
                synchronized (ptyStateLock) {
                    if (ptyDisplayFilter != current) return;
                    byte[] remaining = current.flushPending();
                    if (remaining.length > 0) listener.onOutput(remaining);
                }
            }, delay, java.util.concurrent.TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException ignored) { }
    }

    private void pollStats() {
        Session active = session;
        if (background || closed.get() || active == null || !active.isConnected()) return;
        ChannelExec channel = null;
        // Read before the request too: a channel may be released while the server is refusing.
        boolean filesBefore = filesOpen();
        try {
            channel = (ChannelExec) active.openChannel("exec");
            channel.setCommand("LC_ALL=C; export LC_ALL; "
                    + "awk -F= '$1 == \"ID\" {gsub(/\"/, \"\", $2); print \"NETCATTY_OS=\" $2; exit}' /etc/os-release 2>/dev/null; "
                    + "nc_sample() { awk '/^cpu /{printf \"C %.0f %.0f\\n\",$2+$3+$4+$5+$6+$7+$8+$9,$5+$6}' /proc/stat; "
                    + "awk 'NR>2{sub(/^[ \\t]+/, \"\"); split($0,a,\":\"); if(a[1]!=\"lo\" && a[1]!~/^(veth|docker|br-)/){split(a[2],f); rx+=f[1]; tx+=f[9]}} END{printf \"N %.0f %.0f\\n\",rx,tx}' /proc/net/dev; "
                    + "awk '{print \"U\",$1}' /proc/uptime; }; "
                    + "nc_sample 2>/dev/null; sleep 1; nc_sample 2>/dev/null; "
                    + "echo \"CORES $(nproc 2>/dev/null || grep -c '^processor' /proc/cpuinfo 2>/dev/null)\"; "
                    + "awk '/^MemTotal:/{t=$2} /^MemFree:/{f=$2} /^Buffers:/{b=$2} /^Cached:/{c+=$2} /^SReclaimable:/{c+=$2} END{printf \"M %.0f %.0f %.0f %.0f\\n\",t,f,b,c}' /proc/meminfo 2>/dev/null; "
                    + "df -P -k / 2>/dev/null | awk 'NR==2{print \"D\",$2,$3,$5}'; "
                    + "awk '{printf \"F %.0f %s\\n\",$1-$2,$3}' /proc/sys/fs/file-nr 2>/dev/null");
            channel.setInputStream(null);
            InputStream result = channel.getInputStream();
            long requested = System.nanoTime();
            channel.connect(TIMEOUT_MS);
            long latency = Math.max(0, (System.nanoTime() - requested + 500_000) / 1_000_000);
            java.io.ByteArrayOutputStream data = new java.io.ByteArrayOutputStream();
            byte[] buffer = new byte[512];
            long deadline = android.os.SystemClock.elapsedRealtime() + TIMEOUT_MS;
            while (!closed.get() && data.size() < 2048) {
                int available = result.available();
                if (available > 0) {
                    int count = result.read(buffer, 0, Math.min(buffer.length, available));
                    if (count < 0) break;
                    data.write(buffer, 0, count);
                } else if (channel.isClosed()) {
                    break;
                } else if (android.os.SystemClock.elapsedRealtime() >= deadline) {
                    throw new IOException("Statistics request timed out");
                } else {
                    Thread.sleep(100);
                }
            }
            ServerStats parsed = ServerStats.parse(new String(data.toByteArray(), StandardCharsets.UTF_8), latency);
            if (!closed.get() && !parsed.distro.isEmpty()) listener.onDistro(parsed.distro);
            if (!parsed.isEmpty()) statsWorked = true;
            if (!closed.get()) listener.onStats(parsed.isEmpty() ? null : parsed);
        } catch (Exception failure) {
            // File channels can fill the server's session limit for a while; the last values stay meanwhile.
            boolean full = statsWorked && FilesAccess.refused(failure) && (filesBefore || filesOpen());
            if (!closed.get() && !full) listener.onStats(null);
        } finally {
            if (channel != null) channel.disconnect();
        }
    }

    /**
     * Called under ptyStateLock. A key without Enter (F10, q, mouse input) can leave a full-screen program too:
     * a whole prompt cycle printed after the last input means the edited line is gone.
     */
    private void clearFinishedEdit() {
        if (dirtyUserEdit && !redrawnEdit && pendingUserWrites == 0 && ptyPrompt.sawSubmitCycle()
                && (ptyReadiness.readyGeneration() >= 0 || ptyPrompt.readyGeneration() >= 0)) {
            dirtyUserEdit = false;
            awaitingSubmittedPrompt = false;
            submissionSawBusy = false;
        }
    }

    /** Chooses the failure for an unverified shell: bootstrap confirmation when the prompt looks ready, else not-ready. */
    private IOException notReady(boolean allowLikelyPrompt) {
        synchronized (ptyStateLock) {
            if (!allowLikelyPrompt && !ptyReadiness.isHardBusy() && ptyPrompt.readyGeneration() >= 0) {
                return new AgentLoop.BootstrapRequired();
            }
        }
        return allowLikelyPrompt ? new AgentLoop.ShellNotReady()
                : new AgentLoop.ShellNotReady("The shell prompt was not detected. ");
    }

    /** Executes a POSIX shell command in the existing terminal, when readiness is known. */
    String executeAgentInPty(String command, java.util.function.BooleanSupplier valid, boolean allowLikelyPrompt,
                             java.util.function.LongConsumer elapsed) throws IOException, InterruptedException {
        if (command == null || command.trim().isEmpty() || command.length() > 4000
                || command.indexOf('\0') >= 0 || command.indexOf('\r') >= 0) {
            throw new AgentLoop.CommandNotSent("Invalid command.");
        }
        byte[] random = new byte[16];
        new java.security.SecureRandom().nextBytes(random);
        StringBuilder encoded = new StringBuilder();
        for (byte value : random) encoded.append(String.format(Locale.ROOT, "%02x", value & 0xff));
        String marker = encoded.toString();
        PtyCommandCapture capture = new PtyCommandCapture(marker);
        // The entire command must travel as one printable terminal line. Literal newlines or
        // control bytes can be interpreted by the foreground terminal before the shell sees quotes.
        String script = PtyCommandCapture.agentScript(marker, promptNonce, command, false);
        String encodedPlain = PtyCommandCapture.agentScript(marker, promptNonce, command, true);
        // The plain variant is the longer of the two, so the limit holds for whichever is sent.
        if (encodedPlain.getBytes(StandardCharsets.UTF_8).length > 4000) {
            throw new AgentLoop.CommandNotSent("Command is too long for the terminal.");
        }
        String shortScript = PtyCommandCapture.shortScript(marker, command);
        String plainScript = shortScript != null && shortScript.getBytes(StandardCharsets.UTF_8).length <= 4000
                ? shortScript : encodedPlain;
        // A command's end marker can arrive just before the shell redraws its next prompt.
        long promptDeadline = android.os.SystemClock.elapsedRealtime() + 2000;
        while (true) {
            if (Thread.currentThread().isInterrupted() || !valid.getAsBoolean()) throw new InterruptedException();
            synchronized (ptyStateLock) {
                if (closed.get()) throw new AgentLoop.SessionClosed();
                if (pendingUserWrites == 0 && !dirtyUserEdit && ptyCapture == null && (ptyReadiness.readyGeneration() >= 0
                        || (allowLikelyPrompt && !ptyReadiness.isHardBusy() && ptyPrompt.readyGeneration() >= 0))) break;
            }
            if (android.os.SystemClock.elapsedRealtime() >= promptDeadline) throw notReady(allowLikelyPrompt);
            Thread.sleep(25);
        }
        java.util.concurrent.atomic.AtomicBoolean abandoned = new java.util.concurrent.atomic.AtomicBoolean();
        java.util.concurrent.Future<?> dispatched;
        try {
            synchronized (ptyStateLock) {
                final long inputGeneration = userInputGeneration;
                final long promptGeneration = ptyReadiness.readyGeneration();
                final long likelyPromptGeneration = allowLikelyPrompt && !ptyReadiness.isHardBusy()
                        ? ptyPrompt.readyGeneration() : -1;
                dispatched = writer.submit(() -> {
                OutputStream stream;
                String line = script;
                boolean clearLine = false;
                synchronized (ptyStateLock) {
                    if (abandoned.get() || Thread.currentThread().isInterrupted() || closed.get()
                            || !valid.getAsBoolean() || input == null || ptyCapture != null
                            || pendingUserWrites != 0 || dirtyUserEdit || inputGeneration != userInputGeneration) {
                        throw new java.util.concurrent.CompletionException(notReady(allowLikelyPrompt));
                    }
                    // The form follows the prompt consumed here; consuming resets what tells them apart.
                    if (!ptyReadiness.consume(promptGeneration)) {
                        boolean plain = ptyPrompt.plain();
                        if (!(allowLikelyPrompt && !ptyReadiness.isHardBusy()
                                && ptyPrompt.consume(likelyPromptGeneration))) {
                            throw new java.util.concurrent.CompletionException(notReady(allowLikelyPrompt));
                        }
                        if (plain) {
                            // Typed text the estimate cannot see must not be joined to the command.
                            clearLine = true;
                            line = plainScript;
                        }
                    }
                    ptyCapture = capture;
                    captureUserTyped = false;
                    captureInputSubmitted = false;
                    captureInterrupted = false;
                    if (strayReply) clearLine = true;
                    strayReply = false;
                    ptyPrompt.userInput();
                    activity.submit();
                    reportBusy();
                    if (ptyDisplayFilter != null) {
                        byte[] remaining = ptyDisplayFilter.drain();
                        if (remaining.length > 0) listener.onOutput(remaining);
                    }
                    ptyDisplayFilter = new PtyDisplayFilter(line, marker, command);
                    scheduleDisplayFlush();
                    stream = input;
                }
                try {
                    if (clearLine) stream.write(new byte[] {5, 21});
                    stream.write(line.getBytes(StandardCharsets.UTF_8));
                    stream.flush();
                } catch (IOException failure) {
                    synchronized (ptyStateLock) { if (ptyCapture == capture) ptyCapture = null; }
                    throw new IllegalStateException("Terminal write failed; command may have run.", failure);
                }
                });
            }
        } catch (RejectedExecutionException closedWriter) {
            throw new AgentLoop.SessionClosed();
        }
        long started = android.os.SystemClock.elapsedRealtime();
        try {
            while (true) {
                try {
                    dispatched.get(50, java.util.concurrent.TimeUnit.MILLISECONDS);
                    break;
                } catch (java.util.concurrent.TimeoutException pending) {
                    if (closed.get()) {
                        throw interrupted(capture, "The SSH session closed before the command finished.", true);
                    }
                    if (android.os.SystemClock.elapsedRealtime() - started >= DISPATCH_LIMIT_MS) {
                        throw interrupted(capture, "Terminal dispatch timed out.", false);
                    }
                }
            }
            long promptBack = 0;
            long reported = 0;
            while (!capture.isFinished()) {
                if (Thread.currentThread().isInterrupted() || !valid.getAsBoolean()) throw new InterruptedException();
                long now = android.os.SystemClock.elapsedRealtime();
                if (closed.get()) throw interrupted(capture, "The SSH session closed before the command finished.", true);
                if (ptyCapture != capture) throw interrupted(capture, "Terminal output capture was lost.", false);
                if (now - started >= COMPLETION_LIMIT_MS) {
                    throw interrupted(capture, "The command has not finished after 30 minutes.", false);
                }
                if (!capture.isStarted() && now - started >= DISPATCH_LIMIT_MS) {
                    throw interrupted(capture, "The shell did not start the command within 30 seconds.", false);
                }
                boolean back;
                synchronized (ptyStateLock) {
                    back = ptyReadiness.readyGeneration() >= 0
                            || (captureInterrupted && ptyPrompt.readyGeneration() >= 0);
                }
                if (!back) promptBack = 0;
                else if (promptBack == 0) promptBack = now;
                else if (now - promptBack >= PROMPT_BACK_MS && !capture.isFinished()) {
                    throw interrupted(capture, "The shell returned to its prompt without finishing the command.", false);
                }
                long seconds = (now - started) / 1000;
                if (seconds != reported) {
                    reported = seconds;
                    elapsed.accept(seconds);
                }
                Thread.sleep(50);
            }
            if (!valid.getAsBoolean()) throw new InterruptedException();
            synchronized (ptyStateLock) {
                return capture.result() + (captureUserTyped
                        ? "\n[The user typed into the terminal while this command ran; the output may include that input.]"
                        : "");
            }
        } catch (java.util.concurrent.ExecutionException failure) {
            Throwable cause = failure.getCause();
            if (cause instanceof java.util.concurrent.CompletionException) cause = cause.getCause();
            if (cause instanceof AgentLoop.BootstrapRequired) throw (AgentLoop.BootstrapRequired) cause;
            if (cause instanceof AgentLoop.ShellNotReady) throw (AgentLoop.ShellNotReady) cause;
            throw interrupted(capture, "Terminal write failed.", closed.get());
        } finally {
            synchronized (ptyStateLock) {
                abandoned.set(true);
                if (ptyCapture == capture) ptyCapture = null;
                if (capture.isFinished() && captureUserTyped && captureInputSubmitted && awaitingSubmittedPrompt) {
                    submissionSawBusy = true;
                    if (ptyReadiness.readyGeneration() >= 0) {
                        dirtyUserEdit = false;
                        awaitingSubmittedPrompt = false;
                        submissionSawBusy = false;
                    }
                }
            }
            dispatched.cancel(true);
        }
    }

    private static AgentLoop.CommandInterrupted interrupted(PtyCommandCapture capture, String reason,
                                                           boolean sessionClosed) {
        return new AgentLoop.CommandInterrupted(reason, capture.partial(), sessionClosed);
    }

    void writeReply(byte[] bytes) {
        synchronized (ptyStateLock) {
            if (closed.get()) return;
            // The terminal's own answers (cursor position, device attributes, focus) are not edits of the line.
            OutputStream stream = input;
            if (stream == null) return;
            strayReply = true;
            byte[] copy = bytes.clone();
            queue(() -> {
                try {
                    stream.write(copy);
                    stream.flush();
                } catch (IOException failure) {
                    close();
                }
            });
        }
    }

    private void noteCaptureInput() {
        PtyCommandCapture capture = ptyCapture;
        if (capture != null && !capture.isFinished()) {
            captureUserTyped = true;
            captureInputSubmitted = false;
        }
    }

    /** Invalidate pending AI dispatch as soon as the WebView input bridge receives user input. */
    boolean noteUserInput() {
        synchronized (ptyStateLock) {
            if (closed.get()) return false;
            pendingUserWrites++;
            dirtyUserEdit = true;
            awaitingSubmittedPrompt = false;
            submissionSawBusy = false;
            userInputGeneration++;
            ptyReadiness.userInput();
            ptyPrompt.userInput();
            noteCaptureInput();
            return true;
        }
    }

    void finishNotedInput() {
        synchronized (ptyStateLock) {
            pendingUserWrites--;
            clearFinishedEdit();
        }
    }

    public void write(byte[] bytes) {
        synchronized (ptyStateLock) {
            userInputGeneration++;
            dirtyUserEdit = true;
            awaitingSubmittedPrompt = false;
            submissionSawBusy = false;
            final long writeGeneration = userInputGeneration;
            ptyReadiness.userInput();
            ptyPrompt.userInput();
            noteCaptureInput();
            // Ash lists completions and then reprints the prompt before the typed text.
            redrawnEdit = false;
            for (byte value : bytes) if (value == '\t') redrawnEdit = true;
            OutputStream stream = input;
            if (stream == null || closed.get()) return;
            if (ptyCapture != null && !ptyCapture.isFinished() && bytes.length > 0) {
                boolean escape = false;
                for (byte value : bytes) {
                    if (value == 27) escape = true;
                    if (value == 3) captureInterrupted = true;
                }
                int last = bytes[bytes.length - 1];
                captureInputSubmitted = !escape && (last == 13 || last == 10 || last == 3);
            }
            activity.input(bytes);
            reportBusy();
            byte[] copy = bytes.clone();
            pendingUserWrites++;
            try {
                writer.execute(() -> {
                    synchronized (ptyStateLock) {
                        ptyReadiness.userInput();
                        ptyPrompt.userInput();
                        // Only a submitted line or Ctrl-C can end a possibly edited prompt.
                        // Escape sequences, including bracketed paste, remain dirty.
                        if (copy.length > 0) {
                            int last = copy[copy.length - 1] & 255;
                            boolean hasEscape = false;
                            for (byte b : copy) if (b == 27) { hasEscape = true; break; }
                            if (writeGeneration == userInputGeneration && !hasEscape
                                    && (last == 13 || last == 10 || last == 3)) {
                                awaitingSubmittedPrompt = true;
                                submissionSawBusy = ptyReadiness.isHardBusy();
                                submissionBusyGeneration = ptyReadiness.busyGeneration();
                            }
                        }
                    }
                    try {
                        stream.write(copy);
                        stream.flush();
                    } catch (IOException failure) {
                        close();
                    } finally {
                        // The prompt can arrive before this write is counted as done.
                        finishNotedInput();
                    }
                });
            } catch (RejectedExecutionException ignored) {
                pendingUserWrites--;
            }
        }
    }

    public void resize(int columns, int rows) {
        if (columns <= 0 || rows <= 0) return;
        int[] previous = size;
        if (previous != null && previous[0] == columns && previous[1] == rows) return;
        synchronized (ptyStateLock) {
            if (!dirtyUserEdit && pendingUserWrites == 0) ptyPrompt.expectResize();
            // Ash redraws on resize too, and can hold the typed text back until its next output.
            else redrawnEdit = true;
        }
        size = new int[] { columns, rows };
        if (shell != null) queue(this::applySize);
    }

    private void applySize() {
        ChannelShell channel = shell;
        int[] current = size;
        if (channel != null) channel.setPtySize(current[0], current[1], 0, 0);
    }

    private void queue(Runnable operation) {
        try {
            writer.execute(operation);
        } catch (RejectedExecutionException ignored) {
            // The peer closed the connection while this event was in flight.
        }
    }

    @Override public synchronized void close() {
        if (!closed.compareAndSet(false, true)) return;
        synchronized (ptyStateLock) {
            ptyReadiness.userInput();
            ptyPrompt.userInput();
            ptyCapture = null;
            activity.closed();
            reportBusy();
        }
        writer.shutdownNow();
        displayTimer.shutdownNow();
        stats.shutdownNow();
        if (worker != null) worker.interrupt();
        Session active = session;
        if (active != null) new Thread(active::disconnect, "ssh-close").start();
    }

    private final class Sockets implements com.jcraft.jsch.SocketFactory {
        @Override public java.net.Socket createSocket(String host, int port) throws IOException {
            long deadline = android.os.SystemClock.elapsedRealtime() + connectPatienceMs;
            while (true) {
                java.net.Socket socket = new java.net.Socket();
                try {
                    socket.connect(new java.net.InetSocketAddress(host, port), TIMEOUT_MS);
                    return socket;
                } catch (IOException failure) {
                    socket.close();
                    if (closed.get() || android.os.SystemClock.elapsedRealtime() >= deadline) throw failure;
                    try {
                        Thread.sleep(1000);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw failure;
                    }
                }
            }
        }

        @Override public InputStream getInputStream(java.net.Socket socket) throws IOException {
            return new java.io.FilterInputStream(socket.getInputStream()) {
                @Override public int read() throws IOException {
                    byte[] single = new byte[1];
                    int count = read(single, 0, 1);
                    return count <= 0 ? -1 : single[0] & 255;
                }

                @Override public int read(byte[] target, int offset, int length) throws IOException {
                    try {
                        int count = in.read(target, offset, length);
                        if (count < 0) socketClosed(null);
                        else socketReceived();
                        return count;
                    } catch (java.net.SocketTimeoutException quiet) {
                        socketSilent = true;
                        throw quiet;
                    } catch (IOException failure) {
                        socketClosed(failure);
                        throw failure;
                    }
                }
            };
        }

        @Override public OutputStream getOutputStream(java.net.Socket socket) throws IOException {
            return new java.io.FilterOutputStream(socket.getOutputStream()) {
                @Override public void write(int value) throws IOException {
                    write(new byte[] {(byte) value}, 0, 1);
                }

                @Override public void write(byte[] source, int offset, int length) throws IOException {
                    try {
                        out.write(source, offset, length);
                    } catch (IOException failure) {
                        socketClosed(failure);
                        throw failure;
                    }
                }
            };
        }
    }

    // One pin per endpoint, even if the server offers a different key algorithm.
    private final class Pins implements HostKeyRepository {
        @Override public int check(String host, byte[] key) {
            String endpoint = host.toLowerCase(Locale.ROOT);
            try {
                byte[] digest = MessageDigest.getInstance("SHA-256").digest(key);
                String fingerprint = "SHA256:" + Base64.getEncoder().withoutPadding().encodeToString(digest);
                synchronized (PIN_LOCK) {
                    String saved = readPins().getProperty(endpoint);
                    if (closed.get()) return NOT_INCLUDED;
                    if (saved != null) return saved.equals(fingerprint) ? OK : CHANGED;
                }
                if (!listener.confirmHost(Tr.t("Verify this host key with the server administrator before trusting it.") + "\n\n"
                        + host + "\n" + fingerprint)) return NOT_INCLUDED;

                synchronized (PIN_LOCK) {
                    if (closed.get()) return NOT_INCLUDED;
                    // Another session may have saved a pin while the dialog was open.
                    Properties pins = readPins();
                    String saved = pins.getProperty(endpoint);
                    if (saved != null) return saved.equals(fingerprint) ? OK : CHANGED;
                    pins.setProperty(endpoint, fingerprint);
                    File staging = new File(knownHosts.getPath() + ".new");
                    try (OutputStream out = Files.newOutputStream(staging.toPath())) {
                        pins.store(out, "Netcatty SSH host fingerprints");
                    }
                    Files.move(staging.toPath(), knownHosts.toPath(),
                            StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                    return OK;
                }
            } catch (IOException | NoSuchAlgorithmException failure) {
                throw new IllegalStateException("Cannot verify or save SSH host key", failure);
            }
        }

        private Properties readPins() throws IOException {
            Properties pins = new Properties();
            if (!Files.notExists(knownHosts.toPath())) {
                try (InputStream in = Files.newInputStream(knownHosts.toPath())) {
                    pins.load(in);
                }
            }
            return pins;
        }

        @Override public String getKnownHostsRepositoryID() { return knownHosts.getName(); }
        @Override public HostKey[] getHostKey() { return new HostKey[0]; }
        @Override public HostKey[] getHostKey(String host, String type) { return getHostKey(); }
        @Override public void add(HostKey key, UserInfo ui) { throw new UnsupportedOperationException(); }
        @Override public void remove(String host, String type) { throw new UnsupportedOperationException(); }
        @Override public void remove(String host, String type, byte[] key) { throw new UnsupportedOperationException(); }
    }
}
