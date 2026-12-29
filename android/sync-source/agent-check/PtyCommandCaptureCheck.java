package io.github.shmelsiniy.netcatty.android;

import java.nio.charset.StandardCharsets;

public final class PtyCommandCaptureCheck {
    private static void send(PtyCommandCapture capture, String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        for (byte b : bytes) capture.accept(new byte[]{b}, 1);
    }
    private static void check(boolean value) { if (!value) throw new AssertionError(); }
    public static void main(String[] args) {
        String marker = "0123456789abcdef0123456789abcdef";
        String nonce = "fedcba9876543210fedcba9876543210";
        String script = PtyCommandCapture.agentScript(marker, nonce, "echo hi\nls", false);
        // zsh would run "command eval" as an external program; only the plain path may use it.
        check(script.contains("; then eval \"${") && !script.contains("command eval"));
        check(PtyCommandCapture.agentScript(marker, nonce, "echo hi\nls", true)
                .equals(script.replace("; then eval ", "; then command eval ")));
        check(script.endsWith("\r") && script.indexOf('\r') == script.length() - 1);
        for (int i = 0; i < script.length() - 1; i++) check(script.charAt(i) >= 0x20 && script.charAt(i) != 0x7f);
        check(script.startsWith(" if [ -n \"${BASH_VERSION-}\" ]; then case \"$PS1\" in *'nc=" + nonce + "'*) ;; "));
        check(script.contains("PS1='\\[\\e]133;A;nc=" + nonce + "\\a\\]'\"$PS1\"'\\[\\e]133;B;nc=" + nonce + "\\a\\]'"));
        check(script.getBytes(StandardCharsets.UTF_8).length < 4000);
        String direct = PtyCommandCapture.shortScript(marker, "echo 'a b' \"$x\"");
        check(direct.equals(" printf '\\n%s%s\\n' '__NC_" + marker + "' '_S'; command eval 'echo '\\''a b'\\'' \"$x\"'; "
                + "printf '\\n%s%s%s\\n' '__NC_" + marker + "' '_E:' \"$?\"\r"));
        check(PtyCommandCapture.shortScript(marker, "pwd").length() < 200);
        check(PtyCommandCapture.shortScript(marker, "echo hi\nls") == null);
        check(PtyCommandCapture.shortScript(marker, "printf 'a\tb'") == null);
        // The echoed script is hidden and replaced by the command only.
        PtyDisplayFilter filter = new PtyDisplayFilter(script, marker, "echo hi\nls");
        byte[] echo = (script.substring(0, script.length() - 1) + "\r\n").getBytes(StandardCharsets.UTF_8);
        byte[] shown = filter.accept(echo, echo.length);
        check(shown.length == 0);
        byte[] startLine = ("\r\n__NC_" + marker + "_S\r\n").getBytes(StandardCharsets.UTF_8);
        shown = filter.accept(startLine, startLine.length);
        check("echo hi\r\nls\r\n".equals(new String(shown, StandardCharsets.UTF_8)));
        // Bootstrap prints nothing; capture only sees the markers' frame.
        PtyCommandCapture capture = new PtyCommandCapture(marker);
        check(!capture.isStarted() && capture.partial().isEmpty());
        send(capture, "echo before\r\n__NC_" + marker + "_S\r\n");
        send(capture, "hello мир\r\n__NC_" + marker + "_E:not-a-status\r\n");
        check(!capture.isFinished() && capture.isStarted() && capture.partial().contains("hello"));
        send(capture, "__NC_" + marker + "_E:42\r\n");
        check(capture.isFinished());
        check(capture.result().contains("Exit status: 42"));
        check(capture.result().contains("hello мир"));
        check(!capture.result().contains("echo before"));
        PtyCommandCapture overflow = new PtyCommandCapture(marker);
        send(overflow, "__NC_" + marker + "_S\n");
        char[] chars = new char[8192];
        java.util.Arrays.fill(chars, 'x');
        send(overflow, new String(chars) + "__NC_" + marker + "_E:0\n");
        check(!overflow.isFinished());
        send(overflow, "__NC_" + marker + "_E:0\n");
        check(overflow.isFinished());
        PtyCommandCapture noNewline = new PtyCommandCapture(marker);
        send(noNewline, "__NC_" + marker + "_S\r\nno newline\r\n__NC_" + marker + "_E:0\r\n");
        check(noNewline.result().endsWith("Output:\nno newline"));
        PtyCommandCapture withNewline = new PtyCommandCapture(marker);
        send(withNewline, "__NC_" + marker + "_S\r\nline\r\n\r\n__NC_" + marker + "_E:0\r\n");
        check(withNewline.result().endsWith("Output:\nline\r\n"));
    }
}
