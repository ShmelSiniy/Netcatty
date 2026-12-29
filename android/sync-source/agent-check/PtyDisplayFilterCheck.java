package io.github.shmelsiniy.netcatty.android;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

public final class PtyDisplayFilterCheck {
    private static void check(boolean value) { if (!value) throw new AssertionError(); }
    private static String text(byte[] bytes) { return new String(bytes, StandardCharsets.UTF_8); }
    private static byte[] bytes(String value) { return value.getBytes(StandardCharsets.UTF_8); }
    // Real bash 5 PTY capture, 40 columns.
    private static final String NARROW_COLOR =
        " if [ -n \"${BASH_VERSION-}\" ];\r; then case \"$PS1\" in *'nc=fedcba98765432\r210fedcba9876543210'*) ;; *) PS1='\\[\\e]13\r33;A;nc=fedcba9876543210fedcba9876543210\\\r\\a\\]'\"$PS1\"'\\[\\e]133;B;nc=fedcba987654321\r10fedcba9876543210\\a\\]';; esac; fi; print\rtf '\\n%s%s\\n' '__NC_0123456789abcdef01234\r456789abcdef' '_S'; if __nc_0123456789abc\rcdef0123456789abcdef=$(printf %s 'cHdk' |\r| command base64 -d && printf .); then ev\rval \"${__nc_0123456789abcdef0123456789abc\rcdef%.}\"; else printf '%s\\n' 'Cannot deco\rode command'; false; fi; printf '\\n%s%s%s\rs\\n' '__NC_0123456789abcdef0123456789abcd\rdef' '_E:' \"$?\"; unset __nc_0123456789abc\rcdef0123456789abcdef\r\n\u001b[?2004l\r\r\n__NC_0123456789abcdef0123456789abcdef_S\r\n/root\r\n\r\n__NC_0123456789abcdef0123456789abcdef_E:0\r\n\u001b[?2004h\u001b[9P\u001b]133;A;nc=fedcba9876543210fedcba9876543210\u0007\u001b[01;32mroot@boobby\u001b[00m:\u001b[01;34m/tmp/build-00/s/209364307382/scr\r\n\ratchpad/h\u001b[00m# \u001b]133;B;nc=fedcba9876543210fedcba9876543210\u0007";
    // Real bash 5 PTY capture, 40 columns.
    private static final String NARROW_PLAIN =
        " if [ -n \"${BASH_VERSION-}\" ];\r; then case \"$PS1\" in *'nc=fedcba98765432\r210fedcba9876543210'*) ;; *) PS1='\\[\\e]13\r33;A;nc=fedcba9876543210fedcba9876543210\\\r\\a\\]'\"$PS1\"'\\[\\e]133;B;nc=fedcba987654321\r10fedcba9876543210\\a\\]';; esac; fi; print\rtf '\\n%s%s\\n' '__NC_0123456789abcdef01234\r456789abcdef' '_S'; if __nc_0123456789abc\rcdef0123456789abcdef=$(printf %s 'cHdk' |\r| command base64 -d && printf .); then ev\rval \"${__nc_0123456789abcdef0123456789abc\rcdef%.}\"; else printf '%s\\n' 'Cannot deco\rode command'; false; fi; printf '\\n%s%s%s\rs\\n' '__NC_0123456789abcdef0123456789abcd\rdef' '_E:' \"$?\"; unset __nc_0123456789abc\rcdef0123456789abcdef\r\n\u001b[?2004l\r\r\n__NC_0123456789abcdef0123456789abcdef_S\r\n/root\r\n\r\n__NC_0123456789abcdef0123456789abcdef_E:0\r\n\u001b[?2004h\u001b[4P\u001b]133;A;nc=fedcba9876543210fedcba9876543210\u0007root@boobby:/tmp/build-00/s/209364307382/scr\r\n\ratchpad/h# \u001b]133;B;nc=fedcba9876543210fedcba9876543210\u0007";
    // Real bash 5 PTY capture, 120 columns.
    private static final String WIDE_COLOR =
        " if [ -n \"${BASH_VERSION-}\" ]; then case \"$PS1\" in *'nc=fedcba98765432\r210fedcba9876543210'*) ;; *) PS1='\\[\\e]133;A;nc=fedcba9876543210fedcba9876543210\\a\\]'\"$PS1\"'\\[\\e]133;B;nc=fedcba987654321\r10fedcba9876543210\\a\\]';; esac; fi; printf '\\n%s%s\\n' '__NC_0123456789abcdef0123456789abcdef' '_S'; if __nc_0123456789abc\rcdef0123456789abcdef=$(printf %s 'cHdk' | command base64 -d && printf .); then eval \"${__nc_0123456789abcdef0123456789abc\rcdef%.}\"; else printf '%s\\n' 'Cannot decode command'; false; fi; printf '\\n%s%s%s\\n' '__NC_0123456789abcdef0123456789abcd\rdef' '_E:' \"$?\"; unset __nc_0123456789abcdef0123456789abcdef\r\n\u001b[?2004l\r\r\n__NC_0123456789abcdef0123456789abcdef_S\r\n/root\r\n\r\n__NC_0123456789abcdef0123456789abcdef_E:0\r\n\u001b[?2004h\u001b]133;A;nc=fedcba9876543210fedcba9876543210\u0007\u001b[01;32mroot@boobby\u001b[00m:\u001b[01;34m/root\u001b[00m# \u001b]133;B;nc=fedcba9876543210fedcba9876543210\u0007";

    private static String run(String raw, String script, String id, String command, int chunk) throws Exception {
        PtyDisplayFilter filter = new PtyDisplayFilter(script, id, command);
        byte[] data = bytes(raw);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (int i = 0; i < data.length; i += chunk) {
            byte[] part = java.util.Arrays.copyOfRange(data, i, Math.min(data.length, i + chunk));
            out.write(filter.accept(part, part.length));
        }
        out.write(filter.drain());
        return text(out.toByteArray());
    }

    public static void main(String[] args) throws Exception {
        String id = "0123456789abcdef0123456789abcdef";
        String script = PtyCommandCapture.agentScript(id, "fedcba9876543210fedcba9876543210", "pwd", false);
        // Real captures: displayed text must be the command, CRLF, the output, then the next prompt only.
        String[] captures = {NARROW_COLOR, NARROW_PLAIN, WIDE_COLOR};
        for (String capture : captures) {
            String tail = capture.substring(capture.indexOf("\u001b[?2004h"));
            // Output is the working directory of the harness; locate it in the capture.
            int s = capture.indexOf("_S\r\n") + 4;
            String output = capture.substring(s, capture.indexOf("\r\n", s) + 2);
            String expected = "pwd\r\n" + output + tail;
            for (int chunk : new int[] {1, 2, 3, 7, 40, 4096}) check(expected.equals(run(capture, script, id, "pwd", chunk)));
            String shown = run(capture, script, id, "pwd", 5);
            check(!shown.contains("__NC_") && !shown.contains("printf") && !shown.contains("base64"));
        }
        // Output without trailing newline, multi-line commands and empty output.
        String prefix = "echo\r\n\u001b[?2004l\r\r\n__NC_" + id + "_S\r\n";
        check("a\r\nb\r\nabc\r\nPROMPT".equals(run(prefix + "abc\r\n__NC_" + id + "_E:0\r\nPROMPT", script, id, "a\nb", 3)));
        check("x\r\nPROMPT".equals(run(prefix + "\r\n__NC_" + id + "_E:0\r\nPROMPT", script, id, "x", 1)));
        check("x\r\nabc\r\n\r\nPROMPT".equals(run(prefix + "abc\r\n\r\n\r\n__NC_" + id + "_E:0\r\nPROMPT", script, id, "x", 1)));
        check("x\r\nabc\r\nPROMPT".equals(run(prefix + "abc\r\n__NC_" + id + "_E:7\r\nPROMPT", script, id, "x", 2)));
        // BusyBox ash echoes the short script, wrapped at the terminal width, and asks for the cursor after its prompt.
        String direct = PtyCommandCapture.shortScript(id, "pwd");
        String ash = direct.substring(0, 40) + "\r\r\n" + direct.substring(40, direct.length() - 1) + "\r\n\r\n__NC_" + id
                + "_S\r\n/root\r\n\r\n__NC_" + id + "_E:0\r\n/root # \u001b[6n";
        for (int chunk : new int[] {1, 7, 4096}) {
            check("pwd\r\n/root\r\n/root # \u001b[6n".equals(run(ash, direct, id, "pwd", chunk)));
        }
        // Control characters in the command are escaped.
        check("bad\\u001b[31m\r\n".equals(run(prefix + "__NC_" + id + "_E:0\r\n", script, id, "bad\u001b[31m", 4)));
        // Fail open: start marker never arrives, held echo is released by flushPending.
        PtyDisplayFilter filter = new PtyDisplayFilter(script, id, "pwd");
        byte[] stuck = bytes("Password: ");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(filter.accept(stuck, stuck.length));
        check(out.size() == 0 && filter.hasPending());
        out.write(filter.flushPending());
        check("Password: ".equals(text(out.toByteArray())) && filter.isFinished());
        // After the fail-open flush everything passes through unchanged.
        byte[] more = bytes("later\r\n");
        check("later\r\n".equals(text(filter.accept(more, more.length))));
        // Output that merely resembles the end marker is kept; the real one is hidden.
        filter = new PtyDisplayFilter(script, id, "echo hello");
        String ordinary = "abc __NC_not_ours_E:0\r\nUTF-8: \u043a\u0438\u0440\u0438\u043b\u043b\u0438\u0446\u0430\r\n__NC_" + id + "_S_extra\r\n";
        out.reset();
        out.write(filter.accept(bytes(prefix), bytes(prefix).length));
        for (byte b : bytes(ordinary)) out.write(filter.accept(new byte[] {b}, 1));
        out.write(filter.drain());
        check(("echo hello\r\n" + ordinary).equals(text(out.toByteArray())));
        System.out.println("Terminal display filtering checks passed.");
    }
}
