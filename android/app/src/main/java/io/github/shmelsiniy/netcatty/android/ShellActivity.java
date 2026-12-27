package io.github.shmelsiniy.netcatty.android;

import java.nio.charset.StandardCharsets;

final class ShellActivity {
    static final long QUIET_MS = 400;
    private static final int TEXT = 0, ESC = 1, CSI = 2, OSC = 3, OSC_ESC = 4;
    private static final int LINE_LIMIT = 512;

    private final byte[] line = new byte[LINE_LIMIT];
    private int length;
    private boolean returned;
    private int parser = TEXT;
    private final StringBuilder sequence = new StringBuilder();
    private boolean busy;
    private boolean lineBreak;
    private boolean alternate;
    private boolean provisional;
    private boolean typed;
    private boolean pasting;
    private long lastOutput;

    synchronized boolean busy() {
        return busy;
    }

    synchronized boolean awaitingPrompt() {
        return busy && lineBreak && !alternate;
    }

    synchronized void connecting() {
        submit();
        lineBreak = true;
    }

    synchronized void submit() {
        busy = true;
        lineBreak = false;
        provisional = false;
        typed = false;
    }

    synchronized void input(byte[] bytes) {
        boolean submitted = false;
        for (int i = 0; i < bytes.length; i++) {
            if (bytes[i] == 27 && i + 5 < bytes.length && bytes[i + 1] == '[' && bytes[i + 2] == '2'
                    && bytes[i + 3] == '0' && bytes[i + 5] == '~') {
                pasting = bytes[i + 4] == '0';
                i += 5;
                continue;
            }
            if (!pasting && (bytes[i] == '\r' || bytes[i] == '\n')) submitted = true;
        }
        if (submitted) submit();
        else if (bytes.length > 0 && bytes[0] != 27 && bytes[0] != 3) typed = true;
    }

    synchronized void output(byte[] bytes, int count, long now) {
        lastOutput = now;
        boolean broke = false;
        boolean marker = false;
        for (int i = 0; i < count; i++) {
            int b = bytes[i] & 255;
            switch (parser) {
                case TEXT:
                    if (b == 27) parser = ESC;
                    else if (b == '\n') {
                        length = 0;
                        returned = false;
                        lineBreak = true;
                        broke = true;
                    } else if (b == '\r') returned = true;
                    else if (b == 8) {
                        if (length > 0) length--;
                    } else if (b >= 32 || b == '\t') append((byte) b);
                    break;
                case ESC:
                    sequence.setLength(0);
                    if (b == '[') parser = CSI;
                    else if (b == ']') parser = OSC;
                    else parser = TEXT;
                    break;
                case CSI:
                    if (b >= 0x40 && b <= 0x7e) {
                        control(sequence.toString(), (char) b);
                        parser = TEXT;
                    } else if (sequence.length() < 32) sequence.append((char) b);
                    break;
                case OSC:
                    if (b == 7) {
                        marker |= promptMarker();
                        parser = TEXT;
                    } else if (b == 27) parser = OSC_ESC;
                    else if (sequence.length() < 16) sequence.append((char) b);
                    break;
                default:
                    if (b == '\\') marker |= promptMarker();
                    parser = TEXT;
            }
        }
        if (marker) prompt();
        else if (provisional && !typed && broke && !looksLikePrompt()) {
            busy = true;
            provisional = false;
        }
    }

    private boolean promptMarker() {
        String value = sequence.toString();
        return value.equals("133;B") || value.startsWith("133;B;");
    }

    private void append(byte value) {
        if (returned) {
            length = 0;
            returned = false;
        }
        if (length == LINE_LIMIT) {
            System.arraycopy(line, LINE_LIMIT / 2, line, 0, LINE_LIMIT / 2);
            length = LINE_LIMIT / 2;
        }
        line[length++] = value;
    }

    private void control(String parameters, char command) {
        if (parameters.equals("?1049") || parameters.equals("?47") || parameters.equals("?1047")) {
            if (command == 'h') alternate = true;
            else if (command == 'l') {
                alternate = false;
                lineBreak = true;
                length = 0;
            }
            return;
        }
        if (command == 'H' || command == 'f' || command == 'J' || command == 'E' || command == 'F' || command == 'd'
                || command == 'G' && (parameters.isEmpty() || parameters.equals("1"))) {
            length = 0;
            returned = false;
        } else if (command == 'C') {
            append((byte) ' ');
        }
    }

    synchronized void prompt() {
        if (!busy || !lineBreak || alternate) return;
        busy = false;
        provisional = false;
    }

    synchronized long quietRemaining(long now) {
        return Math.max(0, QUIET_MS - (now - lastOutput));
    }

    synchronized void quiet(long now) {
        if (!busy || !lineBreak || alternate || parser != TEXT || now - lastOutput < QUIET_MS
                || !looksLikePrompt()) return;
        busy = false;
        provisional = true;
    }

    synchronized void closed() {
        busy = false;
        provisional = false;
    }

    private boolean looksLikePrompt() {
        String value = new String(line, 0, length, StandardCharsets.UTF_8);
        int end = value.length();
        while (end > 0 && Character.isWhitespace(value.charAt(end - 1))) end--;
        if (end == 0 || end > 200) return false;
        char last = value.charAt(end - 1);
        char before = end > 1 ? value.charAt(end - 2) : 0;
        if (last == '$' || last == '\u276f') return true;
        if (last == '#') return before != '#';
        if (last == '%') return !Character.isDigit(before);
        if (last == '>') return before != '-' && before != '=' && value.lastIndexOf('<', end - 1) < 0;
        return false;
    }
}
