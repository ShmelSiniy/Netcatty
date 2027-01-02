package io.github.shmelsiniy.netcatty.android;

import com.jcraft.jsch.ChannelSftp;
import com.jcraft.jsch.JSchException;
import com.jcraft.jsch.Session;

import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

final class FilesAccess {
    private static final int CONNECT_MS = 15000;
    private static final long SUSPECT_NANOS = TimeUnit.SECONDS.toNanos(5);
    private static final Set<String> SHELL_ENDPOINTS = ConcurrentHashMap.newKeySet();

    private final Session session;
    private final String endpoint;
    private volatile long requested;
    private ShellFiles.Probe probe;
    private Boolean shell;

    FilesAccess(Session session) {
        this.session = session;
        endpoint = session.getUserName() + "@" + session.getHost().toLowerCase(Locale.ROOT) + ":" + session.getPort();
    }

    synchronized RemoteFiles open() throws Exception {
        if (shell != null) return shell ? new ShellFiles(session, probe) : subsystem();
        boolean dropbear = String.valueOf(session.getServerVersion()).toLowerCase(Locale.ROOT).contains("dropbear");
        if (SHELL_ENDPOINTS.contains(endpoint)) return commands();
        if (dropbear) {
            probe = ShellFiles.probe(session);
            if (!probe.server) return commands();
        }
        try {
            RemoteFiles result = subsystem();
            shell = false;
            return result;
        } catch (Exception refused) {
            // A refused channel says nothing about SFTP: the server's session limit may be reached just now.
            if (!session.isConnected() || refused(refused)) throw refused;
            return commands();
        }
    }

    /** The server did not open another channel on this connection. */
    static boolean refused(Exception failure) {
        return failure instanceof JSchException && "channel is not opened.".equals(failure.getMessage());
    }

    void lost() {
        long since = requested;
        if (since != 0 && System.nanoTime() - since < SUSPECT_NANOS) SHELL_ENDPOINTS.add(endpoint);
    }

    private RemoteFiles commands() throws Exception {
        if (probe == null) probe = ShellFiles.probe(session);
        shell = true;
        return new ShellFiles(session, probe);
    }

    private RemoteFiles subsystem() throws Exception {
        ChannelSftp channel = (ChannelSftp) session.openChannel("sftp");
        boolean opened = false;
        requested = System.nanoTime();
        try {
            channel.connect(CONNECT_MS);
            opened = true;
            requested = 0;
        } catch (JSchException failure) {
            if (refused(failure)) requested = 0;
            throw failure;
        } finally {
            if (!opened) channel.disconnect();
        }
        return new SftpFiles(channel);
    }
}
