package io.github.shmelsiniy.netcatty.android;

import java.util.ArrayList;
import java.util.List;

final class SftpPathsCheck {
    public static void main(String[] args) {
        equal("/a", SftpPaths.join("/", "a"));
        equal("/a/b", SftpPaths.join("/a", "b"));
        equal("/", SftpPaths.parent("/a"));
        equal("/", SftpPaths.parent("/"));
        equal("/a", SftpPaths.parent("/a/b/"));
        equal("b", SftpPaths.name("/a/b"));
        equal("", SftpPaths.name("/"));
        equal("/h/x", SftpPaths.typed("/c", "/h", "~/x"));
        equal("/h", SftpPaths.typed("/c", "/h", "~"));
        equal("/c/x", SftpPaths.typed("/c", "/h", "x"));
        equal("/x", SftpPaths.typed("/c", "/h", "/x"));
        equal("/a\\*b\\?c\\\\d [e]", SftpPaths.escape("/a*b?c\\d [e]"));

        for (String bad : new String[] {"", ".", "..", "a/b", "a\0b"}) truth(!SftpPaths.isEntryName(bad));
        truth(SftpPaths.isEntryName("..."));
        truth(!SftpPaths.isNewName("a\nb"));
        truth(!SftpPaths.isNewName(repeat("\u044f", 128)));
        truth(SftpPaths.isNewName(repeat("\u044f", 127)));
        truth(!SftpPaths.isAddressable("a\uFFFD"));

        equal("a\\u202Eb\\u000A", SftpPaths.display("a\u202eb\n"));
        equal("file", SftpPaths.localName(".."));
        equal("file", SftpPaths.localName("."));
        equal("file", SftpPaths.localName(""));
        equal(".._.._etc_passwd", SftpPaths.localName("../../etc/passwd"));
        equal("a_b_c_d_", SftpPaths.localName("a\\b\0c\u202ed\u2066"));
        equal("a\\b", SftpPaths.uploadName("a\\b"));
        equal("\u041f\u0440\u0438\u0432\u0435\u0442 \ud83d\ude00.txt", SftpPaths.localName("\u041f\u0440\u0438\u0432\u0435\u0442 \ud83d\ude00.txt"));
        String longName = SftpPaths.localName(repeat("\u044f", 300) + ".tar");
        truth(longName.endsWith(".tar") && bytes(longName) <= 200);
        equal("a (1).txt", SftpPaths.numbered("a.txt", 1));
        equal(".env (2)", SftpPaths.numbered(".env", 2));
        truth(bytes(SftpPaths.numbered(repeat("a", 300), 3)) <= 255);

        equal("1023 B", SftpPaths.size(1023));
        equal("1.5 KB", SftpPaths.size(1536));
        equal("1.0 MB", SftpPaths.size(1 << 20));
        equal("2.00 GB", SftpPaths.size(2L << 30));
        equal("drwxr-xr-x", SftpPaths.mode(0755, true, false));
        equal("-rw-------", SftpPaths.mode(0600, false, false));
        equal("lrwxrwxrwx", SftpPaths.mode(0777, false, true));

        List<SftpEntry> entries = new ArrayList<>();
        entries.add(entry("b", false, 10, 3));
        entries.add(entry("A", false, 30, 1));
        entries.add(entry("z", true, 0, 2));
        entries.add(entry("c", false, 20, 2));
        order(entries, SftpPaths.SORT_NAME, "z A b c");
        order(entries, SftpPaths.SORT_NAME_REVERSE, "z c b A");
        order(entries, SftpPaths.SORT_SIZE, "z A c b");
        order(entries, SftpPaths.SORT_DATE, "z b c A");
        System.out.println("SFTP path checks passed");
    }

    private static SftpEntry entry(String name, boolean directory, long size, long modified) {
        return new SftpEntry(name, directory, false, size, modified, 0644, 0, 0);
    }

    private static void order(List<SftpEntry> entries, int sort, String expected) {
        entries.sort(SftpPaths.order(sort));
        StringBuilder names = new StringBuilder();
        for (SftpEntry item : entries) names.append(names.length() > 0 ? " " : "").append(item.name);
        equal(expected, names.toString());
    }

    private static String repeat(String value, int count) {
        return new String(new char[count]).replace("\0", value);
    }

    private static int bytes(String value) {
        return value.getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
    }

    private static void truth(boolean value) {
        if (!value) throw new AssertionError();
    }

    private static void equal(String expected, String actual) {
        if (!expected.equals(actual)) throw new AssertionError(expected + " != " + actual);
    }
}
