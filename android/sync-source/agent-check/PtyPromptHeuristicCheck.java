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
        plainPrompts();
        System.out.println("Conservative prompt checks passed.");
    }

    private static boolean ready(String output) {
        PtyPromptHeuristic state = new PtyPromptHeuristic();
        state.setUser("root");
        send(state, output);
        return state.readyGeneration() >= 0;
    }

    // Byte sequences from BusyBox 1.36 ash and Bash 5.2 on a real PTY.
    private static void plainPrompts() {
        check(ready("\r\n\r\nBusyBox v1.36.1 built-in shell (ash)\r\n\r\n/tmp/build # \u001b[6n"));
        check(ready("\r\n~ $ "));
        check(ready("\r\n/ #\u001b[6n") == false && ready("\r\n/ # \u001b[6n"));
        check(ready("\r\nroot@OpenWrt:/etc# "));
        check(ready("\r\n\u001b[01;32m/opt\u001b[m # \u0007\u001b[6n"));
        for (String other : new String[] {
                "/tmp # ", "\r\n> ", "\r\n>>> ", "\r\nmysql> ", "\r\n# ", "\r\n$ ", "\r\nPassword: ", "\r\n/root# password",
                "\r\n~ # echo # ", "\r\n~ # ls", "\r\n~ #  ", "\r\nother@host:~# ", "\r\nsee /tmp # ",
                "\r\n~ # \u001b[K", "\r\n~ # \u001b[2D", "\r\n\u001b(B~ # ", "\r\n~ # \t",
                "\u001b[?1049h\r\n~ # ", "\u001b[?2004h\r\n~ # ", "\r\n\u001b[2J\r~ # "}) {
            check(!ready(other));
        }
        PtyPromptHeuristic state = new PtyPromptHeuristic();
        state.setUser("root");
        send(state, "\r\n/x # \u001b[6n");
        long token = state.readyGeneration();
        check(token >= 0 && state.sawSubmitCycle() && state.plain() && state.consume(token));
        check(state.readyGeneration() == -1 && !state.sawSubmitCycle());
        // Typed text and its redraw are not a new line.
        send(state, "l");
        check(state.readyGeneration() == -1);
        state.userInput();
        send(state, "\r/x # ");
        check(state.readyGeneration() == -1);
        send(state, "\r\n/x # \u001b[6n");
        // A resize redraws the prompt and then prints it again on a new line.
        state.expectResize();
        send(state, "\r/x # \u001b[J");
        check(state.readyGeneration() == -1);
        send(state, "\r\n/x # \u001b[6n");
        check(state.readyGeneration() >= 0 && state.sawSubmitCycle());
        // Leaving BusyBox less with q: the prompt follows the restored screen directly.
        state.userInput();
        send(state, "\u001b[?1049h\u001b[22;0;0t\u001b[?1h\u001b=\r1\r\n2\r\n:\u001b[K");
        state.userInput();
        send(state, "\r\u001b[K\u001b[?1l\u001b>\u001b[?1049l\u001b[23;0;0t~ # \u001b[6n");
        check(state.readyGeneration() >= 0 && state.sawSubmitCycle());
        // Leaving Vim from ash.
        state.userInput();
        send(state, "\u001b[?1049h\u001b[1;1H~");
        state.userInput();
        send(state, "\u001b[?2004l\u001b[?1l\u001b>\u001b[?1049l\u001b[23;0;0t\u001b[?25h\u001b[>4;m/x # \u001b[6n");
        check(state.readyGeneration() >= 0 && state.sawSubmitCycle());
        // Leaving mc with F10.
        state.userInput();
        send(state, "\u001b[1;1H\u001b[K\n\u001b[K\u001b[1;80H\u001b[?2004l\u001b[?1006l\u001b[?1002l\u001b[?1001r"
                + "\u001b[?1l\u001b>\u001b[24;1H\u001b(B\u001b[m\u001b[39;49m\r\u001b[K\r\u001b[?1049l\u001b[23;0;0t"
                + "\u001b[39;49m\r\n/x # \u001b[6n");
        check(state.readyGeneration() >= 0 && state.sawSubmitCycle());
    }
}
