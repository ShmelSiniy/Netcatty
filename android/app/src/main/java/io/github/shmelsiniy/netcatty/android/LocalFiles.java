package io.github.shmelsiniy.netcatty.android;

import java.io.File;
import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;

/** Local side of file transfers and of the in-app picker, free of Android classes. */
final class LocalFiles {
    private static final int KEEP_LIMIT = 1000;
    private static final SecureRandom RANDOM = new SecureRandom();

    enum Limit { TOO_MANY, TOO_DEEP, CANCELLED }

    static final class Refused extends Exception {
        final Limit limit;

        Refused(Limit limit) {
            super(limit.name());
            this.limit = limit;
        }
    }

    static final class Node {
        final List<String> parents;
        final String name;
        /** A File, or the address of a picked document. */
        final Object source;
        final boolean directory;
        final long size;

        Node(List<String> parents, String name, Object source, boolean directory, long size) {
            this.parents = parents;
            this.name = name;
            this.source = source;
            this.directory = directory;
            this.size = size;
        }
    }

    /** The first node is the chosen folder itself. */
    static final class Tree {
        final List<Node> nodes = new ArrayList<>();
        long bytes;
        int skipped;
    }

    private LocalFiles() {}

    static boolean within(File folder, File file) {
        try {
            String base = folder.getCanonicalPath();
            String path = file.getCanonicalPath();
            return path.equals(base) || path.startsWith(base.endsWith("/") ? base : base + "/");
        } catch (IOException unknown) {
            return false;
        }
    }

    static boolean withinAny(List<File> folders, File file) {
        for (File folder : folders) if (within(folder, file)) return true;
        return false;
    }

    /** Neither a link nor anything else that resolves to another place than its own name says. */
    private static boolean plain(File canonicalParent, File file) {
        try {
            return !Files.isSymbolicLink(file.toPath())
                    && file.getCanonicalPath().equals(new File(canonicalParent, file.getName()).getPath());
        } catch (IOException unknown) {
            return false;
        }
    }

    private static BasicFileAttributes attributes(File file) throws IOException {
        return Files.readAttributes(file.toPath(), BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
    }

    static boolean regular(File file) {
        try {
            return attributes(file).isRegularFile() && plain(file.getCanonicalFile().getParentFile(), file);
        } catch (IOException unreadable) {
            return false;
        }
    }

    /** Entries for the picker, or null when the folder cannot be read. Links and special files are left out. */
    static List<SftpEntry> list(File folder, List<File> excluded) {
        File canonical;
        File[] children;
        try {
            canonical = folder.getCanonicalFile();
            children = canonical.listFiles();
        } catch (IOException unreadable) {
            return null;
        }
        if (children == null) return null;
        List<SftpEntry> result = new ArrayList<>();
        for (File child : children) {
            if (child.getName().startsWith(".") || !plain(canonical, child) || withinAny(excluded, child)) continue;
            try {
                BasicFileAttributes found = attributes(child);
                if (!found.isDirectory() && !found.isRegularFile()) continue;
                result.add(new SftpEntry(child.getName(), found.isDirectory(), false, found.size(),
                        found.lastModifiedTime().toMillis(), 0, 0, 0));
            } catch (IOException gone) {
                // Removed while listing.
            }
        }
        Collections.sort(result, SftpPaths.order(SftpPaths.SORT_NAME));
        return result;
    }

    static Tree walk(File start, List<File> excluded, BooleanSupplier cancelled, int maxNodes, int maxDepth)
            throws IOException, Refused {
        File root = start.getCanonicalFile();
        if (Files.isSymbolicLink(start.toPath()) || !root.isDirectory() || withinAny(excluded, root)) {
            throw new IOException("not a folder");
        }
        Tree tree = new Tree();
        tree.nodes.add(new Node(Collections.<String>emptyList(), root.getName(), root, true, 0));
        walk(root, Collections.singletonList(root.getName()), excluded, cancelled, tree, 0, maxNodes, maxDepth);
        return tree;
    }

    private static void walk(File folder, List<String> parents, List<File> excluded, BooleanSupplier cancelled,
                             Tree tree, int depth, int maxNodes, int maxDepth) throws IOException, Refused {
        if (depth >= maxDepth) throw new Refused(Limit.TOO_DEEP);
        File[] children = folder.listFiles();
        if (children == null) throw new IOException("unreadable folder");
        Arrays.sort(children);
        for (File child : children) {
            if (cancelled.getAsBoolean()) throw new Refused(Limit.CANCELLED);
            if (tree.nodes.size() >= maxNodes) throw new Refused(Limit.TOO_MANY);
            if (withinAny(excluded, child)) continue;
            BasicFileAttributes found = attributes(child);
            if (!plain(folder, child)) {
                tree.skipped++;
            } else if (found.isDirectory()) {
                tree.nodes.add(new Node(parents, child.getName(), child, true, 0));
                List<String> deeper = new ArrayList<>(parents);
                deeper.add(child.getName());
                walk(child, deeper, excluded, cancelled, tree, depth + 1, maxNodes, maxDepth);
            } else if (found.isRegularFile()) {
                tree.nodes.add(new Node(parents, child.getName(), child, false, found.size()));
                tree.bytes += found.size();
            } else {
                tree.skipped++;
            }
        }
    }

    /**
     * For every node after the first, its path below the uploaded folder. Names are made safe for the
     * server and stay distinct even where that makes two of them alike. Nodes come parent first.
     */
    static List<String> remotePaths(List<Node> nodes) {
        Map<String, String> folders = new HashMap<>();
        Set<String> used = new HashSet<>();
        List<String> result = new ArrayList<>();
        for (int i = 1; i < nodes.size(); i++) {
            Node node = nodes.get(i);
            String parent = String.join("/", node.parents.subList(1, node.parents.size()));
            String into = parent.isEmpty() ? "" : folders.get(parent) + "/";
            String name = SftpPaths.uploadName(node.name).replace('\uFFFD', '_');
            String path = into + name;
            for (int number = 1; !used.add(path); number++) {
                path = into + SftpPaths.numbered(name, number, node.directory);
            }
            if (node.directory) folders.put(parent.isEmpty() ? node.name : parent + "/" + node.name, path);
            result.add(path);
        }
        return result;
    }

    /** A remote name as a name on shared storage, which also refuses the characters FAT does. */
    static String fileName(String remote) {
        String name = SftpPaths.localName(remote);
        StringBuilder result = new StringBuilder(name.length());
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            result.append("\"*:<>?|".indexOf(c) >= 0 ? '_' : c);
        }
        return result.toString();
    }

    static File child(File folder, String name) throws IOException {
        File base = folder.getCanonicalFile();
        File result = new File(base, name);
        if (!SftpPaths.isEntryName(name) || !plain(base, result)) throw new IOException("outside the folder");
        return result;
    }

    private static boolean exists(File file) {
        return Files.exists(file.toPath(), LinkOption.NOFOLLOW_LINKS);
    }

    /** A name not yet taken in the folder: the name itself, or a numbered one. */
    static File unused(File folder, String remote, boolean directory) throws IOException {
        String name = fileName(remote);
        File base = folder.getCanonicalFile();
        File result = new File(base, name);
        for (int number = 1; exists(result); number++) {
            if (number > KEEP_LIMIT) throw new FileAlreadyExistsException(name);
            result = new File(base, SftpPaths.numbered(name, number, directory));
        }
        return child(base, result.getName());
    }

    static File temporary(File folder) throws IOException {
        byte[] random = new byte[8];
        RANDOM.nextBytes(random);
        return child(folder, SftpPaths.temporaryName(random, ".part"));
    }

    /** Gives a finished temporary entry its final name without ever taking the place of another. */
    static synchronized File publish(File temporary, String remote) throws IOException {
        File target = unused(temporary.getParentFile(), remote, temporary.isDirectory());
        Files.move(temporary.toPath(), target.toPath());
        return target;
    }

    /** Removes an unfinished download. Only the app's own temporary entries are accepted; links are not followed. */
    static void discard(File temporary) {
        if (SftpPaths.isTemporary(temporary.getName())) remove(temporary, 0);
    }

    private static void remove(File file, int depth) {
        // Deeper than any tree the server side accepts.
        if (depth <= 64 && !Files.isSymbolicLink(file.toPath())) {
            File[] children = file.listFiles();
            if (children != null) for (File child : children) remove(child, depth + 1);
        }
        file.delete();
    }
}
