package io.github.shmelsiniy.netcatty.android;

import android.content.ContentResolver;
import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.database.Cursor;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;

import com.jcraft.jsch.SftpException;

import java.io.Closeable;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

final class SftpClient {
    enum State { QUEUED, RUNNING, DONE, FAILED, CANCELLED, CONFLICT, SKIPPED }

    enum Policy { ASK, REPLACE, KEEP, SKIP }

    static final int PICK_UPLOAD = 7301;
    static final int PICK_SAVE = 7302;
    static final int PICK_TREE = 7303;
    static final int PICK_FOLDER = 7304;
    static final int PICK_ACCESS = 7305;
    private static final long CANCEL_GRACE_MS = 3000;
    private static final long IDLE_MS = 5000;
    private static final long RETRY_MS = 1500;
    private static final int KEEP_LIMIT = 1000;
    private static final SecureRandom RANDOM = new SecureRandom();

    static final class Pick {
        final SftpClient client;
        final int code;
        final String directory;
        final List<SftpEntry> items;
        final Transfer retry;

        Pick(SftpClient client, int code, String directory, List<SftpEntry> items, Transfer retry) {
            this.client = client;
            this.code = code;
            this.directory = directory;
            this.items = items;
            this.retry = retry;
        }
    }

    static Pick pending;

    static final class Transfer {
        final boolean upload;
        final boolean folder;
        final boolean tree;
        final String name;
        final String remote;
        Uri local;
        /** From the in-app picker only: the source of an upload, or the folder a download goes into. */
        File disk;
        State state = State.QUEUED;
        String note = "";
        volatile Policy policy = Policy.ASK;
        int batch;
        boolean conflictDirectory;
        boolean conflictLink;
        volatile String temporary;
        volatile long done;
        volatile long total = -1;
        volatile long started;
        private volatile Attempt current;

        private Transfer(boolean upload, boolean folder, boolean tree, String name, String remote, Uri local) {
            this.upload = upload;
            this.folder = folder;
            this.tree = tree;
            this.name = name;
            this.remote = remote;
            this.local = local;
        }

        boolean finished() {
            return state == State.DONE || state == State.FAILED || state == State.CANCELLED || state == State.SKIPPED;
        }
    }

    private static final class Attempt extends SftpGate {
        final CancellationSignal signal = new CancellationSignal();
        volatile Closeable stream;
        volatile Uri partial;
        volatile File partialFile;
        volatile boolean cleaning;
        volatile boolean created;
        volatile boolean opened;
        volatile boolean succeeded;

        void check() throws SftpOps.Failure {
            if (cancelled()) throw new SftpOps.Failure(SftpOps.Kind.CANCELLED, null);
        }
    }

    private static final class Lane {
        final ScheduledThreadPoolExecutor executor = new ScheduledThreadPoolExecutor(1, task -> new Thread(task, "sftp"));
        final SshTerminalSession session;
        volatile RemoteFiles channel;
        volatile Lane peer;
        private ScheduledFuture<?> idle;

        Lane(SshTerminalSession session) {
            this.session = session;
            executor.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
        }

        RemoteFiles open() throws Exception {
            RemoteFiles current = channel;
            if (current == null || !current.alive()) {
                drop();
                try {
                    current = session.openFiles();
                } catch (Exception failure) {
                    if (!FilesAccess.refused(failure)) throw failure;
                    // The server's session limit: free the other lane's idle channel, let a statistics
                    // request end, and try once more.
                    Lane other = peer;
                    if (other != null) other.release();
                    Thread.sleep(RETRY_MS);
                    current = session.openFiles();
                }
                channel = current;
            }
            return current;
        }

        void drop() {
            RemoteFiles current = channel;
            channel = null;
            if (current != null) current.close();
        }

        /** Closes the channel after the jobs already queued, so that it does not hold a server session. */
        void release() {
            try {
                executor.execute(this::drop);
            } catch (RejectedExecutionException closing) {
                // shutdown() has already queued the drop.
            }
        }

        /** Called on the lane's thread after a job: releases the channel unless another job follows soon. */
        void rest() {
            if (idle != null) idle.cancel(false);
            try {
                idle = executor.schedule(this::drop, IDLE_MS, TimeUnit.MILLISECONDS);
            } catch (RejectedExecutionException closing) {
                // shutdown() has already queued the drop.
            }
        }

        void shutdown() {
            release();
            executor.shutdown();
        }

        void abandon() {
            RemoteFiles stuck = channel;
            if (stuck != null) new Thread(stuck::abort, "sftp-cancel").start();
            shutdown();
        }
    }

    private interface Job {
        void run(RemoteFiles channel, AtomicBoolean cancel) throws Exception;
    }

    private final Context context;
    private final Handler main = new Handler(Looper.getMainLooper());
    private SshTerminalSession session;
    private Lane browse;
    private Lane transfer;
    private Transfer running;
    private boolean closed;
    private int batches;
    private volatile long ticket;

    Runnable listener;
    boolean connected;
    boolean loading;
    boolean truncated;
    boolean shellMode;
    int unusable;
    boolean showHidden;
    int sort = SftpPaths.SORT_NAME;
    String home;
    String path;
    String error;
    String notice;
    String operation;
    volatile long operationCount;
    private AtomicBoolean operationCancel;
    private List<SftpEntry> entries;
    final Set<String> selected = new LinkedHashSet<>();
    final List<Transfer> transfers = new ArrayList<>();
    int scrollPosition;
    int scrollOffset;

    SftpClient(Context context) {
        this.context = context.getApplicationContext();
    }

    List<SftpEntry> visible() {
        List<SftpEntry> result = new ArrayList<>();
        if (entries == null) return result;
        for (SftpEntry entry : entries) {
            if (showHidden || !entry.name.startsWith(".")) result.add(entry);
        }
        Collections.sort(result, SftpPaths.order(sort));
        return result;
    }

    boolean loaded() {
        return entries != null;
    }

    boolean busy() {
        return running != null || operation != null;
    }

    private void changed() {
        if (listener != null) listener.run();
    }

    void connect(SshTerminalSession next) {
        if (closed || (connected && session == next)) return;
        if (connected) disconnected();
        session = next;
        connected = true;
        browse = new Lane(next);
        transfer = new Lane(next);
        browse.peer = transfer;
        transfer.peer = browse;
        error = null;
        if (listener != null) go(path, false);
        pump();
        changed();
    }

    void disconnected() {
        Lane lane = halt();
        if (lane != null) lane.shutdown();
    }

    private Lane halt() {
        if (!connected) return null;
        connected = false;
        ticket++;
        loading = false;
        entries = null;
        selected.clear();
        if (operationCancel != null) operationCancel.set(true);
        operation = null;
        running = null;
        for (Transfer item : transfers) {
            if (item.finished()) continue;
            Attempt attempt = item.state == State.RUNNING ? item.current : null;
            if (attempt != null && attempt.succeeded) {
                item.state = State.DONE;
                item.note = "";
                continue;
            }
            item.state = State.FAILED;
            item.note = Tr.t("Connection lost");
            if (attempt == null) {
                discard(item);
                continue;
            }
            if (attempt.cancel()) interrupt(attempt);
            if (!item.upload && !item.tree) item.local = null;
            main.postDelayed(() -> discardLater(attempt), CANCEL_GRACE_MS);
        }
        browse.shutdown();
        Lane lane = transfer;
        browse = null;
        transfer = null;
        session = null;
        changed();
        return lane;
    }

    boolean transferring() {
        for (Transfer item : transfers) {
            if (item.state == State.RUNNING || item.state == State.QUEUED) return true;
        }
        return false;
    }

    void close(Runnable done) {
        if (closed) {
            done.run();
            return;
        }
        SshTerminalSession live = session;
        List<Transfer> leftovers = new ArrayList<>();
        for (Transfer item : transfers) {
            if (item.upload && (item.state == State.RUNNING || item.temporary != null)) leftovers.add(item);
        }
        Lane lane = halt();
        for (Transfer item : transfers) {
            if (!item.finished()) {
                item.state = State.CANCELLED;
                discard(item);
            }
        }
        closed = true;
        listener = null;
        if (pending != null && pending.client == this) pending = null;
        if (lane != null && !leftovers.isEmpty()) {
            cleanUp(lane, live, leftovers, done);
            return;
        }
        if (lane != null) lane.shutdown();
        done.run();
    }

    private void cleanUp(Lane lane, SshTerminalSession live, List<Transfer> leftovers, Runnable done) {
        AtomicBoolean finished = new AtomicBoolean();
        Runnable finish = () -> {
            if (finished.compareAndSet(false, true)) done.run();
        };
        // A folder takes longer to remove than a single file.
        boolean folders = false;
        for (Transfer item : leftovers) folders |= item.folder;
        boolean slow = folders;
        lane.executor.execute(() -> {
            for (Transfer item : leftovers) removeTemporary(lane, item, item.temporary);
            lane.drop();
            main.post(finish);
        });
        lane.shutdown();
        main.postDelayed(() -> {
            if (finished.get()) return;
            Lane spare = new Lane(live);
            spare.executor.execute(() -> {
                boolean publishing = false;
                for (Transfer item : leftovers) {
                    Attempt attempt = item.current;
                    if (attempt != null && attempt.committed() && !attempt.succeeded) publishing = true;
                    else removeTemporary(spare, item, item.temporary);
                }
                spare.drop();
                if (!publishing && !slow) main.post(finish);
            });
            spare.shutdown();
        }, CANCEL_GRACE_MS / 2);
        main.postDelayed(finish, slow ? 4 * CANCEL_GRACE_MS : CANCEL_GRACE_MS);
    }

    private static void removeTemporary(Lane lane, Transfer item, String name) {
        if (name == null) return;
        try {
            erase(lane.open(), item, name, () -> false);
        } catch (SftpException | SftpOps.Failure refused) {
            return;
        } catch (Exception unreachable) {
            lane.drop();
            return;
        }
        forget(item, name);
    }

    /** A recursive removal is only ever given the temporary folder this app named for this transfer. */
    private static void erase(RemoteFiles channel, Transfer item, String name, BooleanSupplier cancelled)
            throws Exception {
        if (!item.folder) {
            channel.remove(name);
        } else if (SftpPaths.isTemporary(SftpPaths.name(name)) && channel.find(name) != null) {
            channel.delete(name, cancelled, count -> { });
        }
    }

    private static void forget(Transfer item, String name) {
        if (name != null && name.equals(item.temporary)) item.temporary = null;
    }

    void ensureLoaded() {
        if (connected && entries == null && !loading && error == null) go(path, false);
    }

    void refresh() {
        go(path, false);
    }

    void go(String target, boolean typed) {
        if (!connected) return;
        long current = ++ticket;
        Lane lane = browse;
        loading = true;
        error = null;
        if (target != null && !target.equals(path)) {
            entries = null;
            selected.clear();
        }
        changed();
        lane.executor.execute(() -> {
            String directory = target;
            String root = home;
            try {
                if (current != ticket) return;
                RemoteFiles channel = lane.open();
                if (root == null) root = channel.home();
                if (directory == null) directory = root;
                directory = channel.directory(directory, typed);
                SftpOps.Listing listing = channel.list(directory, () -> current != ticket);
                boolean commands = channel.shell();
                if (listing.truncated) lane.drop();
                String found = directory;
                String base = root;
                main.post(() -> {
                    if (current != ticket) return;
                    home = base;
                    if (!found.equals(path)) {
                        scrollPosition = 0;
                        scrollOffset = 0;
                    }
                    path = found;
                    entries = listing.entries;
                    truncated = listing.truncated;
                    unusable = listing.unusable;
                    shellMode = commands;
                    loading = false;
                    changed();
                });
            } catch (Exception failure) {
                lane.drop();
                String found = directory;
                String base = root;
                String message = describe(failure);
                main.post(() -> {
                    if (current != ticket) return;
                    home = base;
                    path = found;
                    entries = null;
                    loading = false;
                    error = message;
                    changed();
                });
            } finally {
                lane.rest();
            }
        });
    }

    private void operate(String label, Job job) {
        if (!connected || operation != null) return;
        Lane lane = browse;
        AtomicBoolean cancel = new AtomicBoolean();
        operationCancel = cancel;
        operationCount = 0;
        operation = label;
        selected.clear();
        changed();
        lane.executor.execute(() -> {
            String message = null;
            try {
                job.run(lane.open(), cancel);
            } catch (Exception failure) {
                lane.drop();
                if (!cancel.get()) message = describe(failure);
            }
            lane.rest();
            String result = message;
            main.post(() -> {
                if (lane != browse) return;
                operation = null;
                notice = result;
                go(path, false);
            });
        });
    }

    void cancelOperation() {
        if (operationCancel != null) operationCancel.set(true);
    }

    void newFolder(String directory, String name) {
        String target = SftpPaths.join(directory, name);
        operate(Tr.t("Creating folder\u2026"), (channel, cancel) -> channel.newFolder(target));
    }

    void rename(String directory, String from, String name) {
        String source = SftpPaths.join(directory, from);
        String target = SftpPaths.join(directory, name);
        operate(Tr.t("Renaming\u2026"), (channel, cancel) -> channel.rename(source, target));
    }

    void delete(String directory, List<SftpEntry> items) {
        operate(Tr.t("Deleting\u2026"), (channel, cancel) -> {
            long[] before = new long[1];
            for (SftpEntry item : items) {
                channel.delete(SftpPaths.join(directory, item.name), cancel::get,
                        count -> operationCount = before[0] + count);
                before[0] = operationCount;
            }
        });
    }

    void linkTarget(String link, java.util.function.Consumer<String> result) {
        if (!connected) return;
        Lane lane = browse;
        lane.executor.execute(() -> {
            String target = null;
            try {
                target = lane.open().readlink(link);
            } catch (Exception failure) {
                lane.drop();
            }
            lane.rest();
            String found = target;
            main.post(() -> result.accept(found));
        });
    }

    void upload(List<Uri> sources, String directory) {
        if (closed) return;
        int batch = ++batches;
        new Thread(() -> {
            List<Transfer> found = new ArrayList<>();
            int refused = 0;
            for (Uri source : sources) {
                Transfer item = describeSource(source, directory);
                if (item == null) refused++;
                else found.add(item);
            }
            int rejected = refused;
            main.post(() -> {
                if (closed) return;
                for (Transfer item : found) {
                    item.batch = batch;
                    transfers.add(item);
                }
                if (rejected > 0) notice = Tr.f("%d files could not be read and were not added.", rejected);
                pump();
                changed();
            });
        }, "sftp-sources").start();
    }

    /** Files and folders chosen in the in-app picker. Never pass anything that came from an Intent. */
    void uploadFiles(List<File> sources, String directory) {
        if (closed) return;
        int batch = ++batches;
        int refused = 0;
        for (File source : sources) {
            boolean folder = source.isDirectory();
            if (LocalFiles.withinAny(privateFolders(context), source) || !(folder || LocalFiles.regular(source))) {
                refused++;
                continue;
            }
            Transfer item = new Transfer(true, folder, false, SftpPaths.uploadName(source.getName()), directory, null);
            item.disk = source;
            item.total = folder ? -1 : source.length();
            item.batch = batch;
            transfers.add(item);
        }
        if (refused > 0) notice = Tr.f("%d files could not be read and were not added.", refused);
        pump();
        changed();
    }

    /** A folder granted by the system folder picker. */
    void uploadTree(Uri tree, String directory) {
        if (closed || !picked(tree)) return;
        int batch = ++batches;
        new Thread(() -> {
            String name = null;
            try {
                name = displayName(DocumentsContract.buildDocumentUriUsingTree(tree,
                        DocumentsContract.getTreeDocumentId(tree)));
            } catch (RuntimeException unreadable) {
                // Reported below.
            }
            String found = name;
            main.post(() -> {
                if (closed) return;
                if (found == null) {
                    notice = Tr.t("Could not read or write the file.");
                } else {
                    Transfer item = new Transfer(true, true, false, SftpPaths.uploadName(found), directory, tree);
                    item.batch = batch;
                    transfers.add(item);
                    pump();
                }
                changed();
            });
        }, "sftp-sources").start();
    }

    static List<File> privateFolders(Context context) {
        List<File> result = new ArrayList<>();
        result.add(context.getDataDir());
        result.add(context.createDeviceProtectedStorageContext().getDataDir());
        for (File[] folders : new File[][] {context.getExternalFilesDirs(null), context.getExternalCacheDirs(),
                context.getExternalMediaDirs(), context.getObbDirs()}) {
            for (File folder : folders) {
                if (folder == null) continue;
                // The files and cache folders sit one level inside the app's own folder.
                boolean inner = folder.getName().equals("files") || folder.getName().equals("cache");
                result.add(inner ? folder.getParentFile() : folder);
            }
        }
        return result;
    }

    private boolean picked(Uri source) {
        String authority = source.getAuthority();
        return ContentResolver.SCHEME_CONTENT.equals(source.getScheme()) && authority != null
                && !authority.startsWith(context.getPackageName());
    }

    private String displayName(Uri document) {
        try (Cursor cursor = context.getContentResolver().query(document,
                new String[] {OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            return cursor != null && cursor.moveToFirst() ? cursor.getString(0) : null;
        }
    }

    private Transfer describeSource(Uri source, String directory) {
        if (!picked(source)) return null;
        String name = null;
        long size = -1;
        try (Cursor cursor = context.getContentResolver().query(source,
                new String[] {OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                name = cursor.getString(0);
                if (!cursor.isNull(1)) size = cursor.getLong(1);
            }
        } catch (RuntimeException unreadable) {
            return null;
        }
        Transfer item = new Transfer(true, false, false, SftpPaths.uploadName(name), directory, source);
        item.total = size > 0 ? size : -1;
        return item;
    }

    void download(String directory, SftpEntry entry, Uri document) {
        if (closed) {
            discardPicked(document);
            return;
        }
        Transfer item = new Transfer(false, false, false, entry.name, SftpPaths.join(directory, entry.name), document);
        item.total = entry.link ? -1 : entry.size;
        transfers.add(item);
        pump();
        changed();
    }

    void downloadTree(String directory, List<SftpEntry> items, Uri tree) {
        if (closed) return;
        for (SftpEntry entry : items) {
            Transfer item = new Transfer(false, entry.directory && !entry.link, true, entry.name,
                    SftpPaths.join(directory, entry.name), tree);
            item.total = item.folder || entry.link ? -1 : entry.size;
            transfers.add(item);
        }
        pump();
        changed();
    }

    /** Downloads into a folder chosen in the in-app picker. */
    void downloadTo(String directory, List<SftpEntry> items, File folder) {
        if (closed) return;
        for (SftpEntry entry : items) {
            Transfer item = new Transfer(false, entry.directory && !entry.link, false, entry.name,
                    SftpPaths.join(directory, entry.name), null);
            item.disk = folder;
            item.total = item.folder || entry.link ? -1 : entry.size;
            transfers.add(item);
        }
        pump();
        changed();
    }

    void retryInto(Transfer item, File folder) {
        if (closed || !transfers.contains(item)) return;
        item.disk = folder;
        item.local = null;
        retry(item);
    }

    boolean retry(Transfer item) {
        if (!item.upload && !item.tree && item.local == null && item.disk == null) return false;
        if (item.policy == Policy.SKIP) item.policy = Policy.ASK;
        item.state = State.QUEUED;
        item.note = "";
        pump();
        changed();
        return true;
    }

    void retryInto(Transfer item, Uri document) {
        if (closed || !transfers.contains(item)) {
            discardPicked(document);
            return;
        }
        item.disk = null;
        item.local = document;
        retry(item);
    }

    void cancel(Transfer item) {
        if (item.state == State.RUNNING) {
            Attempt attempt = item.current;
            if (!attempt.cancel()) return;
            item.note = Tr.t("Cancelling\u2026");
            interrupt(attempt);
            Lane lane = transfer;
            main.postDelayed(() -> abandon(item, attempt, lane), CANCEL_GRACE_MS);
        } else if (!item.finished()) {
            item.state = State.CANCELLED;
            item.note = "";
            discard(item);
        }
        changed();
    }

    private static void interrupt(Attempt attempt) {
        new Thread(() -> {
            attempt.signal.cancel();
            Closeable stream = attempt.stream;
            if (stream == null) return;
            try {
                stream.close();
            } catch (IOException ignored) { }
        }, "sftp-cancel").start();
    }

    private void abandon(Transfer item, Attempt attempt, Lane lane) {
        if (running != item || item.current != attempt || item.state != State.RUNNING || attempt.succeeded
                || attempt.cleaning) return;
        running = null;
        item.state = State.CANCELLED;
        item.note = "";
        if (!item.upload && !item.tree) item.local = null;
        lane.abandon();
        Lane next = new Lane(session);
        next.peer = browse;
        browse.peer = next;
        transfer = next;
        String orphan = item.upload ? item.temporary : null;
        if (orphan != null) next.executor.execute(() -> removeTemporary(next, item, orphan));
        discardLater(attempt);
        pump();
        changed();
    }

    void resolve(Transfer item, Policy policy, boolean all) {
        for (Transfer other : transfers) {
            if (other != item && !(all && other.upload && other.batch == item.batch)) continue;
            if (other.state == State.CONFLICT) {
                // A folder is never replaced: its question stays open.
                if (other.upload && other.folder && policy == Policy.REPLACE) continue;
                other.policy = policy;
                other.state = policy == Policy.SKIP ? State.SKIPPED : State.QUEUED;
                other.note = "";
            } else if (other.state == State.QUEUED || other.state == State.RUNNING) {
                other.policy = policy;
            }
        }
        pump();
        changed();
    }

    void clearFinished() {
        transfers.removeIf(Transfer::finished);
        changed();
    }

    private void discard(Transfer item) {
        if (item.upload || item.tree || item.local == null) return;
        Uri document = item.local;
        item.local = null;
        discardPicked(document);
    }

    private void discardPicked(Uri document) {
        ContentResolver resolver = context.getContentResolver();
        new Thread(() -> removeIfEmpty(resolver, document), "sftp-discard").start();
    }

    private void discardLater(Attempt attempt) {
        new Thread(() -> discardPartial(attempt), "sftp-discard").start();
    }

    private void discardPartial(Attempt attempt) {
        File file = attempt.partialFile;
        // Once committed the download is being renamed; its own thread cleans up if that fails.
        if (file != null && !attempt.committed()) LocalFiles.discard(file);
        Uri document = attempt.partial;
        if (document == null) return;
        if (attempt.created) {
            remove(document);
        } else if (attempt.claim()) {
            if (attempt.opened) remove(document);
            else removeIfEmpty(context.getContentResolver(), document);
        }
    }

    static void removeIfEmpty(ContentResolver resolver, Uri document) {
        if (querySize(resolver, document, null) != 0) return;
        try {
            DocumentsContract.deleteDocument(resolver, document);
        } catch (Exception ignored) { }
    }

    private static long querySize(ContentResolver resolver, Uri document, CancellationSignal signal) {
        try (Cursor cursor = resolver.query(document, new String[] {OpenableColumns.SIZE}, null, null, null, signal)) {
            if (cursor == null || !cursor.moveToFirst()) return -1;
            int column = cursor.getColumnIndex(OpenableColumns.SIZE);
            if (column < 0 || cursor.getType(column) != Cursor.FIELD_TYPE_INTEGER) return -1;
            return cursor.getLong(column);
        } catch (RuntimeException unknown) {
            return -1;
        }
    }

    private void remove(Uri document) {
        try {
            DocumentsContract.deleteDocument(context.getContentResolver(), document);
        } catch (Exception ignored) { }
    }

    private void pump() {
        if (closed || !connected || running != null) return;
        for (Transfer item : transfers) {
            if (item.state != State.QUEUED) continue;
            running = item;
            item.state = State.RUNNING;
            item.done = 0;
            item.started = SystemClock.elapsedRealtime();
            Attempt attempt = new Attempt();
            item.current = attempt;
            Uri local = item.local;
            File disk = item.disk;
            if (!item.upload && !item.tree && disk == null) attempt.partial = local;
            Lane lane = transfer;
            lane.executor.execute(() -> {
                if (item.upload) send(lane, item, attempt, local, disk);
                else if (disk != null) receiveFile(lane, item, attempt, disk);
                else receive(lane, item, attempt, local);
            });
            changed();
            return;
        }
        transfer.release();
    }

    private void finish(Transfer item, Attempt attempt, State state, String note) {
        main.post(() -> {
            if (item.current != attempt || item.state != State.RUNNING) return;
            running = null;
            item.state = state;
            item.note = note;
            pump();
            if (state == State.DONE && item.upload && item.remote.equals(path) && connected && operation == null
                    && !uploadsWaiting(item.remote)) {
                go(path, false);
            } else {
                changed();
            }
        });
    }

    private boolean uploadsWaiting(String directory) {
        for (Transfer item : transfers) {
            if (item.upload && (item.state == State.RUNNING || item.state == State.QUEUED)
                    && item.remote.equals(directory)) return true;
        }
        return false;
    }

    private void conflict(Transfer item, Attempt attempt, boolean directory, boolean link) {
        main.post(() -> {
            if (item.current != attempt || item.state != State.RUNNING) return;
            running = null;
            item.state = attempt.cancelled() ? State.CANCELLED
                    : item.policy == Policy.ASK ? State.CONFLICT : State.QUEUED;
            item.conflictDirectory = directory;
            item.conflictLink = link;
            item.note = "";
            pump();
            changed();
        });
    }

    private static String sibling(String directory, String suffix) {
        byte[] random = new byte[8];
        RANDOM.nextBytes(random);
        return SftpPaths.join(directory, SftpPaths.temporaryName(random, suffix));
    }

    private void send(Lane lane, Transfer item, Attempt attempt, Uri source, File disk) {
        String temporary = null;
        try {
            attempt.check();
            RemoteFiles channel = lane.open();
            String stale = item.temporary;
            if (stale != null) {
                erase(channel, item, stale, attempt::cancelled);
                forget(item, stale);
            }
            String target = SftpPaths.join(item.remote, item.name);
            SftpEntry existing = channel.find(target);
            Policy policy = item.policy;
            if (existing != null) {
                // A folder is never merged into or put in place of what is already there.
                if (item.folder && policy == Policy.REPLACE) item.policy = policy = Policy.ASK;
                if (policy == Policy.ASK) {
                    conflict(item, attempt, existing.directory, existing.link);
                    return;
                }
                if (policy == Policy.SKIP) {
                    finish(item, attempt, State.SKIPPED, "");
                    return;
                }
                if (policy == Policy.KEEP) target = free(channel, item);
            }
            String note = "";
            if (item.folder) {
                LocalFiles.Tree tree = disk != null
                        ? LocalFiles.walk(disk, privateFolders(context), attempt::cancelled,
                                SftpOps.MAX_TREE, SftpOps.MAX_DEPTH)
                        : walk(source, item.name, attempt);
                attempt.check();
                measure(item, attempt, tree.bytes);
                temporary = sibling(item.remote, ".part");
                item.temporary = temporary;
                try {
                    channel.newFolder(temporary);
                } catch (SftpOps.Failure refused) {
                    // Whatever holds that name is not ours to remove.
                    if (refused.kind == SftpOps.Kind.EXISTS) {
                        forget(item, temporary);
                        temporary = null;
                    }
                    throw refused;
                }
                fill(channel, tree, temporary, item, attempt);
                attempt.check();
                if (channel.find(target) != null) {
                    if (policy != Policy.KEEP) throw new SftpOps.Failure(SftpOps.Kind.EXISTS, item.name);
                    target = free(channel, item);
                }
                if (!attempt.commit()) throw new SftpOps.Failure(SftpOps.Kind.CANCELLED, null);
                channel.rename(temporary, target);
                attempt.succeeded = true;
                if (tree.skipped > 0) note = Tr.f("%d links or special files skipped", tree.skipped);
            } else if (disk != null) {
                if (!LocalFiles.regular(disk)) throw new IOException("unreadable");
                long declared = disk.length();
                measure(item, attempt, declared);
                try (InputStream stream = new FileInputStream(disk)) {
                    attempt.stream = stream;
                    attempt.check();
                    temporary = sibling(item.remote, ".part");
                    item.temporary = temporary;
                    channel.upload(stream, temporary, target, sibling(item.remote, ".bak"),
                            policy == Policy.REPLACE, declared, attempt::cancelled, attempt::commit,
                            count -> advance(item, attempt, count));
                    attempt.succeeded = true;
                }
            } else {
                ContentResolver resolver = context.getContentResolver();
                long declared = querySize(resolver, source, attempt.signal);
                attempt.check();
                measure(item, attempt, declared > 0 ? declared : -1);
                try (AssetFileDescriptor descriptor = resolver.openAssetFileDescriptor(source, "r", attempt.signal)) {
                    if (descriptor == null) throw new IOException("unreadable");
                    try (InputStream stream = descriptor.createInputStream()) {
                        attempt.stream = stream;
                        attempt.check();
                        temporary = sibling(item.remote, ".part");
                        item.temporary = temporary;
                        channel.upload(stream, temporary, target, sibling(item.remote, ".bak"),
                                policy == Policy.REPLACE, declared, attempt::cancelled, attempt::commit,
                                count -> advance(item, attempt, count));
                        attempt.succeeded = true;
                    }
                }
            }
            forget(item, temporary);
            finish(item, attempt, State.DONE, note);
        } catch (Exception failure) {
            if (attempt.succeeded) {
                forget(item, temporary);
                finish(item, attempt, State.DONE, "");
                return;
            }
            // From here the row waits for the cleanup, so the lane is not abandoned under it.
            attempt.cleaning = true;
            lane.drop();
            removeTemporary(lane, item, temporary);
            boolean stranded = failure instanceof SftpOps.Failure
                    && ((SftpOps.Failure) failure).kind == SftpOps.Kind.REPLACE_FAILED;
            if (stranded) {
                String message = describe(failure);
                main.post(() -> {
                    notice = message;
                    changed();
                });
            }
            if (attempt.cancelled() && !stranded) finish(item, attempt, State.CANCELLED, "");
            else finish(item, attempt, State.FAILED, describe(failure));
        }
    }

    private static String free(RemoteFiles channel, Transfer item) throws Exception {
        String target;
        int number = 0;
        do {
            if (++number > KEEP_LIMIT) throw new SftpOps.Failure(SftpOps.Kind.EXISTS, item.name);
            target = SftpPaths.join(item.remote, SftpPaths.numbered(item.name, number, item.folder));
        } while (channel.find(target) != null);
        return target;
    }

    /** Copies a local folder's contents into the new, empty temporary folder on the server. */
    private void fill(RemoteFiles channel, LocalFiles.Tree tree, String temporary, Transfer item, Attempt attempt)
            throws Exception {
        List<String> paths = LocalFiles.remotePaths(tree.nodes);
        for (int i = 0; i < paths.size(); i++) {
            attempt.check();
            LocalFiles.Node node = tree.nodes.get(i + 1);
            String target = SftpPaths.join(temporary, paths.get(i));
            if (node.directory) {
                channel.newFolder(target);
                continue;
            }
            String parent = SftpPaths.parent(target);
            try (InputStream stream = open(node, attempt)) {
                attempt.stream = stream;
                attempt.check();
                channel.upload(stream, sibling(parent, ".part"), target, sibling(parent, ".bak"), false, node.size,
                        attempt::cancelled, () -> !attempt.cancelled(), count -> advance(item, attempt, count));
            }
        }
    }

    private InputStream open(LocalFiles.Node node, Attempt attempt) throws IOException {
        if (node.source instanceof File) {
            File file = (File) node.source;
            if (!LocalFiles.regular(file)) throw new IOException("unreadable");
            return new FileInputStream(file);
        }
        AssetFileDescriptor descriptor = context.getContentResolver()
                .openAssetFileDescriptor((Uri) node.source, "r", attempt.signal);
        if (descriptor == null) throw new IOException("unreadable");
        try {
            return descriptor.createInputStream();
        } catch (IOException failed) {
            descriptor.close();
            throw failed;
        }
    }

    private LocalFiles.Tree walk(Uri tree, String name, Attempt attempt) throws Exception {
        String root = DocumentsContract.getTreeDocumentId(tree);
        LocalFiles.Tree result = new LocalFiles.Tree();
        result.nodes.add(new LocalFiles.Node(Collections.<String>emptyList(), name, null, true, 0));
        walk(tree, root, Collections.singletonList(name), attempt, result, new HashSet<>(), 0);
        return result;
    }

    private void walk(Uri tree, String id, List<String> parents, Attempt attempt, LocalFiles.Tree result,
                      Set<String> visited, int depth) throws Exception {
        if (depth >= SftpOps.MAX_DEPTH) throw new SftpOps.Failure(SftpOps.Kind.TOO_DEEP, null);
        if (!visited.add(id)) {
            result.skipped++;
            return;
        }
        List<String[]> folders = new ArrayList<>();
        Set<String> names = new HashSet<>();
        try (Cursor cursor = context.getContentResolver().query(
                DocumentsContract.buildChildDocumentsUriUsingTree(tree, id),
                new String[] {DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                        DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE,
                        DocumentsContract.Document.COLUMN_SIZE, DocumentsContract.Document.COLUMN_FLAGS},
                null, null, null, attempt.signal)) {
            if (cursor == null) throw new IOException("unreadable folder");
            while (cursor.moveToNext()) {
                attempt.check();
                if (result.nodes.size() >= SftpOps.MAX_TREE) {
                    throw new SftpOps.Failure(SftpOps.Kind.TOO_MANY, null);
                }
                String child = cursor.getString(0);
                String name = cursor.getString(1);
                if (child == null || name == null
                        || (cursor.getInt(4) & DocumentsContract.Document.FLAG_VIRTUAL_DOCUMENT) != 0) {
                    result.skipped++;
                } else if (DocumentsContract.Document.MIME_TYPE_DIR.equals(cursor.getString(2))) {
                    // Some providers allow two folders of one name; their contents must stay apart.
                    String distinct = name;
                    for (int number = 1; !names.add(distinct); number++) {
                        distinct = SftpPaths.numbered(name, number, true);
                    }
                    name = distinct;
                    result.nodes.add(new LocalFiles.Node(parents, name, null, true, 0));
                    folders.add(new String[] {child, name});
                } else {
                    long size = cursor.isNull(3) ? -1 : cursor.getLong(3);
                    result.nodes.add(new LocalFiles.Node(parents, name,
                            DocumentsContract.buildDocumentUriUsingTree(tree, child), false, size));
                    result.bytes += Math.max(0, size);
                }
            }
        }
        for (String[] folder : folders) {
            List<String> deeper = new ArrayList<>(parents);
            deeper.add(folder[1]);
            walk(tree, folder[0], deeper, attempt, result, visited, depth + 1);
        }
    }

    private void receiveFile(Lane lane, Transfer item, Attempt attempt, File folder) {
        File temporary = null;
        try {
            attempt.check();
            if (LocalFiles.withinAny(privateFolders(context), folder) || !folder.isDirectory()) {
                throw new IOException("not a folder");
            }
            RemoteFiles channel = lane.open();
            String note = "";
            List<String> written = new ArrayList<>();
            temporary = LocalFiles.temporary(folder);
            attempt.partialFile = temporary;
            if (item.folder) {
                SftpOps.Tree tree = channel.scan(item.remote, attempt::cancelled);
                measure(item, attempt, tree.bytes);
                if (!temporary.mkdir()) throw new IOException("not created");
                Map<String, File> folders = new HashMap<>();
                folders.put(tree.nodes.get(0).name, temporary);
                for (int i = 1; i < tree.nodes.size(); i++) {
                    attempt.check();
                    SftpOps.Node node = tree.nodes.get(i);
                    String parent = String.join("/", node.parents);
                    File into = LocalFiles.unused(folders.get(parent), node.name, node.directory);
                    if (node.directory) {
                        if (!into.mkdir()) throw new IOException("not created");
                        folders.put(parent + "/" + node.name, into);
                    } else {
                        write(channel, node.path, into, attempt, item);
                        written.add(into.getPath().substring(temporary.getPath().length()));
                    }
                }
                if (tree.skipped > 0) note = Tr.f("%d links or special files skipped", tree.skipped);
            } else {
                measure(item, attempt, channel.downloadSize(item.remote));
                write(channel, item.remote, temporary, attempt, item);
                written.add("");
            }
            if (!attempt.commit()) throw new SftpOps.Failure(SftpOps.Kind.CANCELLED, null);
            File saved = LocalFiles.publish(temporary, item.name);
            attempt.succeeded = true;
            if (!saved.getName().equals(item.name)) {
                note = Tr.f("Saved as %s", SftpPaths.display(saved.getName())) + (note.isEmpty() ? "" : " \u00b7 " + note);
            }
            if (!written.isEmpty()) {
                String[] paths = new String[written.size()];
                for (int i = 0; i < paths.length; i++) paths[i] = saved.getPath() + written.get(i);
                MediaScannerConnection.scanFile(context, paths, null, null);
            }
            finish(item, attempt, State.DONE, note);
        } catch (Exception failure) {
            attempt.cleaning = true;
            lane.drop();
            if (temporary != null) LocalFiles.discard(temporary);
            if (attempt.cancelled()) finish(item, attempt, State.CANCELLED, "");
            else finish(item, attempt, State.FAILED, describe(failure));
        }
    }

    private void write(RemoteFiles channel, String remote, File file, Attempt attempt, Transfer item)
            throws Exception {
        attempt.check();
        try (OutputStream stream = new FileOutputStream(file)) {
            attempt.stream = stream;
            attempt.check();
            channel.download(remote, stream, attempt::cancelled, count -> advance(item, attempt, count));
        }
    }

    private static void measure(Transfer item, Attempt attempt, long total) {
        if (item.current == attempt) item.total = total;
    }

    private static void advance(Transfer item, Attempt attempt, long count) {
        if (item.current == attempt) item.done += count;
    }

    private Uri create(Uri parent, String type, String name) throws IOException {
        Uri created = DocumentsContract.createDocument(context.getContentResolver(), parent, type,
                SftpPaths.localName(name));
        if (created == null) throw new IOException("not created");
        return created;
    }

    private void save(RemoteFiles channel, String remote, Uri document, Attempt attempt, Transfer item)
            throws Exception {
        attempt.check();
        try (AssetFileDescriptor descriptor = context.getContentResolver()
                .openAssetFileDescriptor(document, "wt", attempt.signal)) {
            if (descriptor == null) throw new IOException("unwritable");
            attempt.opened = true;
            try (OutputStream stream = descriptor.createOutputStream()) {
                attempt.stream = stream;
                attempt.check();
                channel.download(remote, stream, attempt::cancelled, count -> advance(item, attempt, count));
                stream.close();
            }
        }
    }

    private void saveNew(RemoteFiles channel, String remote, Uri parent, String name, Attempt attempt, Transfer item)
            throws Exception {
        Uri document = create(parent, "application/octet-stream", name);
        attempt.created = true;
        attempt.partial = document;
        save(channel, remote, document, attempt, item);
        attempt.partial = null;
    }

    private void receive(Lane lane, Transfer item, Attempt attempt, Uri local) {
        boolean single = !item.tree;
        try {
            attempt.check();
            RemoteFiles channel = lane.open();
            String note = "";
            if (single) {
                measure(item, attempt, channel.downloadSize(item.remote));
                save(channel, item.remote, local, attempt, item);
                if (!attempt.claim()) throw new SftpOps.Failure(SftpOps.Kind.CANCELLED, null);
                attempt.partial = null;
            } else {
                Uri root = DocumentsContract.buildDocumentUriUsingTree(local,
                        DocumentsContract.getTreeDocumentId(local));
                if (item.folder) {
                    SftpOps.Tree tree = channel.scan(item.remote, attempt::cancelled);
                    measure(item, attempt, tree.bytes);
                    Map<String, Uri> folders = new HashMap<>();
                    for (SftpOps.Node node : tree.nodes) {
                        attempt.check();
                        String parent = String.join("/", node.parents);
                        Uri into = node.parents.isEmpty() ? root : folders.get(parent);
                        if (node.directory) {
                            folders.put(node.parents.isEmpty() ? node.name : parent + "/" + node.name,
                                    create(into, DocumentsContract.Document.MIME_TYPE_DIR, node.name));
                        } else {
                            saveNew(channel, node.path, into, node.name, attempt, item);
                        }
                    }
                    if (tree.skipped > 0) note = Tr.f("%d links or special files skipped", tree.skipped);
                } else {
                    measure(item, attempt, channel.regularSize(item.remote));
                    saveNew(channel, item.remote, root, item.name, attempt, item);
                }
            }
            attempt.succeeded = true;
            finish(item, attempt, State.DONE, note);
        } catch (Exception failure) {
            lane.drop();
            discardPartial(attempt);
            if (single) {
                main.post(() -> {
                    if (item.current == attempt && local.equals(item.local)) item.local = null;
                });
            }
            if (attempt.cancelled()) finish(item, attempt, State.CANCELLED, "");
            else finish(item, attempt, State.FAILED, describe(failure));
        }
    }

    private static String describe(Exception error) {
        if (error instanceof SftpException && error.getCause() != null) return Tr.t("The file operation failed.");
        Exception failure = error instanceof SftpException ? SftpOps.failure((SftpException) error)
                : error instanceof LocalFiles.Refused
                        ? new SftpOps.Failure(SftpOps.Kind.valueOf(((LocalFiles.Refused) error).limit.name()), null)
                : error;
        if (failure instanceof RemoteFiles.Unavailable) return Tr.t("File access is not available on this server.");
        if (failure instanceof IOException || failure instanceof SecurityException) {
            return Tr.t("Could not read or write the file.");
        }
        if (!(failure instanceof SftpOps.Failure)) return Tr.t("The file operation failed.");
        SftpOps.Failure known = (SftpOps.Failure) failure;
        String detail = known.detail == null ? "" : SftpPaths.display(known.detail);
        switch (known.kind) {
            case DENIED: return Tr.t("Permission denied.");
            case MISSING: return Tr.t("No such file or folder.");
            case EXISTS: return Tr.f("%s already exists.", detail);
            case DIRECTORY: return Tr.f("A folder named %s already exists.", detail);
            case TOO_MANY: return Tr.t("Too many items in this folder.");
            case TOO_DEEP: return Tr.t("Folders are nested too deeply.");
            case SIZE: return Tr.t("The size does not match after the transfer.");
            case UNSAFE_NAME: return Tr.f("The name %s cannot be handled safely.", detail);
            case CANCELLED: return Tr.t("Cancelled");
            case REPLACE_FAILED: return Tr.f("Replacing failed. The original file is kept as %s.", detail);
            case NOT_REGULAR: return Tr.t("Only regular files and folders can be downloaded.");
            default: return Tr.t("The server reported an error.") + (detail.isEmpty() ? "" : " " + detail);
        }
    }
}
