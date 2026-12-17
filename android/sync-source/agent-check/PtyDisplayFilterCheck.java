package io.github.shmelsiniy.netcatty.android;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

public final class PtyDisplayFilterCheck {
    private static void check(boolean value) { if (!value) throw new AssertionError(); }
    private static String text(byte[] bytes) { return new String(bytes, StandardCharsets.UTF_8); }
    private static byte[] bytes(String value) { return value.getBytes(StandardCharsets.UTF_8); }
    public static void main(String[] args) throws Exception {
        String id = "0123456789abcdef0123456789abcdef";
        String script = "printf wrapper_" + id + "\n";
        String input = "before " + script.substring(0, script.length() - 1) + "\r\n"
                + "\r\n__NC_" + id + "_S\r\nпривет\r\n"
                + "__NC_" + id + "_E:42\r\nprompt";
        String expected = "before echo hello\r\n\r\nпривет\r\nprompt";
        byte[] raw = bytes(input);
        for (int split = 0; split <= raw.length; split++) {
            PtyDisplayFilter filter = new PtyDisplayFilter(script, id, "echo hello");
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            out.write(filter.accept(raw, split));
            byte[] rest = java.util.Arrays.copyOfRange(raw, split, raw.length);
            out.write(filter.accept(rest, rest.length));
            out.write(filter.drain());
            check(expected.equals(text(out.toByteArray())));
        }
        PtyDisplayFilter filter = new PtyDisplayFilter(script, id, "bad\u001b[31m");
        byte[] echo = bytes(script.substring(0, script.length() - 1));
        check("bad\\u001b[31m".equals(text(filter.accept(echo, echo.length))));
        filter = new PtyDisplayFilter(script, id, "echo hello");
        String ordinary = "abc __NC_not_ours_E:0\r\nUTF-8: кириллица";
        byte[] ordinaryBytes = bytes(ordinary);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte b : ordinaryBytes) out.write(filter.accept(new byte[] {b}, 1));
        out.write(filter.drain());
        check(ordinary.equals(text(out.toByteArray())));
        filter = new PtyDisplayFilter(script, id, "echo hello");
        String insideLine = "output __NC_" + id + "_E:0\r\n__NC_" + id + "_S_extra\r\n";
        byte[] inside = bytes(insideLine);
        out.reset();
        out.write(filter.accept(inside, inside.length));
        out.write(filter.drain());
        check(insideLine.equals(text(out.toByteArray())));
        filter = new PtyDisplayFilter(script, id, "echo hello");
        byte[] partial = bytes("Password_");
        out.reset();
        out.write(filter.accept(partial, partial.length));
        out.write(filter.flushPending());
        check("Password_".equals(text(out.toByteArray())));
        System.out.println("Terminal display filtering checks passed.");
    }
}
