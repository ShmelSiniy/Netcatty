package io.github.shmelsiniy.netcatty.android;

import java.nio.charset.StandardCharsets;
import java.util.Comparator;
import java.util.Locale;

final class SftpPaths {
    static final int SORT_NAME = 0;
    static final int SORT_NAME_REVERSE = 1;
    static final int SORT_SIZE = 2;
    static final int SORT_DATE = 3;
    private static final int LOCAL_NAME_BYTES = 200;
    private static final int REMOTE_NAME_BYTES = 255;

    private SftpPaths() {}

    static String join(String directory, String name) {
        return directory.endsWith("/") ? directory + name : directory + "/" + name;
    }

    static String parent(String path) {
        int end = path.length();
        while (end > 1 && path.charAt(end - 1) == '/') end--;
        int slash = path.lastIndexOf('/', end - 1);
        return slash <= 0 ? "/" : path.substring(0, slash);
    }

    static String name(String path) {
        int end = path.length();
        while (end > 1 && path.charAt(end - 1) == '/') end--;
        int slash = path.lastIndexOf('/', end - 1);
        return path.substring(slash + 1, end);
    }

    static String typed(String current, String home, String value) {
        String text = value;
        if (text.equals("~")) return home;
        if (text.startsWith("~/")) text = join(home, text.substring(2));
        return text.startsWith("/") ? text : join(current, text);
    }

    static String escape(String path) {
        StringBuilder result = new StringBuilder(path.length() + 8);
        for (int i = 0; i < path.length(); i++) {
            char c = path.charAt(i);
            if (c == '\\' || c == '*' || c == '?') result.append('\\');
            result.append(c);
        }
        return result.toString();
    }

    static boolean isEntryName(String name) {
        return name != null && !name.isEmpty() && !name.equals(".") && !name.equals("..")
                && name.indexOf('/') < 0 && name.indexOf('\0') < 0;
    }

    static boolean isAddressable(String name) {
        return name.indexOf('\uFFFD') < 0;
    }

    static boolean isNewName(String name) {
        if (!isEntryName(name) || !isAddressable(name)) return false;
        for (int i = 0; i < name.length(); i++) if (Character.isISOControl(name.charAt(i))) return false;
        return name.getBytes(StandardCharsets.UTF_8).length <= REMOTE_NAME_BYTES;
    }

    static boolean isHiddenCharacter(int c) {
        return Character.isISOControl(c) || c == 0x061c || c == 0x200b || c == 0x200e || c == 0x200f
                || (c >= 0x2028 && c <= 0x202e) || (c >= 0x2060 && c <= 0x2064)
                || (c >= 0x2066 && c <= 0x2069) || c == 0xfeff;
    }

    static String display(String text) {
        StringBuilder result = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (isHiddenCharacter(c)) result.append(String.format(Locale.ROOT, "\\u%04X", (int) c));
            else result.append(c);
        }
        return result.toString();
    }

    static String localName(String name) {
        return clean(name, true, LOCAL_NAME_BYTES);
    }

    static String uploadName(String name) {
        return clean(name, false, REMOTE_NAME_BYTES);
    }

    private static String clean(String name, boolean backslash, int limit) {
        StringBuilder result = new StringBuilder();
        String value = name == null ? "" : name;
        for (int i = 0; i < value.length(); ) {
            int c = value.codePointAt(i);
            i += Character.charCount(c);
            boolean bad = c == '/' || (backslash && c == '\\') || isHiddenCharacter(c)
                    || (c >= 0xd800 && c <= 0xdfff);
            result.appendCodePoint(bad ? '_' : c);
        }
        String cleaned = result.toString();
        if (cleaned.isEmpty() || cleaned.equals(".") || cleaned.equals("..")) return "file";
        return shorten(cleaned, limit);
    }

    private static String shorten(String name, int limit) {
        if (name.getBytes(StandardCharsets.UTF_8).length <= limit) return name;
        int dot = name.lastIndexOf('.');
        String extension = dot > 0 && name.length() - dot <= 16 ? name.substring(dot) : "";
        String stem = name.substring(0, name.length() - extension.length());
        int room = limit - extension.getBytes(StandardCharsets.UTF_8).length;
        StringBuilder kept = new StringBuilder();
        int used = 0;
        for (int i = 0; i < stem.length(); ) {
            int c = stem.codePointAt(i);
            i += Character.charCount(c);
            used += new String(Character.toChars(c)).getBytes(StandardCharsets.UTF_8).length;
            if (used > room) break;
            kept.appendCodePoint(c);
        }
        return kept + extension;
    }

    static String numbered(String name, int number) {
        int dot = name.lastIndexOf('.');
        String extension = dot > 0 ? name.substring(dot) : "";
        String suffix = " (" + number + ")" + extension;
        String stem = name.substring(0, name.length() - extension.length());
        int room = REMOTE_NAME_BYTES - suffix.getBytes(StandardCharsets.UTF_8).length;
        return (room <= 0 ? "file" : shorten(stem, room)) + suffix;
    }

    static String numbered(String name, int number, boolean directory) {
        if (!directory) return numbered(name, number);
        String suffix = " (" + number + ")";
        return shorten(name.replace('.', '\0'), REMOTE_NAME_BYTES - suffix.length()).replace('\0', '.') + suffix;
    }

    static String temporaryName(byte[] random, String suffix) {
        StringBuilder name = new StringBuilder(".netcatty-");
        for (byte value : random) name.append(String.format(Locale.ROOT, "%02x", value & 0xff));
        return name.append(suffix).toString();
    }

    /** True only for the names this app gives its unfinished transfers. */
    static boolean isTemporary(String name) {
        return name.matches("\\.netcatty-[0-9a-f]{16}\\.part");
    }

    static String size(long bytes) {
        if (bytes < 1024) return Tr.f("%d B", bytes);
        if (bytes < 1024L * 1024) return Tr.f("%.1f KB", bytes / 1024.0);
        if (bytes < 1024L * 1024 * 1024) return Tr.f("%.1f MB", bytes / (1024.0 * 1024));
        return Tr.f("%.2f GB", bytes / (1024.0 * 1024 * 1024));
    }

    static String mode(int permissions, boolean directory, boolean link) {
        StringBuilder result = new StringBuilder().append(link ? 'l' : directory ? 'd' : '-');
        String letters = "rwxrwxrwx";
        for (int i = 0; i < 9; i++) result.append((permissions & (0400 >> i)) != 0 ? letters.charAt(i) : '-');
        return result.toString();
    }

    static Comparator<SftpEntry> order(int sort) {
        Comparator<SftpEntry> byName = (a, b) -> {
            int result = a.name.compareToIgnoreCase(b.name);
            return result != 0 ? result : a.name.compareTo(b.name);
        };
        Comparator<SftpEntry> chosen = sort == SORT_SIZE ? (a, b) -> Long.compare(b.size, a.size)
                : sort == SORT_DATE ? (a, b) -> Long.compare(b.modified, a.modified)
                : sort == SORT_NAME_REVERSE ? byName.reversed() : byName;
        return (a, b) -> {
            if (a.directory != b.directory) return a.directory ? -1 : 1;
            int result = chosen.compare(a, b);
            return result != 0 ? result : byName.compare(a, b);
        };
    }
}
