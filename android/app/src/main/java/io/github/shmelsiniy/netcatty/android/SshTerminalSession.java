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
                    listener.onOutput(Arrays.copyOf(buffer, count));
                }
            }
        } catch (Exception failure) {
            if (!closed.get()) listener.onStatus("SSH error: " + failure.getMessage());
        } finally {
            Arrays.fill(secret, (byte) 0);
            closed.set(true);
            writer.shutdownNow();
            stats.shutdownNow();
            input = null;
            shell = null;
            if (session != null) session.disconnect();
            listener.onClosed();
        }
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

    public void write(byte[] bytes) {
        OutputStream stream = input;
        if (stream == null || closed.get()) return;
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

    public void resize(int columns, int rows) {
        if (columns <= 0 || rows <= 0) return;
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
        writer.shutdownNow();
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
