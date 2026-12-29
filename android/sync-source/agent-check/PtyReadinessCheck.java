package io.github.shmelsiniy.netcatty.android;

import java.nio.charset.StandardCharsets;

public final class PtyReadinessCheck {
    private static void send(PtyReadiness state, String text) {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        for (byte b : bytes) state.output(new byte[]{b}, 1);
    }
    private static void check(boolean value) { if (!value) throw new AssertionError(); }
    public static void main(String[] args) {
        PtyReadiness state = new PtyReadiness();
        check(state.readyGeneration() == -1);
        send(state, "\u001b]133;B\u0007");
        check(state.readyGeneration() == -1);
        send(state, "\u001b]133;A\u0007user@host:$ \u001b]133;B\u0007");
        long token = state.readyGeneration();
        check(token >= 0);
        state.userInput();
        check(!state.consume(token));
        send(state, "\u001b]133;A\u0007$ \u001b]133;B\u001b\\");
        token = state.readyGeneration();
        check(token >= 0 && state.consume(token));
        check(!state.consume(token));
        send(state, "\u001b]133;A\u0007$ \u001b]133;B\u0007background output");
        check(state.readyGeneration() == -1);
        send(state, "\u001b]133;A\u0007$ \u001b]133;");
        state.userInput();
        send(state, "B\u0007");
        check(state.readyGeneration() == -1);
        send(state, "\u001b]133;A\u0007$ \u001b]133;B\u0007");
        check(state.readyGeneration() >= 0);
        send(state, "\u001b[?2004h\u001b[0m");
        check(state.readyGeneration() >= 0);
        send(state, "\u0007"); // bash rings for an unknown key such as a focus report
        check(state.readyGeneration() >= 0);
        send(state, "\u001b[K");
        check(state.readyGeneration() >= 0);
        send(state, "\u001b[2K");
        check(state.readyGeneration() == -1);
        send(state, "\u001b]133;A\u0007$ \u001b]133;B\u0007");
        send(state, "\u001b]133;Crash\u0007");
        check(state.readyGeneration() == -1);
        send(state, "\u001b]133;A\u0007\u001b]7;file://host/home\u0007$ \u001b]133;B\u0007");
        check(state.readyGeneration() >= 0);
        send(state, "\u001b]7;file://host/tmp\u0007");
        check(state.readyGeneration() == -1);
        String nonce = "0123456789abcdef0123456789abcdef";
        state.requireNonce(nonce);
        send(state, "\u001b]133;A\u0007$ \u001b]133;B\u0007");
        check(state.readyGeneration() == -1);
        send(state, "\u001b]133;A;nc=" + nonce + "\u0007$ \u001b]133;B;nc=" + nonce + "\u0007");
        check(state.readyGeneration() >= 0);
        state.userInput();
        send(state, "\u001b]133;A;nc=" + nonce + "\u0007\u001b]0;" + new String(new char[200]).replace('\0', 'x')
                + "\u0007$ \u001b]133;B;nc=" + nonce + "\u0007");
        check(state.readyGeneration() >= 0);
        send(state, "\u001b]133;C\u0007");
        check(state.isHardBusy() && state.readyGeneration() == -1);
        state.userInput();
        check(state.isHardBusy());
        send(state, "\u001b]133;D;0\u0007");
        check(state.isHardBusy());
        send(state, "\u001b]133;A;nc=" + nonce + "\u0007$ \u001b]133;B;nc=" + nonce + "\u0007");
        check(!state.isHardBusy() && state.readyGeneration() >= 0);
        PtyReadiness forged = new PtyReadiness();
        forged.requireNonce(nonce);
        send(forged, "\u001b]133;A\u0007$ \u001b]133;B\u0007");
        check(forged.readyGeneration() == -1);
        send(forged, "\u001b]133;A;nc=" + "ffffffffffffffffffffffffffffffff" + "\u0007$ \u001b]133;B;nc=" + "ffffffffffffffffffffffffffffffff" + "\u0007");
        check(forged.readyGeneration() == -1);
        send(forged, "\u001b]133;A;nc=" + nonce + "\u0007$ \u001b]133;B;nc=" + nonce + "\u0007");
        check(forged.readyGeneration() >= 0);
    }
}
