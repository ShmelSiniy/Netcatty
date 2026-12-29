package io.github.shmelsiniy.netcatty.android;

import com.jcraft.jsch.ChannelExec;
import com.jcraft.jsch.JSchException;
import com.jcraft.jsch.Session;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BooleanSupplier;
import java.util.function.LongConsumer;

final class ShellFiles implements RemoteFiles {
    private static final int CONNECT_MS = 15000;
    private static final long COMMAND_MS = 60000;
    private static final long REMOVE_MS = 600000;
    private static final long FINISH_MS = 15000;
    private static final int ERROR_BYTES = 2048;
    private static final int REPLY_BYTES = 65536;
    private static final int LINE_BYTES = 16384;
    private static final int CHUNK = 32768;
    private static final int QUEUE_BYTES = 1 << 20;
    private static final long WAIT_MS = 100;

    static final class Probe {
        final String home;
        final boolean stat;
        final boolean server;

        Probe(String home, boolean stat, boolean server) {
            this.home = home;
            this.stat = stat;
            this.server = server;
        }
    }

    private interface Sink {
        boolean accept(byte[] data, int count) throws IOException;
    }

    private static final class Inbox {
        private final ArrayDeque<byte[]> chunks = new ArrayDeque<>();
        private final ByteArrayOutputStream error = new ByteArrayOutputStream();
        private int queued;
        private long activity;
        private boolean released;

        final OutputStream output = new OutputStream() {
            @Override public void write(int value) throws IOException {
                write(new byte[] {(byte) value}, 0, 1);
            }

            @Override public void write(byte[] source, int offset, int length) throws IOException {
                add(Arrays.copyOfRange(source, offset, offset + length));
            }
        };

        final OutputStream errors = new OutputStream() {
            @Override public void write(int value) {
                write(new byte[] {(byte) value}, 0, 1);
            }

            @Override public void write(byte[] source, int offset, int length) {
                complain(source, offset, length);
            }
        };

        private synchronized void add(byte[] chunk) throws IOException {
            while (queued >= QUEUE_BYTES && !released) pause(200);
            if (released) return;
            chunks.add(chunk);
            queued += chunk.length;
            activity++;
            notifyAll();
        }

        private synchronized void complain(byte[] source, int offset, int length) {
            if (error.size() < ERROR_BYTES) error.write(source, offset, Math.min(length, ERROR_BYTES - error.size()));
            activity++;
        }

        private void pause(long millis) throws IOException {
            try {
                wait(millis);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IOException("Interrupted");
            }
        }

        synchronized byte[] take(long millis) throws IOException {
            if (chunks.isEmpty()) pause(millis);
            byte[] chunk = chunks.poll();
            if (chunk != null) {
                queued -= chunk.length;
                notifyAll();
            }
            return chunk;
        }

        synchronized long activity() {
            return activity;
        }

        synchronized String error() {
            return new String(error.toByteArray(), StandardCharsets.UTF_8).trim();
        }

        synchronized void release() {
            released = true;
            chunks.clear();
            notifyAll();
        }
    }

    private static final class Command {
        final ChannelExec channel;
        final Inbox inbox = new Inbox();
        OutputStream input;

        Command(Session session, String text, boolean writes) throws JSchException, IOException {
            channel = (ChannelExec) session.openChannel("exec");
            boolean started = false;
            try {
                channel.setCommand((ShellSyntax.PATH + text).getBytes(StandardCharsets.UTF_8));
                if (!writes) channel.setInputStream(null);
                channel.setOutputStream(inbox.output);
                channel.setErrStream(inbox.errors);
                if (writes) input = channel.getOutputStream();
                channel.connect(CONNECT_MS);
                started = true;
            } finally {
                if (!started) close();
            }
        }

        void close() {
            inbox.release();
            channel.disconnect();
        }
    }

    private final Session session;
    private final Probe probe;
    private final ReentrantLock writing = new ReentrantLock();
    private volatile boolean aborted;
    private volatile Command active;

    ShellFiles(Session session, Probe probe) {
        this.session = session;
        this.probe = probe;
    }

    static Probe probe(Session session) throws Exception {
        byte[] random = new byte[12];
        new SecureRandom().nextBytes(random);
        StringBuilder token = new StringBuilder();
        for (byte value : random) token.append(String.format(java.util.Locale.ROOT, "%02x", value & 0xff));
        Command command = new Command(session, ShellSyntax.probe(token.toString()), false);
        ByteArrayOutputStream data = new ByteArrayOutputStream();
        try {
            consume(command, (bytes, count) -> {
                data.write(bytes, 0, count);
                return data.size() < REPLY_BYTES;
            }, () -> false, CONNECT_MS);
        } finally {
            command.close();
        }
        String[] lines = new String(data.toByteArray(), StandardCharsets.UTF_8).split("\n");
        boolean posix = false;
        boolean stat = false;
        boolean server = false;
        String home = null;
        for (String line : lines) {
            if (line.equals("NC" + token)) posix = true;
            else if (posix && line.startsWith("H /")) home = line.substring(2);
            else if (posix && line.equals("T")) stat = true;
            else if (posix && line.equals("S")) server = true;
        }
        if (!posix) throw new RemoteFiles.Unavailable();
        return new Probe(home == null ? "/" : home, stat, server);
    }

    private static boolean consume(Command command, Sink sink, BooleanSupplier cancelled, long idleMillis)
            throws IOException, SftpOps.Failure {
        long last = System.nanoTime();
        long seen = command.inbox.activity();
        while (true) {
            if (cancelled.getAsBoolean()) throw new SftpOps.Failure(SftpOps.Kind.CANCELLED, null);
            boolean closed = command.channel.isClosed();
            byte[] chunk = command.inbox.take(closed ? 1 : WAIT_MS);
            if (chunk != null && !sink.accept(chunk, chunk.length)) return false;
            long now = command.inbox.activity();
            if (chunk != null || now != seen) {
                seen = now;
                last = System.nanoTime();
                continue;
            }
            if (closed) return true;
            if (System.nanoTime() - last > TimeUnit.MILLISECONDS.toNanos(idleMillis)) {
                throw new IOException("The server did not answer");
            }
        }
    }

    private static SftpOps.Failure failure(Command command) {
        int status = command.channel.getExitStatus();
        String error = command.inbox.error();
        SftpOps.Kind kind = status == ShellSyntax.MISSING ? SftpOps.Kind.MISSING
                : status == ShellSyntax.EXISTS ? SftpOps.Kind.EXISTS
                : status == ShellSyntax.WRONG_TYPE ? SftpOps.Kind.NOT_REGULAR
                : status == ShellSyntax.DENIED || error.contains("ermission denied")
                || error.contains("Read-only file system") ? SftpOps.Kind.DENIED : SftpOps.Kind.OTHER;
        int line = error.indexOf('\n');
        String detail = line < 0 ? error : error.substring(0, line);
        return new SftpOps.Failure(kind, kind == SftpOps.Kind.OTHER ? detail : null);
    }

    private Command start(String text, boolean writes) throws Exception {
        if (aborted) throw new IOException("Closed");
        Command command = new Command(session, text, writes);
        active = command;
        return command;
    }

    private byte[] run(String text, long idleMillis, BooleanSupplier cancelled) throws Exception {
        Command command = start(text, false);
        ByteArrayOutputStream data = new ByteArrayOutputStream();
        try {
            consume(command, (bytes, count) -> {
                data.write(bytes, 0, Math.min(count, REPLY_BYTES - data.size()));
                return true;
            }, cancelled, idleMillis);
            if (command.channel.getExitStatus() != 0) throw failure(command);
            return data.toByteArray();
        } finally {
            command.close();
            active = null;
        }
    }

    private void run(String text) throws Exception {
        run(text, COMMAND_MS, () -> false);
    }

    private static String quote(String path) throws SftpOps.Failure {
        try {
            return ShellSyntax.quote(path);
        } catch (IllegalArgumentException unsafe) {
            throw new SftpOps.Failure(SftpOps.Kind.UNSAFE_NAME, path);
        }
    }

    private static String checked(String command) throws SftpOps.Failure {
        try {
            return ShellSyntax.command(command);
        } catch (IllegalArgumentException tooLong) {
            throw new SftpOps.Failure(SftpOps.Kind.UNSAFE_NAME, "\u2026");
        }
    }

    private ShellSyntax.Item inspect(String path, boolean follow) throws Exception {
        quote(path);
        byte[] reply = run(ShellSyntax.one(path, probe.stat, follow), COMMAND_MS, () -> false);
        String text = new String(reply, StandardCharsets.UTF_8);
        int end = text.indexOf('\n');
        ShellSyntax.Item item = ShellSyntax.parse(end < 0 ? text : text.substring(0, end), probe.stat,
                System.currentTimeMillis());
        if (item == null) throw new SftpOps.Failure(SftpOps.Kind.OTHER, "");
        return item;
    }

    private static final class Folder {
        final List<ShellSyntax.Item> items = new ArrayList<>();
        int unusable;
        boolean truncated;
        boolean complete;
    }

    private Folder folder(String directory, BooleanSupplier cancelled) throws Exception {
        quote(directory);
        String text;
        try {
            text = ShellSyntax.list(directory, probe.stat);
        } catch (IllegalArgumentException tooLong) {
            throw new SftpOps.Failure(SftpOps.Kind.UNSAFE_NAME, directory);
        }
        Folder result = new Folder();
        long now = System.currentTimeMillis();
        ByteArrayOutputStream line = new ByteArrayOutputStream();
        Command command = start(text, false);
        try {
            boolean ended = consume(command, (bytes, count) -> {
                for (int i = 0; i < count; i++) {
                    if (bytes[i] != '\n') {
                        if (line.size() < LINE_BYTES) line.write(bytes[i]);
                        continue;
                    }
                    String row = new String(line.toByteArray(), StandardCharsets.UTF_8);
                    line.reset();
                    if (row.startsWith("Z ")) {
                        result.unusable += Integer.parseInt(row.substring(2).trim());
                        result.complete = true;
                        continue;
                    }
                    ShellSyntax.Item item = ShellSyntax.parse(row, probe.stat, now);
                    if (item == null || !SftpPaths.isEntryName(item.entry.name)) {
                        result.unusable++;
                    } else if (result.items.size() >= SftpOps.MAX_LISTED) {
                        result.truncated = true;
                        return false;
                    } else {
                        result.items.add(item);
                    }
                }
                return true;
            }, cancelled, COMMAND_MS);
            if (ended && command.channel.getExitStatus() != 0) throw failure(command);
            if (ended && !result.complete) throw new SftpOps.Failure(SftpOps.Kind.OTHER, "");
        } finally {
            command.close();
            active = null;
        }
        return result;
    }

    @Override public boolean shell() {
        return true;
    }

    @Override public boolean alive() {
        return !aborted && session.isConnected();
    }

    @Override public void close() {
        abort();
    }

    @Override public void abort() {
        aborted = true;
        Command running = active;
        if (running != null) running.inbox.release();
        try {
            if (!writing.tryLock(1, TimeUnit.SECONDS)) return;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return;
        }
        try {
            Command command = active;
            if (command != null) command.channel.disconnect();
        } finally {
            writing.unlock();
        }
    }

    @Override public String home() {
        return probe.home;
    }

    @Override public String directory(String path, boolean typed) throws Exception {
        String quoted = quote(path);
        byte[] reply = run(checked("p=" + quoted + "; [ -d \"$p\" ] || exit " + ShellSyntax.MISSING
                + "; cd \"$p\" 2>/dev/null || exit " + ShellSyntax.DENIED + (typed ? "; pwd -P" : "")),
                COMMAND_MS, () -> false);
        if (!typed) return path;
        String found = new String(reply, StandardCharsets.UTF_8);
        if (found.endsWith("\n")) found = found.substring(0, found.length() - 1);
        quote(found);
        return found;
    }

    @Override public SftpOps.Listing list(String directory, BooleanSupplier cancelled) throws Exception {
        Folder folder = folder(directory, cancelled);
        SftpOps.Listing result = new SftpOps.Listing();
        for (ShellSyntax.Item item : folder.items) result.entries.add(item.entry);
        result.truncated = folder.truncated;
        result.unusable = folder.unusable;
        return result;
    }

    @Override public SftpEntry find(String path) throws Exception {
        try {
            SftpEntry found = inspect(path, false).entry;
            return new SftpEntry(SftpPaths.name(path), found.directory, found.link, found.size, found.modified,
                    found.permissions, found.owner, found.group);
        } catch (SftpOps.Failure failure) {
            if (failure.kind == SftpOps.Kind.MISSING) return null;
            throw failure;
        }
    }

    @Override public void newFolder(String path) throws Exception {
        try {
            run(checked("p=" + quote(path) + "; " + ShellSyntax.exists("p") + " && exit " + ShellSyntax.EXISTS
                    + "; mkdir -- \"$p\""));
        } catch (SftpOps.Failure failure) {
            throw named(failure, path);
        }
    }

    @Override public void rename(String from, String to) throws Exception {
        try {
            run(checked("a=" + quote(from) + "; b=" + quote(to) + "; " + ShellSyntax.exists("a") + " || exit "
                    + ShellSyntax.MISSING + "; " + ShellSyntax.exists("b") + " && exit " + ShellSyntax.EXISTS
                    + "; mv -- \"$a\" \"$b\""));
        } catch (SftpOps.Failure failure) {
            throw named(failure, to);
        }
    }

    private static SftpOps.Failure named(SftpOps.Failure failure, String path) {
        return failure.kind == SftpOps.Kind.EXISTS
                ? new SftpOps.Failure(SftpOps.Kind.EXISTS, SftpPaths.name(path)) : failure;
    }

    @Override public void delete(String path, BooleanSupplier cancelled, LongConsumer removed) throws Exception {
        if (path == null || !path.startsWith("/") || !SftpPaths.isEntryName(SftpPaths.name(path))
                || path.endsWith("/") || (path + "/").contains("/../")) {
            throw new SftpOps.Failure(SftpOps.Kind.UNSAFE_NAME, path);
        }
        String quoted = quote(path);
        if (cancelled.getAsBoolean()) throw new SftpOps.Failure(SftpOps.Kind.CANCELLED, null);
        run(checked("p=" + quoted + "; " + ShellSyntax.exists("p") + " || exit " + ShellSyntax.MISSING
                + "; if [ -d \"$p\" ] && [ ! -L \"$p\" ]; then rm -rf -- \"$p\"; else rm -f -- \"$p\"; fi"),
                REMOVE_MS, cancelled);
        removed.accept(1);
    }

    @Override public String readlink(String path) throws Exception {
        byte[] reply = run(checked("readlink " + quote(path)), COMMAND_MS, () -> false);
        String target = new String(reply, StandardCharsets.UTF_8);
        return target.endsWith("\n") ? target.substring(0, target.length() - 1) : target;
    }

    @Override public void remove(String path) throws Exception {
        run(checked("rm -f -- " + quote(path)));
    }

    @Override public long downloadSize(String path) throws Exception {
        return regularSize(path);
    }

    @Override public long regularSize(String path) throws Exception {
        ShellSyntax.Item item = inspect(path, true);
        if (!item.regular) throw new SftpOps.Failure(SftpOps.Kind.NOT_REGULAR, SftpPaths.name(path));
        return item.entry.size;
    }

    @Override public SftpOps.Tree scan(String path, BooleanSupplier cancelled) throws Exception {
        SftpEntry start = find(path);
        if (start == null || !start.directory || start.link) {
            throw new SftpOps.Failure(SftpOps.Kind.NOT_REGULAR, SftpPaths.name(path));
        }
        SftpOps.Tree tree = new SftpOps.Tree();
        tree.nodes.add(new SftpOps.Node(Collections.<String>emptyList(), SftpPaths.name(path), path, true, 0));
        scan(path, Collections.singletonList(SftpPaths.name(path)), cancelled, tree, 0);
        return tree;
    }

    private void scan(String path, List<String> parents, BooleanSupplier cancelled, SftpOps.Tree tree, int depth)
            throws Exception {
        if (depth >= SftpOps.MAX_DEPTH) throw new SftpOps.Failure(SftpOps.Kind.TOO_DEEP, null);
        Folder folder = folder(path, cancelled);
        if (folder.truncated) throw new SftpOps.Failure(SftpOps.Kind.TOO_MANY, null);
        tree.skipped += folder.unusable;
        for (ShellSyntax.Item item : folder.items) {
            if (tree.nodes.size() >= SftpOps.MAX_TREE) throw new SftpOps.Failure(SftpOps.Kind.TOO_MANY, null);
            String name = item.entry.name;
            if (!SftpPaths.isAddressable(name)) throw new SftpOps.Failure(SftpOps.Kind.UNSAFE_NAME, name);
            String child = SftpPaths.join(path, name);
            if (item.entry.directory) {
                tree.nodes.add(new SftpOps.Node(parents, name, child, true, 0));
                List<String> deeper = new ArrayList<>(parents);
                deeper.add(name);
                scan(child, deeper, cancelled, tree, depth + 1);
            } else if (item.regular) {
                tree.nodes.add(new SftpOps.Node(parents, name, child, false, item.entry.size));
                tree.bytes += item.entry.size;
            } else {
                tree.skipped++;
            }
        }
    }

    private static void check(SftpEntry existing, String target, boolean replace) throws SftpOps.Failure {
        if (existing == null) return;
        if (existing.directory) throw new SftpOps.Failure(SftpOps.Kind.DIRECTORY, SftpPaths.name(target));
        if (!replace) throw new SftpOps.Failure(SftpOps.Kind.EXISTS, SftpPaths.name(target));
    }

    @Override public void upload(InputStream source, String temporary, String target, String backup, boolean replace,
                                 long declared, BooleanSupplier cancelled, BooleanSupplier commit,
                                 LongConsumer progress) throws Exception {
        SftpEntry existing = find(target);
        check(existing, target, replace);
        int mode = existing != null && !existing.link ? existing.permissions & 0777 : -1;
        String part = quote(temporary);
        long sent = write(checked("t=" + part + "; (set -C; : > \"$t\") || exit " + ShellSyntax.DENIED + "; "
                + (mode < 0 ? "" : "chmod " + Integer.toOctalString(mode | 0200) + " \"$t\"; ")
                + "echo R; cat > \"$t\"; r=$?; cat > /dev/null; exit $r"), source, cancelled, progress);
        long written = inspect(temporary, false).entry.size;
        if (written != sent || (declared > 0 && sent < declared)) {
            throw new SftpOps.Failure(SftpOps.Kind.SIZE, null);
        }
        if (mode >= 0) run(checked("chmod " + Integer.toOctalString(mode) + " " + part));
        SftpEntry current = find(target);
        check(current, target, replace);
        String guard = replace
                ? "[ -d \"$b\" ] && [ ! -L \"$b\" ] && exit " + ShellSyntax.WRONG_TYPE
                + "; if [ -L \"$b\" ] && [ -d \"$b\" ]; then rm -f -- \"$b\" || exit 1; fi"
                : ShellSyntax.exists("b") + " && exit " + ShellSyntax.EXISTS;
        String publish = checked("a=" + part + "; b=" + quote(target) + "; " + guard
                + "; mv -f -- \"$a\" \"$b\" || exit 1; " + ShellSyntax.exists("a") + " && exit " + ShellSyntax.EXISTS
                + "; exit 0");
        if (!commit.getAsBoolean()) throw new SftpOps.Failure(SftpOps.Kind.CANCELLED, null);
        try {
            run(publish);
        } catch (SftpOps.Failure failure) {
            if (failure.kind == SftpOps.Kind.NOT_REGULAR) {
                throw new SftpOps.Failure(SftpOps.Kind.DIRECTORY, SftpPaths.name(target));
            }
            throw named(failure, target);
        }
    }

    private long write(String text, InputStream source, BooleanSupplier cancelled, LongConsumer progress)
            throws Exception {
        Command command = start(text, true);
        boolean ready = false;
        boolean ended = false;
        long sent = 0;
        try {
            ByteArrayOutputStream reply = new ByteArrayOutputStream();
            consume(command, (bytes, count) -> {
                reply.write(bytes, 0, count);
                return reply.size() < 2;
            }, cancelled, COMMAND_MS);
            ready = reply.size() >= 2;
            if (!ready) throw failure(command);
            byte[] buffer = new byte[CHUNK];
            while (!cancelled.getAsBoolean()) {
                int count = source.read(buffer);
                if (count < 0) break;
                if (count == 0) continue;
                writing.lock();
                try {
                    if (aborted || command.channel.isClosed()) throw new IOException("Closed");
                    command.input.write(buffer, 0, count);
                    command.input.flush();
                } finally {
                    writing.unlock();
                }
                sent += count;
                progress.accept(count);
            }
            ended = true;
            command.input.close();
            consume(command, (bytes, count) -> true, () -> false, COMMAND_MS);
            if (cancelled.getAsBoolean()) throw new SftpOps.Failure(SftpOps.Kind.CANCELLED, null);
            if (command.channel.getExitStatus() != 0) throw failure(command);
            return sent;
        } finally {
            if (ready && !ended && !aborted && !command.channel.isClosed()) {
                try {
                    command.input.close();
                    consume(command, (bytes, count) -> true, () -> false, FINISH_MS);
                } catch (IOException | SftpOps.Failure unfinished) {
                    aborted = true;
                }
            }
            command.close();
            active = null;
        }
    }

    @Override public void download(String path, OutputStream destination, BooleanSupplier cancelled,
                                   LongConsumer progress) throws Exception {
        long before = downloadSize(path);
        long[] written = new long[1];
        Command command = start(checked("p=" + quote(path) + "; [ -f \"$p\" ] || exit " + ShellSyntax.WRONG_TYPE
                + "; cat -- \"$p\""), false);
        try {
            consume(command, (bytes, count) -> {
                destination.write(bytes, 0, count);
                written[0] += count;
                progress.accept(count);
                return true;
            }, cancelled, COMMAND_MS);
            if (command.channel.getExitStatus() != 0) throw failure(command);
        } finally {
            command.close();
            active = null;
        }
        destination.flush();
        if (written[0] != before && written[0] != downloadSize(path)) {
            throw new SftpOps.Failure(SftpOps.Kind.SIZE, null);
        }
    }
}
