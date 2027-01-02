package io.github.shmelsiniy.netcatty.android;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

final class LocalFilesCheck {
    public static void main(String[] args) throws Exception {
        File base = Files.createTempDirectory("nc-local").toFile().getCanonicalFile();
        try {
            names(base);
            containment(base);
            walking(base);
        } finally {
            delete(base);
        }
        System.out.println("Local file checks passed");
    }

    private static void names(File base) throws Exception {
        equal(".._.._x", LocalFiles.fileName("../../x"));
        equal("file", LocalFiles.fileName(".."));
        equal("a_b_c_d_e_f_g_h", LocalFiles.fileName("a:b*c?d\"e<f>g|h"));
        equal("my.dir (1)", SftpPaths.numbered("my.dir", 1, true));
        equal("my (1).dir", SftpPaths.numbered("my.dir", 1, false));
        truth(SftpPaths.temporaryName(new byte[8], ".part").equals(".netcatty-0000000000000000.part"));
        truth(SftpPaths.isTemporary(".netcatty-00ff00ff00ff00ff.part"));
        for (String other : new String[] {".netcatty-.part", ".netcatty-00ff00ff00ff00ff.bak", "x", "..",
                ".netcatty-00ff00ff00ff00ff.part/..", ".netcatty-00ff00ff00ff00fg.part"}) {
            truth(!SftpPaths.isTemporary(other));
        }

        File folder = mkdir(base, "names");
        Files.write(new File(folder, "a.txt").toPath(), new byte[] {1});
        equal("a (1).txt", LocalFiles.unused(folder, "a.txt", false).getName());
        File first = LocalFiles.temporary(folder);
        Files.write(first.toPath(), new byte[] {2});
        equal("a (1).txt", LocalFiles.publish(first, "a.txt").getName());
        equal(1, Files.readAllBytes(new File(folder, "a.txt").toPath())[0]);
        File second = LocalFiles.temporary(folder);
        mkdir(folder, second.getName());
        mkdir(folder, "d.x");
        equal("d.x (1)", LocalFiles.publish(second, "d.x").getName());
        Files.createSymbolicLink(new File(folder, "link").toPath(), new File(base, "nowhere").toPath());
        equal("link (1)", LocalFiles.unused(folder, "link", false).getName());
        equal("[a (1).txt, a.txt, d.x, d.x (1)]", listed(LocalFiles.list(folder, Collections.<File>emptyList())));
        equal("[a (1).txt, a.txt, d.x]", listed(LocalFiles.list(folder,
                Collections.singletonList(new File(folder, "d.x (1)")))));
        truth(LocalFiles.list(new File(folder, "a.txt"), Collections.<File>emptyList()) == null);

        List<LocalFiles.Node> nodes = new ArrayList<>();
        nodes.add(node("root", true));
        nodes.add(node("a\u200b", true, "root"));
        nodes.add(node("a_", true, "root"));
        nodes.add(node("x\uFFFD", false, "root", "a\u200b"));
        nodes.add(node("x_", false, "root", "a\u200b"));
        nodes.add(node("y", false, "root", "a_"));
        equal("[a_, a_ (1), a_/x_, a_/x_ (1), a_ (1)/y]", LocalFiles.remotePaths(nodes).toString());
    }

    private static void containment(File base) throws Exception {
        File chosen = mkdir(base, "chosen");
        File outside = mkdir(base, "outside");
        truth(LocalFiles.within(chosen, new File(chosen, "a/b")));
        truth(!LocalFiles.within(chosen, outside));
        truth(!LocalFiles.within(chosen, new File(base, "chosen-2")));
        truth(!LocalFiles.within(chosen, new File(chosen, "../outside")));
        Files.createSymbolicLink(new File(chosen, "out").toPath(), outside.toPath());
        truth(!LocalFiles.within(chosen, new File(chosen, "out")));
        for (String bad : new String[] {"..", "a/b", "../x", "out", ""}) {
            try {
                LocalFiles.child(chosen, bad);
                throw new AssertionError(bad);
            } catch (IOException expected) {
                // Refused.
            }
        }

        Files.write(new File(outside, "keep").toPath(), new byte[] {1});
        File temporary = mkdir(chosen, LocalFiles.temporary(chosen).getName());
        Files.createSymbolicLink(new File(temporary, "out").toPath(), outside.toPath());
        Files.write(new File(mkdir(temporary, "in"), "f").toPath(), new byte[] {1});
        LocalFiles.discard(outside);
        LocalFiles.discard(temporary);
        truth(!temporary.exists() && new File(outside, "keep").exists());
    }

    private static void walking(File base) throws Exception {
        File tree = mkdir(base, "tree");
        File inner = mkdir(tree, "inner");
        mkdir(tree, "empty");
        Files.write(new File(inner, "\u044f b").toPath(), new byte[] {1, 2, 3});
        Files.createSymbolicLink(new File(inner, "loop").toPath(), tree.toPath());
        Files.createSymbolicLink(new File(inner, "self").toPath(), new File(inner, "self").toPath());
        truth(new ProcessBuilder("mkfifo", new File(tree, "pipe").getPath()).start().waitFor() == 0);
        LocalFiles.Tree found = walk(tree, 100, 10);
        equal(4, found.nodes.size());
        equal(3, (int) found.bytes);
        equal(3, found.skipped);
        equal("[empty, inner, inner/\u044f b]", LocalFiles.remotePaths(found.nodes).toString());
        limit(LocalFiles.Limit.TOO_MANY, tree, 3, 10);
        limit(LocalFiles.Limit.TOO_DEEP, tree, 100, 1);
        try {
            LocalFiles.walk(tree, Collections.<File>emptyList(), () -> true, 100, 10);
            throw new AssertionError();
        } catch (LocalFiles.Refused expected) {
            truth(expected.limit == LocalFiles.Limit.CANCELLED);
        }
        equal(2, LocalFiles.walk(tree, Collections.singletonList(inner), () -> false, 100, 10).nodes.size());
        try {
            walk(new File(inner, "loop"), 100, 10);
            throw new AssertionError();
        } catch (IOException expected) {
            // A link is not a folder to upload.
        }
    }

    private static LocalFiles.Tree walk(File start, int nodes, int depth) throws Exception {
        return LocalFiles.walk(start, Collections.<File>emptyList(), () -> false, nodes, depth);
    }

    private static void limit(LocalFiles.Limit expected, File start, int nodes, int depth) throws Exception {
        try {
            walk(start, nodes, depth);
            throw new AssertionError(expected);
        } catch (LocalFiles.Refused refused) {
            truth(refused.limit == expected);
        }
    }

    private static LocalFiles.Node node(String name, boolean directory, String... parents) {
        return new LocalFiles.Node(Arrays.asList(parents), name, null, directory, 0);
    }

    private static String listed(List<SftpEntry> entries) {
        List<String> names = new ArrayList<>();
        for (SftpEntry entry : entries) names.add(entry.name);
        Collections.sort(names);
        return names.toString();
    }

    private static File mkdir(File parent, String name) {
        File result = new File(parent, name);
        truth(result.mkdir());
        return result;
    }

    private static void delete(File file) {
        if (!Files.isSymbolicLink(file.toPath())) {
            File[] children = file.listFiles();
            if (children != null) for (File child : children) delete(child);
        }
        file.delete();
    }

    private static void truth(boolean value) {
        if (!value) throw new AssertionError();
    }

    private static void equal(Object expected, Object actual) {
        if (!String.valueOf(expected).equals(String.valueOf(actual))) {
            throw new AssertionError(expected + " != " + actual);
        }
    }
}
