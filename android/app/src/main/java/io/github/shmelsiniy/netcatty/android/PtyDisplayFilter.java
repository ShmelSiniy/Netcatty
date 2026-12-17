package io.github.shmelsiniy.netcatty.android;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

/**
 * Hides the agent wrapper from the terminal display. Everything the shell prints from the moment the wrapper is
 * written until this job's start marker line (readline's echo of the wrapper, including its width-dependent
 * wraps, CR redraws and bracketed-paste toggles) is held and discarded; the command text is then displayed as if
 * it had been typed at the prompt. The end marker line, and the single blank line the wrapper prints before it,
 * are hidden. Fails open: {@link #flushPending()} / {@link #drain()} release whatever is held.
 */
final class PtyDisplayFilter {
    private static final int HOLD_LIMIT = 16384;
    private final byte[] start, end, replacement;
    private final byte[] pending;
    private final boolean[] lineStarts;
    private final ByteArrayOutputStream held = new ByteArrayOutputStream();
    private int count;
    private boolean holding = true, finished, nextLineStart = true;
    private byte[] blank; // a complete blank line withheld in case it is the wrapper's own newline

    PtyDisplayFilter(String script, String marker, String command) {
        start = ("__NC_" + marker + "_S").getBytes(StandardCharsets.US_ASCII);
        end = ("__NC_" + marker + "_E:").getBytes(StandardCharsets.US_ASCII);
        pending = new byte[end.length + 6];
        lineStarts = new boolean[pending.length];
        StringBuilder safe = new StringBuilder();
        for (int i = 0; i < command.length(); i++) {
            char c = command.charAt(i);
            if (c == '\n') safe.append("\r\n");
            else if (Character.isISOControl(c)) safe.append(String.format(java.util.Locale.ROOT, "\\u%04x", (int) c));
            else safe.append(c);
        }
        safe.append("\r\n");
        replacement = safe.toString().getBytes(StandardCharsets.UTF_8);
    }

    synchronized byte[] accept(byte[] bytes, int length) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(length);
        for (int i = 0; i < length; i++) {
            byte b = bytes[i];
            if (finished) { out.write(b); continue; }
            if (holding) {
                held.write(b);
                if (b == '\n' && heldEndsWithStartLine()) {
                    holding = false;
                    held.reset();
                    out.write(replacement, 0, replacement.length);
                    nextLineStart = true;
                } else if (held.size() > HOLD_LIMIT) {
                    byte[] all = held.toByteArray();
                    held.reset();
                    holding = false;
                    finished = true;
                    out.write(all, 0, all.length);
                }
                continue;
            }
            lineStarts[count] = nextLineStart;
            pending[count++] = b;
            nextLineStart = b == '\n';
            resolve(out);
        }
        return out.toByteArray();
    }

    /** True when the held bytes end with "\n" + start marker + optional CR + "\n". */
    private boolean heldEndsWithStartLine() {
        byte[] h = held.toByteArray();
        int n = h.length - 1; // index of the final '\n'
        if (n > 0 && h[n - 1] == '\r') n--;
        int from = n - start.length;
        if (from < 1 || h[from - 1] != '\n') return false;
        for (int i = 0; i < start.length; i++) if (h[from + i] != start[i]) return false;
        return true;
    }

    private void releaseBlank(ByteArrayOutputStream out) {
        if (blank != null) { out.write(blank, 0, blank.length); blank = null; }
    }

    private void resolve(ByteArrayOutputStream out) {
        while (count > 0) {
            int endState = 0;
            if (lineStarts[0]) {
                int blankState = blankState();
                if (blankState == 2) {
                    releaseBlank(out);
                    blank = java.util.Arrays.copyOf(pending, count);
                    count = 0;
                    return;
                }
                if (blankState == 1) return;
                endState = endState();
                if (endState == 2) { count = 0; blank = null; finished = true; return; }
                if (endState == 1) return;
                releaseBlank(out);
            }
            out.write(pending[0]);
            System.arraycopy(pending, 1, pending, 0, --count);
            System.arraycopy(lineStarts, 1, lineStarts, 0, count);
        }
    }

    // 0: not blank; 1: "\r" so far; 2: complete blank line.
    private int blankState() {
        if (pending[0] == '\n') return count == 1 ? 2 : 0;
        if (pending[0] != '\r') return 0;
        if (count == 1) return 1;
        return pending[1] == '\n' && count == 2 ? 2 : 0;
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

    /** Fail open: release everything held (the wrapper echo if the start marker never arrived). */
    synchronized byte[] flushPending() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        if (holding) {
            byte[] all = held.toByteArray();
            held.reset();
            out.write(all, 0, all.length);
            holding = false;
            finished = true;
        } else {
            releaseBlank(out);
            out.write(pending, 0, count);
            count = 0;
        }
        return out.toByteArray();
    }

    synchronized boolean isFinished() { return finished; }
    synchronized boolean hasPending() { return holding ? held.size() > 0 : (count > 0 || blank != null); }
    /** True while the wrapper echo is being held; the caller uses a longer fail-open delay. */
    synchronized boolean hasEchoPrefix() { return holding && held.size() > 0; }
}
