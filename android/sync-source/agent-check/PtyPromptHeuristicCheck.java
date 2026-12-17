package io.github.shmelsiniy.netcatty.android;

import java.nio.charset.StandardCharsets;

public final class PtyPromptHeuristicCheck {
    private static void check(boolean value) { if (!value) throw new AssertionError(); }
    private static void send(PtyPromptHeuristic state, String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        for (byte b : bytes) state.output(new byte[] {b}, 1);
    }
    public static void main(String[] args) {
        PtyPromptHeuristic state = new PtyPromptHeuristic();
        state.setUser("root");
        send(state, "\u001b[?2004hroot@host:~# ");
        long token = state.readyGeneration();
        check(token >= 0);
        state.userInput();
        check(!state.consume(token));
        send(state, "\u001b[?2004l\r\n\u001b[?2004h> ");
        check(state.readyGeneration() == -1);
        send(state, "\u001b[?2004l\r\n\u001b[?2004h\u001b[32mroot@host:/srv# \u001b[0m");
        token = state.readyGeneration();
        check(token >= 0 && state.consume(token));
        send(state, "\u001b[?1049h\u001b[?2004hroot@host:~# ");
        check(state.readyGeneration() == -1);
        send(state, "\u001b[?1049l\u001b[?2004hother@host:~# ");
        check(state.readyGeneration() == -1);
        state.userInput();
        send(state, "\u001b[?2004hroot@host:~# password");
        check(state.readyGeneration() == -1);
        state.userInput();
        send(state, "\u001b[?2004hroot@host:~# ");
        send(state, "\u001b[K");
        check(state.readyGeneration() == -1);
        state.userInput();
        send(state, "\u001b[?2004h\rroot@host:~# ");
        check(state.readyGeneration() == -1);
        state.userInput();
        send(state, "\u001b]133;A\u0007\u001b]133;B\u0007");
        check(!state.sawSubmitCycle());
        send(state, "\u001b[?2004l\r\n\u001b[?2004hroot@host:~# ");
        check(state.sawSubmitCycle() && state.readyGeneration() >= 0);
        state.expectResize();
        send(state, "\u001b[0m");
        send(state, "\r\u001b[K\rroot@host:~# ");
        check(state.readyGeneration() >= 0);
        state.expectResize();
        state.expectResize();
        send(state, "\r\u001b[K\rroot@host:~# ");
        send(state, "\r\u001b[K\rroot@host:~# ");
        check(state.readyGeneration() >= 0);
        send(state, "\rroot@host:~# ");
        check(state.readyGeneration() == -1);
        send(state, "\u001b[?2002004l"); // unsupported control cannot start a cycle
        state.userInput();
        send(state, "\u001b[?2004l");
        state.userInput(); // Ctrl-C arrives after bracketed paste was disabled.
        send(state, "\r\n\u001b[?2004hroot@host:~# ");
        check(state.sawSubmitCycle() && state.readyGeneration() >= 0);
        send(state, "\u001b[?20");
        state.userInput();
        send(state, "04l");
        state.userInput();
        send(state, "\u001b[?2004hroot@host:~# ");
        check(state.sawSubmitCycle() && state.readyGeneration() >= 0);
        String disable = "\u001b[?2004l";
        for (int split = 1; split < disable.length(); split++) {
            PtyPromptHeuristic fragmented = new PtyPromptHeuristic();
            fragmented.setUser("root");
            send(fragmented, "\u001b[?2004hroot@host:~# ");
            send(fragmented, disable.substring(0, split));
            fragmented.userInput();
            send(fragmented, disable.substring(split));
            fragmented.userInput();
            send(fragmented, "\u001b[?2004hroot@host:~# ");
            check(fragmented.sawSubmitCycle() && fragmented.readyGeneration() >= 0);
        }
        System.out.println("Conservative Bash prompt checks passed.");
    }
}
