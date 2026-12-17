package io.github.shmelsiniy.netcatty.android;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

/** Removes only this job's exact echoed wrapper and marker frames from terminal display. */
final class PtyDisplayFilter {
    private final byte[] echo, start, end, replacement;
    private final byte[] pending;
    private final boolean[] lineStarts;
    private int count;
    private boolean echoPossible = true, startPossible = true, finished, nextLineStart = true;

    PtyDisplayFilter(String script, String marker, String command) {
        echo = script.substring(0, script.length() - 1).getBytes(StandardCharsets.UTF_8);
        start = ("__NC_" + marker + "_S").getBytes(StandardCharsets.US_ASCII);
        end = ("__NC_" + marker + "_E:").getBytes(StandardCharsets.US_ASCII);
        pending = new byte[Math.max(echo.length, end.length + 6) + 1];
        lineStarts = new boolean[pending.length];
        StringBuilder safe = new StringBuilder();
        for (int i = 0; i < command.length(); i++) {
            char c = command.charAt(i);
            if (c == '\n') safe.append("\r\n");
            else if (Character.isISOControl(c)) safe.append(String.format(java.util.Locale.ROOT, "\\u%04x", (int) c));
            else safe.append(c);
        }
        replacement = safe.toString().getBytes(StandardCharsets.UTF_8);
    }

    synchronized byte[] accept(byte[] bytes, int length) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(length);
        for (int i = 0; i < length; i++) {
            if (finished) { out.write(bytes[i]); continue; }
            lineStarts[count] = nextLineStart;
            pending[count++] = bytes[i];
            nextLineStart = bytes[i] == '\n';
            resolve(out);
        }
        return out.toByteArray();
    }

    private void resolve(ByteArrayOutputStream out) {
        while (count > 0) {
            if (echoPossible && equalsPattern(echo)) {
                out.write(replacement, 0, replacement.length);
                count = 0;
                echoPossible = false;
                return;
            }
            int startState = startPossible && lineStarts[0] ? startState() : 0;
            if (startState == 2) {
                count = 0;
                startPossible = false;
                echoPossible = false;
                return;
            }
            int endState = lineStarts[0] ? endState() : 0;
            if (endState == 2) { count = 0; finished = true; return; }
            if ((echoPossible && isPrefix(echo)) || startState == 1 || endState == 1) return;
            out.write(pending[0]);
            System.arraycopy(pending, 1, pending, 0, --count);
            System.arraycopy(lineStarts, 1, lineStarts, 0, count);
        }
    }

    private boolean isPrefix(byte[] pattern) {
        if (count > pattern.length) return false;
        for (int i = 0; i < count; i++) if (pending[i] != pattern[i]) return false;
        return true;
    }

    private boolean equalsPattern(byte[] pattern) { return count == pattern.length && isPrefix(pattern); }

    private int startState() {
        int prefix = Math.min(count, start.length);
        for (int i = 0; i < prefix; i++) if (pending[i] != start[i]) return 0;
        if (count <= start.length) return 1;
        int index = start.length;
        if (pending[index] == '\r') { index++; if (index == count) return 1; }
        return pending[index++] == '\n' && index == count ? 2 : 0;
    }

    // 0: mismatch; 1: incomplete; 2: complete status line.
    private int endState() {
        int prefix = Math.min(count, end.length);
        for (int i = 0; i < prefix; i++) if (pending[i] != end[i]) return 0;
        if (count <= end.length) return 1;
        int index = end.length, digits = 0;
        while (index < count && pending[index] >= '0' && pending[index] <= '9' && digits < 3) { index++; digits++; }
        if (digits == 0) return 0;
        if (index == count) return 1;
        if (pending[index] == '\r') { index++; if (index == count) return 1; }
        if (pending[index++] != '\n' || index != count) return 0;
        int status = 0;
        for (int i = end.length; i < end.length + digits; i++) status = status * 10 + pending[i] - '0';
        return status <= 255 ? 2 : 0;
    }

    synchronized byte[] drain() {
        byte[] result = flushPending();
        finished = true;
        return result;
    }

    /** Fail open when the peer pauses in the middle of a possible prefix. */
    synchronized byte[] flushPending() {
        byte[] result = java.util.Arrays.copyOf(pending, count);
        count = 0;
        return result;
    }

    synchronized boolean isFinished() { return finished; }
    synchronized boolean hasPending() { return count > 0; }
    synchronized boolean hasEchoPrefix() { return echoPossible && count > 0 && isPrefix(echo); }
}
