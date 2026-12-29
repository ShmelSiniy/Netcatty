package io.github.shmelsiniy.netcatty.android;

import java.nio.charset.StandardCharsets;
import java.util.Calendar;
import java.util.GregorianCalendar;
import java.util.Locale;
import java.util.TimeZone;

final class ShellSyntax {
    static final int COMMAND_BYTES = 8500;
    static final String PATH = "PATH=$PATH:/opt/bin:/usr/bin:/bin; ";
    static final int MISSING = 44;
    static final int EXISTS = 45;
    static final int WRONG_TYPE = 46;
    static final int DENIED = 13;
    static final String SFTP_SERVER = "/usr/libexec/sftp-server";
    private static final String STAT = "stat -c 'E %f %s %Y %u %g %n'";
    private static final String LS = "ls -lnd";
    private static final int CHUNK = 64;
    private static final String MONTHS = "JanFebMarAprMayJunJulAugSepOctNovDec";

    static final class Item {
        final SftpEntry entry;
        final boolean regular;

        Item(SftpEntry entry, boolean regular) {
            this.entry = entry;
            this.regular = regular;
        }
    }

    private ShellSyntax() {}

    static String quote(String path) {
        if (path == null || !path.startsWith("/") || path.indexOf('\0') >= 0 || path.indexOf('\n') >= 0
                || path.indexOf('\r') >= 0 || path.indexOf('\uFFFD') >= 0) {
            throw new IllegalArgumentException("path");
        }
        return "'" + path.replace("'", "'\\''") + "'";
    }

    static String command(String text) {
        if (text.getBytes(StandardCharsets.UTF_8).length > COMMAND_BYTES) {
            throw new IllegalArgumentException("length");
        }
        return text;
    }

    static String probe(String token) {
        return "v=NC; if [ -d / ]; then printf '%s\\n' \"${v}" + token + "\"; printf 'H %s\\n' \"$(pwd)\"; "
                + "stat -c %f / >/dev/null 2>&1 && echo T; [ -x " + SFTP_SERVER + " ] && echo S; fi; exit 0";
    }

    static String exists(String variable) {
        return "{ [ -e \"$" + variable + "\" ] || [ -L \"$" + variable + "\" ]; }";
    }

    static String list(String directory, boolean stat) {
        return command("cd " + quote(directory) + " 2>/dev/null || exit " + MISSING + "\n"
                + "[ -r . ] || exit " + DENIED + "\n"
                + "nl=$(printf '\\nx'); nl=${nl%x}; n=0; s=0; set --\n"
                + "for f in ./* ./.[!.]* ./..?*; do\n"
                + "[ -e \"$f\" ] || [ -L \"$f\" ] || continue\n"
                + "case $f in *\"$nl\"*) s=$((s+1)); continue;; esac\n"
                + "set -- \"$@\" \"$f\"; n=$((n+1))\n"
                + "if [ $n -ge " + CHUNK + " ]; then " + (stat ? STAT : LS) + " \"$@\" 2>/dev/null; set --; n=0; fi\n"
                + "done\n"
                + "[ $n -gt 0 ] && " + (stat ? STAT : LS) + " \"$@\" 2>/dev/null\n"
                + "echo \"Z $s\"");
    }

    static String one(String path, boolean stat, boolean follow) {
        String tool = (stat ? STAT : LS) + (follow ? " -L" : "");
        return command("p=" + quote(path) + "; " + exists("p") + " || exit " + MISSING + "; " + tool + " \"$p\"");
    }

    static Item parse(String line, boolean stat, long now) {
        return stat ? parseStat(line) : parseList(line, now);
    }

    private static Item parseStat(String line) {
        String[] parts = line.split(" ", 7);
        if (parts.length != 7 || !parts[0].equals("E")) return null;
        try {
            int mode = Integer.parseInt(parts[1], 16);
            String name = relative(parts[6]);
            int type = mode & 0170000;
            return new Item(new SftpEntry(name, type == 0040000, type == 0120000, Long.parseLong(parts[2]),
                    Long.parseLong(parts[3]) * 1000L, mode & 07777, Integer.parseInt(parts[4]),
                    Integer.parseInt(parts[5])), type == 0100000);
        } catch (NumberFormatException malformed) {
            return null;
        }
    }

    private static String relative(String name) {
        return name.startsWith("./") ? name.substring(2) : name;
    }

    private static Item parseList(String line, long now) {
        if (line.length() < 11) return null;
        char type = line.charAt(0);
        if ("-dlcbps".indexOf(type) < 0) return null;
        int at = 0;
        String[] fields = new String[5];
        int count = 0;
        int start = line.indexOf(" ./");
        int absolute = line.indexOf(" /");
        if (start < 0 || (absolute >= 0 && absolute < start)) start = absolute;
        if (start < 0) return null;
        String head = line.substring(0, start).trim();
        String[] words = head.split(" +");
        if (words.length < 8) return null;
        String name = line.substring(start + 1);
        if (type == 'l') {
            at = name.indexOf(" -> ");
            if (at < 0 || name.indexOf(" -> ", at + 1) >= 0) return null;
            name = name.substring(0, at);
        }
        for (int i = words.length - 3; i < words.length; i++) fields[count++] = words[i];
        try {
            long size = type == 'c' || type == 'b' ? 0 : Long.parseLong(words[words.length - 4]);
            return new Item(new SftpEntry(relative(name), type == 'd', type == 'l', size,
                    time(fields[0], fields[1], fields[2], now), permissions(words[0]),
                    Integer.parseInt(words[2]), Integer.parseInt(words[3])), type == '-');
        } catch (NumberFormatException malformed) {
            return null;
        }
    }

    static int permissions(String text) {
        if (text.length() < 10) return 0;
        int result = 0;
        for (int i = 0; i < 9; i++) {
            char c = text.charAt(i + 1);
            if (c != '-' && c != 'S' && c != 'T') result |= 0400 >> i;
        }
        if ("sS".indexOf(text.charAt(3)) >= 0) result |= 04000;
        if ("sS".indexOf(text.charAt(6)) >= 0) result |= 02000;
        if ("tT".indexOf(text.charAt(9)) >= 0) result |= 01000;
        return result;
    }

    static long time(String month, String day, String last, long now) {
        int index = MONTHS.indexOf(month.length() == 3 ? month : "?");
        if (index < 0 || index % 3 != 0) return 0;
        try {
            GregorianCalendar value = new GregorianCalendar(TimeZone.getTimeZone("UTC"), Locale.ROOT);
            value.setTimeInMillis(now);
            int year = value.get(Calendar.YEAR);
            int colon = last.indexOf(':');
            int hour = colon < 0 ? 0 : Integer.parseInt(last.substring(0, colon));
            int minute = colon < 0 ? 0 : Integer.parseInt(last.substring(colon + 1));
            if (colon < 0) year = Integer.parseInt(last);
            value.clear();
            value.set(year, index / 3, Integer.parseInt(day), hour, minute);
            if (colon >= 0 && value.getTimeInMillis() > now + 86400000L) value.add(Calendar.YEAR, -1);
            return value.getTimeInMillis();
        } catch (NumberFormatException malformed) {
            return 0;
        }
    }
}
