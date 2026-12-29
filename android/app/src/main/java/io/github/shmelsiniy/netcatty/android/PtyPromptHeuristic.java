package io.github.shmelsiniy.netcatty.android;

/**
 * Conservative, best-effort prompt detection for explicitly approved commands: a Bash prompt between bracketed-paste
 * toggles, or, while bracketed paste is off (BusyBox ash, older Bash), a bare prompt on a fresh line or screen.
 */
final class PtyPromptHeuristic {
    private static final int TEXT = 0, ESC = 1, CSI = 2, OTHER = 3, OTHER_ESC = 4;
    private final StringBuilder line = new StringBuilder();
    private final StringBuilder sequence = new StringBuilder();
    private int parser = TEXT;
    private boolean bracketedPaste, alternateScreen, invalidLine;
    private boolean sawPasteDisabled, sawSubmitCycle;
    private boolean sawNewline, invalidPlainLine; // the plain path's own view of the current line
    private int pasteMode; // 0 unknown, 1 enabled, 2 disabled
    private boolean resizing;
    private boolean redrawStarted;
    private int resizeTickets;
    private long resizeDeadline;
    private long generation;
    private String expectedUser = "";

    void setUser(String user) {
        expectedUser = user == null ? "" : user;
        userInput();
    }

    void userInput() {
        line.setLength(0);
        invalidLine = true;
        bracketedPaste = false;
        sawPasteDisabled = pasteMode == 2;
        sawSubmitCycle = false;
        sawNewline = false;
        resizing = false;
        redrawStarted = false;
        resizeTickets = 0;
        // A terminal control sequence may be split across SSH reads while a key arrives.
        // Preserve ESC/CSI framing so a pending ?2004l is not lost.
        if (parser != CSI && parser != ESC) parser = TEXT;
        generation++;
    }

    void output(byte[] bytes, int length) {
        for (int i = 0; i < length; i++) {
            int b = bytes[i] & 255;
            generation++;
            switch (parser) {
                case TEXT:
                    if (b == 27) parser = ESC;
                    else if (b == '\r' || b == '\n') {
                        line.setLength(0);
                        if (resizing && b == '\r') redrawStarted = true;
                        invalidLine = !(resizing && b == '\r');
                        if (b == '\n') {
                            resizing = false;
                            sawNewline = true;
                            invalidPlainLine = false;
                        }
                    }
                    else if (b >= 32 && b <= 126 && line.length() < 512) line.append((char) b);
                    else if (b != 7) invalidate(); // BEL prints nothing
                    break;
                case ESC:
                    if (b == '[') { sequence.setLength(0); parser = CSI; }
                    else if (b == ']') parser = OTHER;
                    else { invalidate(); parser = TEXT; }
                    break;
                case CSI:
                    if (b >= 0x40 && b <= 0x7e) {
                        String control = sequence.toString() + (char) b;
                        // Colours, key modes, cursor visibility, the title stack and ash's position query move nothing.
                        if (!control.matches(">?[0-9;:]*m|6n|\\?25[hl]|2[23](;[0-9]+)*t")) invalidPlainLine = true;
                        if ("?2004h".equals(control) && !bracketedPaste) {
                            if (sawPasteDisabled) sawSubmitCycle = true;
                            pasteMode = 1;
                            bracketedPaste = true;
                            line.setLength(0);
                            invalidLine = false;
                        } else if ("?2004l".equals(control)) { bracketedPaste = false; pasteMode = 2; sawPasteDisabled = true; resizing = false; }
                        else if ("?1049h".equals(control) || "?47h".equals(control) || "?1047h".equals(control)) alternateScreen = true;
                        else if ("?1049l".equals(control) || "?47l".equals(control) || "?1047l".equals(control)) {
                            // The restored screen can get the prompt with no newline (BusyBox less, vi).
                            if (alternateScreen) {
                                line.setLength(0);
                                sawNewline = true;
                                invalidPlainLine = false;
                            }
                            alternateScreen = false;
                            bracketedPaste = false;
                        }
                        else if (!(resizing && ("K".equals(control) || "A".equals(control)))
                                && !control.matches("[0-9;:]*m")) invalidLine = true;
                        parser = TEXT;
                    } else if (b >= 0x20 && b <= 0x3f && sequence.length() < 32) sequence.append((char) b);
                    else { invalidate(); parser = TEXT; }
                    break;
                case OTHER:
                    if (b == 7) parser = TEXT;
                    else if (b == 27) parser = OTHER_ESC;
                    break;
                case OTHER_ESC:
                    if (b == '\\') parser = TEXT;
                    else { invalidate(); parser = TEXT; }
                    break;
                default:
                    invalidate();
                    parser = TEXT;
            }
        }
        if (resizing && redrawStarted && bracketedReady()) {
            if (resizeTickets > 0) resizeTickets--;
            resizing = resizeTickets > 0 && System.nanoTime() < resizeDeadline;
            redrawStarted = false;
        }
    }

    private void invalidate() {
        invalidLine = true;
        invalidPlainLine = true;
    }

    void expectResize() {
        if (resizing || bracketedReady()) {
            resizing = true;
            resizeTickets = Math.min(16, resizeTickets + 1);
            resizeDeadline = System.nanoTime() + 2_000_000_000L;
        }
    }

    long readyGeneration() {
        if (resizing && System.nanoTime() >= resizeDeadline) { resizing = false; resizeTickets = 0; redrawStarted = false; }
        return bracketedReady() || plainReady() ? generation : -1;
    }

    private boolean bracketedReady() {
        if (parser != TEXT || alternateScreen || !bracketedPaste || invalidLine) return false;
        if (expectedUser.isEmpty()) return false;
        String expression = java.util.regex.Pattern.quote(expectedUser)
                + "@[A-Za-z0-9_.-]+:(?:~(?:/[^\\r\\n]*)?|/[^\\r\\n]*)[$#] ";
        return line.toString().matches(expression);
    }

    /** The prompt must begin a line printed since the last input and have nothing typed after it. */
    private boolean plainReady() {
        if (parser != TEXT || alternateScreen || bracketedPaste || !sawNewline || invalidPlainLine) return false;
        if (expectedUser.isEmpty()) return false;
        String expression = "(?:" + java.util.regex.Pattern.quote(expectedUser)
                + "@[A-Za-z0-9_.-]+:)?[~/][^\\s#$]* ?[$#] ";
        return line.toString().matches(expression);
    }

    /** True when a ready prompt is not between bracketed-paste toggles, so the shell may not be Bash. */
    boolean plain() { return !bracketedPaste; }

    boolean consume(long expected) {
        if (expected < 0 || readyGeneration() != expected) return false;
        userInput();
        return true;
    }

    boolean sawSubmitCycle() { return sawSubmitCycle || plainReady(); }
}
