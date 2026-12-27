package io.github.shmelsiniy.netcatty.android;

import java.nio.charset.StandardCharsets;

final class ShellActivityCheck {
    private static long now;

    public static void main(String[] args) {
        ShellActivity shell = new ShellActivity();
        check(!shell.busy());
        shell.connecting();
        output(shell, "Welcome\r\nuser@host:~$ ");
        check(shell.busy());
        quiet(shell);
        check(!shell.busy());

        type(shell, "sleep 10");
        check(!shell.busy());
        output(shell, "sleep 10");
        type(shell, "\r");
        quiet(shell);
        check(shell.busy());
        output(shell, "\r\n\u001b[?2004l\r");
        quiet(shell);
        check(shell.busy());
        type(shell, "\u0003");
        output(shell, "^C\r\n\u001b[?2004h\u001b]0;user@host: ~\u0007\u001b[01;32muser@host\u001b[00m:\u001b[01;34m~\u001b[00m$ ");
        quiet(shell);
        check(!shell.busy());

        type(shell, "\r");
        output(shell, "\r\n\u276f ");
        quiet(shell);
        check(!shell.busy());

        type(shell, "apt\r");
        output(shell, "\r\nProgress: 45%");
        quiet(shell);
        check(shell.busy());
        output(shell, "\r[=====>");
        quiet(shell);
        check(shell.busy());
        output(shell, "\r######");
        quiet(shell);
        check(shell.busy());
        output(shell, "\r\n# ");
        quiet(shell);
        check(!shell.busy());

        type(shell, "tail -f log\r");
        output(shell, "\r\ncost: 5$");
        quiet(shell);
        check(!shell.busy());
        output(shell, "\r\nnext line without prompt\r\n");
        check(shell.busy());

        type(shell, "vim x\r");
        output(shell, "\r\n\u001b[?1049h\u001b[H~\r\n$ ");
        quiet(shell);
        check(shell.busy());
        type(shell, ":q\r");
        output(shell, "\u001b[?1049l\ruser@host:~$ ");
        quiet(shell);
        check(!shell.busy());

        type(shell, "\u001b[200~one\rtwo\u001b[201~");
        check(!shell.busy());
        type(shell, "one\ntwo\n");
        check(shell.busy());
        output(shell, "\r\n\u001b]133;B\u0007");
        check(!shell.busy());

        shell.submit();
        output(shell, "user@host:~$ ");
        quiet(shell);
        check(shell.busy());
        output(shell, "cmd\r\n<a>text</a>");
        quiet(shell);
        check(shell.busy());
        shell.closed();
        check(!shell.busy());
        System.out.println("Shell activity checks passed");
    }

    private static void type(ShellActivity shell, String value) {
        shell.input(value.getBytes(StandardCharsets.UTF_8));
    }

    private static void output(ShellActivity shell, String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        shell.output(bytes, bytes.length, now);
    }

    private static void quiet(ShellActivity shell) {
        now += ShellActivity.QUIET_MS;
        shell.quiet(now);
    }

    private static void check(boolean condition) {
        if (!condition) throw new AssertionError();
    }
}
