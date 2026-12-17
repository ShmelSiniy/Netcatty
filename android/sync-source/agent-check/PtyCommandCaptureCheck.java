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
        PtyCommandCapture capture = new PtyCommandCapture(marker);
        send(capture, "echo before\r\n__NC_" + marker + "_S\r\n");
        send(capture, "hello мир\r\n__NC_" + marker + "_E:not-a-status\r\n");
        check(!capture.isFinished());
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
