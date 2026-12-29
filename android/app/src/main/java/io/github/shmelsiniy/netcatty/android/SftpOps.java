package io.github.shmelsiniy.netcatty.android;

import com.jcraft.jsch.ChannelSftp;
import com.jcraft.jsch.SftpATTRS;
import com.jcraft.jsch.SftpException;
import com.jcraft.jsch.SftpProgressMonitor;

import java.io.ByteArrayInputStream;
import java.io.FilterInputStream;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.LongConsumer;

final class SftpOps {
    static final int MAX_LISTED = 20000;
    static final int MAX_TREE = 20000;
    static final int MAX_DEPTH = 40;

    enum Kind {
        DENIED, MISSING, EXISTS, DIRECTORY, TOO_MANY, TOO_DEEP, SIZE, UNSAFE_NAME, CANCELLED,
        REPLACE_FAILED, NOT_REGULAR, OTHER
    }

    static final class Failure extends Exception {
        final Kind kind;
        final String detail;

        Failure(Kind kind, String detail) {
            super(kind.name());
            this.kind = kind;
            this.detail = detail;
        }
    }

    static final class Listing {
        final List<SftpEntry> entries = new ArrayList<>();
        boolean truncated;
        int unusable;
    }

    static final class Node {
        final List<String> parents;
        final String name;
        final String path;
        final boolean directory;
        final long size;

        Node(List<String> parents, String name, String path, boolean directory, long size) {
            this.parents = parents;
            this.name = name;
            this.path = path;
            this.directory = directory;
            this.size = size;
        }
    }

    static final class Tree {
        final List<Node> nodes = new ArrayList<>();
        long bytes;
        int skipped;
    }

    private SftpOps() {}

    static Failure failure(SftpException error) {
        Kind kind = error.id == ChannelSftp.SSH_FX_PERMISSION_DENIED ? Kind.DENIED
                : error.id == ChannelSftp.SSH_FX_NO_SUCH_FILE ? Kind.MISSING : Kind.OTHER;
        return new Failure(kind, error.getMessage());
    }

    static SftpATTRS find(ChannelSftp channel, String path) throws SftpException {
        try {
            return channel.lstat(SftpPaths.escape(path));
        } catch (SftpException error) {
            if (error.id == ChannelSftp.SSH_FX_NO_SUCH_FILE) return null;
            throw error;
        }
    }

    static SftpEntry entry(String name, SftpATTRS attrs) {
        return new SftpEntry(name, attrs.isDir(), attrs.isLink(), attrs.getSize(),
                (attrs.getMTime() & 0xffffffffL) * 1000L, attrs.getPermissions() & 07777,
                attrs.getUId(), attrs.getGId());
    }

    static Listing list(ChannelSftp channel, String directory, BooleanSupplier cancelled) throws SftpException {
        Listing result = new Listing();
        channel.ls(SftpPaths.escape(directory), item -> {
            String name = item.getFilename();
            if (cancelled.getAsBoolean()) {
                result.truncated = true;
                return ChannelSftp.LsEntrySelector.BREAK;
            }
            if (!SftpPaths.isEntryName(name)) return ChannelSftp.LsEntrySelector.CONTINUE;
            if (result.entries.size() >= MAX_LISTED) {
                result.truncated = true;
                return ChannelSftp.LsEntrySelector.BREAK;
            }
            result.entries.add(entry(name, item.getAttrs()));
            return ChannelSftp.LsEntrySelector.CONTINUE;
        });
        return result;
    }

    private static List<SftpEntry> children(ChannelSftp channel, String directory, BooleanSupplier cancelled)
            throws SftpException, Failure {
        List<SftpEntry> result = new ArrayList<>();
        Failure[] refused = new Failure[1];
        channel.ls(SftpPaths.escape(directory), item -> {
            String name = item.getFilename();
            if (name.equals(".") || name.equals("..")) return ChannelSftp.LsEntrySelector.CONTINUE;
            if (cancelled.getAsBoolean()) refused[0] = new Failure(Kind.CANCELLED, null);
            else if (!SftpPaths.isEntryName(name) || !SftpPaths.isAddressable(name)) {
                refused[0] = new Failure(Kind.UNSAFE_NAME, name);
            } else if (result.size() >= MAX_TREE) refused[0] = new Failure(Kind.TOO_MANY, null);
            else {
                result.add(entry(name, item.getAttrs()));
                return ChannelSftp.LsEntrySelector.CONTINUE;
            }
            return ChannelSftp.LsEntrySelector.BREAK;
        });
        if (refused[0] != null) throw refused[0];
        return result;
    }

    static void newFolder(ChannelSftp channel, String path) throws SftpException, Failure {
        if (find(channel, path) != null) throw new Failure(Kind.EXISTS, SftpPaths.name(path));
        channel.mkdir(path);
    }

    static void rename(ChannelSftp channel, String from, String to) throws SftpException, Failure {
        if (find(channel, to) != null) throw new Failure(Kind.EXISTS, SftpPaths.name(to));
        channel.rename(SftpPaths.escape(from), SftpPaths.escape(to));
    }

    static void delete(ChannelSftp channel, String path, BooleanSupplier cancelled, LongConsumer removed)
            throws SftpException, Failure {
        if (!path.startsWith("/") || !SftpPaths.isEntryName(SftpPaths.name(path))) {
            throw new Failure(Kind.UNSAFE_NAME, path);
        }
        delete(channel, path, cancelled, removed, 0, new int[1]);
    }

    private static void delete(ChannelSftp channel, String path, BooleanSupplier cancelled, LongConsumer removed,
                               int depth, int[] count) throws SftpException, Failure {
        if (cancelled.getAsBoolean()) throw new Failure(Kind.CANCELLED, null);
        SftpATTRS attrs = channel.lstat(SftpPaths.escape(path));
        if (attrs.isDir() && !attrs.isLink()) {
            if (depth >= MAX_DEPTH) throw new Failure(Kind.TOO_DEEP, null);
            for (SftpEntry child : children(channel, path, cancelled)) {
                delete(channel, SftpPaths.join(path, child.name), cancelled, removed, depth + 1, count);
            }
            channel.rmdir(SftpPaths.escape(path));
        } else {
            channel.rm(SftpPaths.escape(path));
        }
        removed.accept(++count[0]);
    }

    static Tree scan(ChannelSftp channel, String path, BooleanSupplier cancelled) throws SftpException, Failure {
        Tree tree = new Tree();
        SftpATTRS attrs = channel.lstat(SftpPaths.escape(path));
        if (!attrs.isDir() || attrs.isLink()) throw new Failure(Kind.NOT_REGULAR, SftpPaths.name(path));
        tree.nodes.add(new Node(Collections.<String>emptyList(), SftpPaths.name(path), path, true, 0));
        scan(channel, path, Collections.singletonList(SftpPaths.name(path)), cancelled, tree, 0);
        return tree;
    }

    private static void scan(ChannelSftp channel, String path, List<String> parents, BooleanSupplier cancelled,
                             Tree tree, int depth) throws SftpException, Failure {
        if (depth >= MAX_DEPTH) throw new Failure(Kind.TOO_DEEP, null);
        for (SftpEntry child : children(channel, path, cancelled)) {
            if (tree.nodes.size() >= MAX_TREE) throw new Failure(Kind.TOO_MANY, null);
            String childPath = SftpPaths.join(path, child.name);
            SftpATTRS attrs = channel.lstat(SftpPaths.escape(childPath));
            if (attrs.isDir() && !attrs.isLink()) {
                tree.nodes.add(new Node(parents, child.name, childPath, true, 0));
                List<String> deeper = new ArrayList<>(parents);
                deeper.add(child.name);
                scan(channel, childPath, deeper, cancelled, tree, depth + 1);
            } else if (attrs.isReg()) {
                tree.nodes.add(new Node(parents, child.name, childPath, false, attrs.getSize()));
                tree.bytes += attrs.getSize();
            } else {
                tree.skipped++;
            }
        }
    }

    static void upload(ChannelSftp channel, InputStream source, String temporary, String target, String backup,
                       boolean replace, long declared, BooleanSupplier cancelled, BooleanSupplier commit,
                       LongConsumer progress)
            throws SftpException, Failure, IOException {
        SftpATTRS existing = find(channel, target);
        check(existing, target, replace);
        int mode = existing != null && !existing.isLink() ? existing.getPermissions() & 0777 : -1;
        if (mode >= 0) {
            channel.put(new ByteArrayInputStream(new byte[0]), SftpPaths.escape(temporary), ChannelSftp.OVERWRITE);
            channel.chmod(mode | 0200, SftpPaths.escape(temporary));
        }
        long[] read = new long[1];
        InputStream counted = new FilterInputStream(source) {
            @Override public int read(byte[] target, int offset, int length) throws IOException {
                int count;
                do count = in.read(target, offset, length);
                while (count == 0 && length > 0);
                if (channel.isClosed()) throw new IOException("channel closed");
                if (count > 0) read[0] += count;
                return count;
            }
        };
        channel.put(counted, SftpPaths.escape(temporary), monitor(cancelled, progress), ChannelSftp.OVERWRITE);
        if (cancelled.getAsBoolean()) throw new Failure(Kind.CANCELLED, null);
        long written = channel.lstat(SftpPaths.escape(temporary)).getSize();
        if (written != read[0] || (declared > 0 && read[0] < declared)) throw new Failure(Kind.SIZE, null);
        if (mode >= 0) channel.chmod(mode, SftpPaths.escape(temporary));
        SftpATTRS current = find(channel, target);
        check(current, target, replace);
        if (!commit.getAsBoolean()) throw new Failure(Kind.CANCELLED, null);
        publish(channel, temporary, target, backup, current != null);
    }

    private static void check(SftpATTRS existing, String target, boolean replace) throws Failure {
        if (existing == null) return;
        if (existing.isDir()) throw new Failure(Kind.DIRECTORY, SftpPaths.name(target));
        if (!replace) throw new Failure(Kind.EXISTS, SftpPaths.name(target));
    }

    private static void publish(ChannelSftp channel, String temporary, String target, String backup, boolean exists)
            throws SftpException, Failure {
        try {
            channel.rename(SftpPaths.escape(temporary), SftpPaths.escape(target));
            return;
        } catch (SftpException refused) {
            if (!exists) throw refused;
        }
        channel.rename(SftpPaths.escape(target), SftpPaths.escape(backup));
        try {
            channel.rename(SftpPaths.escape(temporary), SftpPaths.escape(target));
        } catch (SftpException failed) {
            try {
                channel.rename(SftpPaths.escape(backup), SftpPaths.escape(target));
            } catch (SftpException stranded) {
                throw new Failure(Kind.REPLACE_FAILED, SftpPaths.name(backup));
            }
            throw failed;
        }
        try {
            channel.rm(SftpPaths.escape(backup));
        } catch (SftpException ignored) { }
    }

    static SftpATTRS downloadable(ChannelSftp channel, String path) throws SftpException, Failure {
        SftpATTRS attrs = channel.stat(SftpPaths.escape(path));
        if (attrs.isDir() || attrs.isLink() || attrs.isFifo() || attrs.isSock() || attrs.isChr() || attrs.isBlk()) {
            throw new Failure(Kind.NOT_REGULAR, SftpPaths.name(path));
        }
        return attrs;
    }

    static void download(ChannelSftp channel, String path, OutputStream destination, BooleanSupplier cancelled,
                         LongConsumer progress) throws SftpException, Failure, IOException {
        SftpATTRS before = downloadable(channel, path);
        long[] written = new long[1];
        OutputStream counted = new FilterOutputStream(destination) {
            @Override public void write(byte[] source, int offset, int length) throws IOException {
                if (channel.isClosed()) throw new IOException("channel closed");
                out.write(source, offset, length);
                written[0] += length;
            }
        };
        channel.get(SftpPaths.escape(path), counted, monitor(cancelled, progress));
        if (cancelled.getAsBoolean()) throw new Failure(Kind.CANCELLED, null);
        counted.flush();
        if (before.getSize() > 0 && written[0] != before.getSize()
                && written[0] != channel.stat(SftpPaths.escape(path)).getSize()) {
            throw new Failure(Kind.SIZE, null);
        }
    }

    private static SftpProgressMonitor monitor(BooleanSupplier cancelled, LongConsumer progress) {
        return new SftpProgressMonitor() {
            @Override public void init(int operation, String source, String target, long max) {}
            @Override public boolean count(long bytes) {
                progress.accept(bytes);
                return !cancelled.getAsBoolean();
            }
            @Override public void end() {}
        };
    }
}
