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
        void onStats(String stats);
        void onDistro(String distro);
        boolean confirmHost(String message);
        void onClosed();
    }

    private static final int TIMEOUT_MS = 15000;
    private static final Object PIN_LOCK = new Object();
    private final File knownHosts;
    private final Listener listener;
    private final AtomicBoolean closed = new AtomicBoolean();
    private final PtyReadiness ptyReadiness = new PtyReadiness();
    private final PtyPromptHeuristic ptyPrompt = new PtyPromptHeuristic();
    private final Object ptyStateLock = new Object();
    private long userInputGeneration;
    private int pendingUserWrites;
    private boolean dirtyUserEdit;
    private boolean awaitingSubmittedPrompt;
    private boolean submissionSawBusy;
    private long submissionBusyGeneration;
    private volatile PtyCommandCapture ptyCapture;
    private PtyDisplayFilter ptyDisplayFilter;
    private final java.util.concurrent.ScheduledExecutorService displayTimer = Executors.newSingleThreadScheduledExecutor();
    private java.util.concurrent.ScheduledFuture<?> displayFlush;
    private final ExecutorService writer = Executors.newSingleThreadExecutor();
    private volatile Session session;
    private volatile OutputStream input;
    private volatile ChannelShell shell;
    private volatile Thread worker;
    private volatile int[] size;
    private final java.util.concurrent.ScheduledExecutorService stats = Executors.newSingleThreadScheduledExecutor();

    public SshTerminalSession(File knownHosts, Listener listener) {
        this.knownHosts = knownHosts;
        this.listener = listener;
    }

    public void connect(String host, int port, String username, String password, int columns, int rows) {
        connect(host, port, username, password, columns, rows, null);
    }

    synchronized void connect(String host, int port, String username, String password,
                              int columns, int rows, KeySource key) {
        if (worker != null || closed.get()) throw new IllegalStateException("Session already used");
        synchronized (ptyStateLock) { ptyPrompt.setUser(username); }
        size = new int[] { columns, rows };
        byte[] secret = password.getBytes(StandardCharsets.UTF_8);
        worker = new Thread(() -> run(host, port, username, secret, key), "ssh-shell");
        worker.start();
    }

    private void run(String host, int port, String username, byte[] secret, KeySource key) {
        try {
            if (closed.get()) return;
            listener.onStatus("Connecting...");
            JSch client = new JSch();
            client.setHostKeyRepository(new Pins());
            session = client.getSession(username, host, port);
            session.setConfig("StrictHostKeyChecking", "yes");
            session.setConfig("PreferredAuthentications", key == null ? "password" : "publickey");
            session.setServerAliveInterval(30000);
            if (closed.get()) return;
            try {
                if (key == null) {
                    session.setPassword(secret);
                } else {
                    byte[] privateKey = null;
                    try {
                        privateKey = key.read();
                        client.addIdentity("Keychain", privateKey, null, secret);
                    } catch (Exception | LinkageError failure) {
                        if (!closed.get()) listener.onStatus("Cannot unlock SSH key. Check its format and passphrase.");
                        return;
                    } finally {
                        if (privateKey != null) Arrays.fill(privateKey, (byte) 0);
                    }
                }
                Arrays.fill(secret, (byte) 0);
                if (closed.get()) return;
                session.connect(TIMEOUT_MS);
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
                stats.scheduleWithFixedDelay(this::pollStats, 0, 15, java.util.concurrent.TimeUnit.SECONDS);
                byte[] buffer = new byte[8192];
                int count;
                while (!closed.get() && (count = output.read(buffer)) != -1) {
                    synchronized (ptyStateLock) {
                        ptyReadiness.output(buffer, count);
                        ptyPrompt.output(buffer, count);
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
            }
        } catch (Exception failure) {
            if (!closed.get()) listener.onStatus("SSH error: " + failure.getMessage());
        } finally {
            Arrays.fill(secret, (byte) 0);
            closed.set(true);
            synchronized (ptyStateLock) {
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
        if (closed.get() || active == null || !active.isConnected()) return;
        ChannelExec channel = null;
        try {
            channel = (ChannelExec) active.openChannel("exec");
            // Linux system-wide descriptor usage: allocated minus unused, against kernel maximum.
            channel.setCommand("LC_ALL=C; "
                    + "awk -F= '$1 == \"ID\" {gsub(/\"/, \"\", $2); print \"NETCATTY_OS=\" $2; exit}' /etc/os-release 2>/dev/null; "
                    + "(awk '/^cpu /{print $2+$3+$4+$5+$6+$7+$8, $5+$6}' /proc/stat; sleep 1; awk '/^cpu /{print $2+$3+$4+$5+$6+$7+$8, $5+$6}' /proc/stat) | awk 'NR==1{t=$1;i=$2} NR==2 && $1>t{printf \"CPU %.0f%%  \",100*(1-($2-i)/($1-t))}'; "
                    + "awk '/MemTotal:/{t=$2} /MemAvailable:/{a=$2} END{if(t>0)printf \"RAM %.0f%%  \",100*(t-a)/t}' /proc/meminfo 2>/dev/null; "
                    + "awk '{printf \"Load %s  \",$1}' /proc/loadavg 2>/dev/null; "
                    + "df -P / 2>/dev/null | awk 'NR==2{printf \"Disk %s  \",$5}'; "
                    + "awk '{if($3>0)printf \"FD %s/%s (%.0f%%)\\n\",$1-$2,$3,100*($1-$2)/$3}' /proc/sys/fs/file-nr 2>/dev/null");
            channel.setInputStream(null);
            InputStream result = channel.getInputStream();
            channel.connect(TIMEOUT_MS);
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
            String value = new String(data.toByteArray(), StandardCharsets.UTF_8).trim();
            if (value.startsWith("NETCATTY_OS=")) {
                int end = value.indexOf('\n');
                String distro = (end < 0 ? value.substring(12) : value.substring(12, end)).trim();
                if (distro.matches("[A-Za-z0-9._-]{1,40}") && !closed.get()) listener.onDistro(distro);
                value = end < 0 ? "" : value.substring(end + 1).trim();
            }
            if (!closed.get()) listener.onStats(value.isEmpty() ? "Server stats unavailable" : value);
        } catch (Exception ignored) {
            if (!closed.get()) listener.onStats("Server stats unavailable");
        } finally {
            if (channel != null) channel.disconnect();
        }
    }

    /** Executes a POSIX shell command in the existing terminal, when readiness is known. */
    String executeAgentInPty(String command, java.util.function.BooleanSupplier valid, boolean allowLikelyPrompt)
            throws IOException, InterruptedException {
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
        String encodedCommand = Base64.getEncoder().encodeToString(command.getBytes(StandardCharsets.UTF_8));
        String variable = "__nc_" + marker;
        String script = "printf '\\n%s%s\\n' '__NC_" + marker + "' '_S'; "
                + "if " + variable + "=$(printf %s '" + encodedCommand + "' | command base64 -d && printf .); then "
                + "eval \"${" + variable + "%.}\"; else printf '%s\\n' 'Cannot decode command'; false; fi; "
                + "printf '\\n%s%s%s\\n' '__NC_" + marker + "' '_E:' \"$?\"; unset " + variable + "\r";
        if (script.getBytes(StandardCharsets.UTF_8).length > 4000) {
            throw new AgentLoop.CommandNotSent("Command is too long for the terminal.");
        }
        // A command's end marker can arrive just before the shell redraws its next prompt.
        long promptDeadline = android.os.SystemClock.elapsedRealtime() + 2000;
        while (true) {
            if (Thread.currentThread().isInterrupted() || !valid.getAsBoolean()) throw new InterruptedException();
            synchronized (ptyStateLock) {
                if (closed.get()) throw new IOException("SSH session is closed.");
                if (pendingUserWrites == 0 && !dirtyUserEdit && ptyCapture == null && (ptyReadiness.readyGeneration() >= 0
                        || (allowLikelyPrompt && !ptyReadiness.isHardBusy() && ptyPrompt.readyGeneration() >= 0))) break;
            }
            if (android.os.SystemClock.elapsedRealtime() >= promptDeadline) throw new AgentLoop.ShellNotReady();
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
                synchronized (ptyStateLock) {
                    if (abandoned.get() || Thread.currentThread().isInterrupted() || closed.get()
                            || !valid.getAsBoolean() || input == null || ptyCapture != null
                            || pendingUserWrites != 0 || dirtyUserEdit || inputGeneration != userInputGeneration
                            || !(ptyReadiness.consume(promptGeneration)
                            || (allowLikelyPrompt && !ptyReadiness.isHardBusy()
                            && ptyPrompt.consume(likelyPromptGeneration)))) {
                        throw new java.util.concurrent.CompletionException(new AgentLoop.ShellNotReady());
                    }
                    ptyCapture = capture;
                    ptyPrompt.userInput();
                    if (ptyDisplayFilter != null) {
                        byte[] remaining = ptyDisplayFilter.drain();
                        if (remaining.length > 0) listener.onOutput(remaining);
                    }
                    ptyDisplayFilter = new PtyDisplayFilter(script, marker, command);
                    scheduleDisplayFlush();
                    stream = input;
                }
                try {
                    stream.write(script.getBytes(StandardCharsets.UTF_8));
                    stream.flush();
                } catch (IOException failure) {
                    synchronized (ptyStateLock) { if (ptyCapture == capture) ptyCapture = null; }
                    throw new IllegalStateException("Terminal write failed; command may have run.", failure);
                }
                });
            }
        } catch (RejectedExecutionException closedWriter) {
            throw new IOException("SSH session is closed.", closedWriter);
        }
        long deadline = android.os.SystemClock.elapsedRealtime() + 30000;
        try {
            dispatched.get(30, java.util.concurrent.TimeUnit.SECONDS);
            while (!capture.isFinished()) {
                if (ptyCapture != capture) throw new IOException("Terminal input changed; command may still be running.");
                if (closed.get() || !valid.getAsBoolean()) throw new IOException("Session changed; command may still be running.");
                if (android.os.SystemClock.elapsedRealtime() >= deadline) throw new IOException("Command timed out; it may still be running.");
                Thread.sleep(50);
            }
            if (closed.get() || !valid.getAsBoolean() || ptyCapture != capture)
                throw new IOException("Session changed; command may have run.");
            return capture.result();
        } catch (java.util.concurrent.TimeoutException timeout) {
            throw new IOException("Terminal dispatch timed out; command may have run.", timeout);
        } catch (java.util.concurrent.ExecutionException failure) {
            Throwable cause = failure.getCause();
            if (cause instanceof java.util.concurrent.CompletionException) cause = cause.getCause();
            if (cause instanceof AgentLoop.ShellNotReady) throw (AgentLoop.ShellNotReady) cause;
            throw new IOException("Terminal write failed; command may have run.", failure);
        } finally {
            synchronized (ptyStateLock) {
                abandoned.set(true);
                if (ptyCapture == capture) ptyCapture = null;
            }
            dispatched.cancel(true);
        }
    }

    /** Executes a non-interactive command on this SSH connection. */
    String executeAgentCommand(String command) throws IOException, InterruptedException {
        if (command == null || command.trim().isEmpty() || command.length() > 4000
                || command.indexOf('\0') >= 0) throw new IOException("Invalid command.");
        Session active = session;
        if (closed.get() || active == null || !active.isConnected()) throw new IOException("SSH session is closed.");
        ChannelExec channel = null;
        try {
            channel = (ChannelExec) active.openChannel("exec");
            channel.setCommand(command);
            channel.setInputStream(null);
            InputStream stdout = channel.getInputStream();
            InputStream stderr = channel.getErrStream();
            channel.connect(TIMEOUT_MS);
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            java.io.ByteArrayOutputStream err = new java.io.ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            boolean truncated = false;
            long deadline = android.os.SystemClock.elapsedRealtime() + 30000;
            while (true) {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                if (closed.get() || !active.isConnected()) throw new IOException("SSH session ended.");
                for (int streamIndex = 0; streamIndex < 2; streamIndex++) {
                    InputStream stream = streamIndex == 0 ? stdout : stderr;
                    java.io.ByteArrayOutputStream target = streamIndex == 0 ? out : err;
                    int reads = 0;
                    while (stream.available() > 0 && reads++ < 16) {
                        int count = stream.read(buffer, 0, Math.min(buffer.length, stream.available()));
                        if (count < 0) break;
                        int allowed = Math.min(count, Math.max(0, 32768 - out.size() - err.size()));
                        if (allowed > 0) target.write(buffer, 0, allowed);
                        if (allowed < count) truncated = true;
                    }
                }
                if (channel.isClosed() && stdout.available() == 0 && stderr.available() == 0) break;
                if (android.os.SystemClock.elapsedRealtime() >= deadline) throw new IOException("Command timed out.");
                Thread.sleep(50);
            }
            return "Exit status: " + channel.getExitStatus() + "\nstdout:\n"
                    + out.toString("UTF-8") + "\nstderr:\n" + err.toString("UTF-8")
                    + (truncated ? "\n[Output truncated]" : "");
        } catch (com.jcraft.jsch.JSchException failure) {
            throw new IOException("Could not execute SSH command.", failure);
        } finally {
            if (channel != null) channel.disconnect();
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
            ptyCapture = null;
            return true;
        }
    }

    void finishNotedInput() {
        synchronized (ptyStateLock) { pendingUserWrites--; }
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
            ptyCapture = null;
            OutputStream stream = input;
            if (stream == null || closed.get()) return;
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
                        synchronized (ptyStateLock) { pendingUserWrites--; }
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
        synchronized (ptyStateLock) { ptyReadiness.userInput(); ptyPrompt.userInput(); ptyCapture = null; }
        writer.shutdownNow();
        displayTimer.shutdownNow();
        stats.shutdownNow();
        if (worker != null) worker.interrupt();
        Session active = session;
        if (active != null) new Thread(active::disconnect, "ssh-close").start();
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
                if (!listener.confirmHost("Verify this host key with the server administrator before trusting it.\n\n"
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
