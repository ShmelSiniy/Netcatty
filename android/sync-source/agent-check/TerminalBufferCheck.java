package io.github.shmelsiniy.netcatty.android;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

public final class TerminalBufferCheck {
    private static void check(boolean value) { if (!value) throw new AssertionError(); }
    private static byte[] bytes(String value) { return value.getBytes(StandardCharsets.UTF_8); }
    private static String text(byte[] value) { return new String(value, StandardCharsets.UTF_8); }

    public static void main(String[] args) {
        OutputRing ring = new OutputRing(16);
        ring.add(bytes("abc"));
        check("abc".equals(text(ring.snapshot())));
        ring.add(bytes("\ndefghij\n"));
        ring.add(bytes("klmnop"));
        check("defghij\nklmnop".equals(text(ring.snapshot())));
        check("defghij\nklmnop".equals(text(ring.drain())) && ring.snapshot().length == 0);
        ring.add(bytes("0123456789012345678901234567890123456789"));
        check("4567890123456789".equals(text(ring.drain())));

        java.util.Random random = new java.util.Random(7);
        OutputRing fuzz = new OutputRing(5000);
        ByteArrayOutputStream all = new ByteArrayOutputStream();
        for (int i = 0; i < 500; i++) {
            byte[] chunk = new byte[random.nextInt(random.nextInt(20) == 0 ? 7000 : 300)];
            for (int j = 0; j < chunk.length; j++) chunk[j] = (byte) ('a' + random.nextInt(26));
            fuzz.add(chunk);
            all.write(chunk, 0, chunk.length);
            byte[] whole = all.toByteArray();
            byte[] tail = java.util.Arrays.copyOfRange(whole, Math.max(0, whole.length - 5000), whole.length);
            check(java.util.Arrays.equals(tail, fuzz.snapshot()));
        }

        for (String reply : new String[]{"\u001b[I", "\u001b[O", "\u001b[?1;2c", "\u001b[>0;276;0c", "\u001b[0n",
                "\u001b[24;80R", "\u001b[?2004;1$y", "\u001b]11;rgb:0d0d/1111/1717\u001b\\", "\u001bP1$r0m\u001b\\"}) {
            check(TerminalReplies.matches(reply));
        }
        for (String typed : new String[]{"a", "\r", "\u0003", "\u001b", "\u001b[A", "\u001bOR", "y\r",
                "\u001b[200~ls\u001b[201~", "\u001b[I\r", "ls\u001b[0n"}) {
            check(!TerminalReplies.matches(typed));
        }
        System.out.println("Terminal buffer and reply checks passed.");
    }
}
