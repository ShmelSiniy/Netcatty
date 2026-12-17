package io.github.shmelsiniy.netcatty.android;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

/** Correlates PTY output with a single command using unpredictable line markers. */
final class PtyCommandCapture {
    private static final int OUTPUT_LIMIT = 32768;
    private static final int LINE_LIMIT = 8192;
    private final String start;
    private final String end;
    private final ByteArrayOutputStream pending = new ByteArrayOutputStream();
    private final ByteArrayOutputStream captured = new ByteArrayOutputStream();
    private boolean started;
    private boolean lineOverflow;
    private boolean finished;
    private boolean truncated;
    private int exitCode;

    PtyCommandCapture(String marker) {
        if (marker == null || !marker.matches("[a-f0-9]{32}")) throw new IllegalArgumentException("Invalid marker");
        start = "__NC_" + marker + "_S";
        end = "__NC_" + marker + "_E:";
    }

    synchronized void accept(byte[] bytes, int length) {
        if (finished) return;
        for (int i = 0; i < length && !finished; i++) {
            pending.write(bytes[i]);
            if (bytes[i] == '\n') {
                flushLine(true);
                lineOverflow = false;
            } else if (pending.size() >= LINE_LIMIT) {
                flushLine(false);
                lineOverflow = true;
            }
        }
    }

    private void flushLine(boolean completeLine) {
        byte[] line = pending.toByteArray();
        pending.reset();
        String value = new String(line, StandardCharsets.UTF_8);
        if (completeLine) {
            value = value.substring(0, value.length() - 1);
            if (value.endsWith("\r")) value = value.substring(0, value.length() - 1);
        }
        boolean markerLine = completeLine && !lineOverflow;
        if (!started) {
            if (markerLine && value.equals(start)) started = true;
            return;
        }
        if (markerLine && value.startsWith(end)) {
            String status = value.substring(end.length());
            if (status.matches("[0-9]{1,3}")) {
                int parsed = Integer.parseInt(status);
                if (parsed <= 255) {
                    exitCode = parsed;
                    finished = true;
                    notifyAll();
                    return;
                }
            }
        }
        int room = OUTPUT_LIMIT - captured.size();
        if (room > 0) captured.write(line, 0, Math.min(room, line.length));
        if (room < line.length) truncated = true;
    }

    synchronized boolean isFinished() { return finished; }
    synchronized String result() {
        if (!finished) throw new IllegalStateException("Command has not completed");
        byte[] output = captured.toByteArray();
        int length = output.length;
        // The wrapper prints one newline solely to place its end marker on a new line.
        if (!truncated && length > 0 && output[length - 1] == '\n') {
            length--;
            if (length > 0 && output[length - 1] == '\r') length--;
        }
        return "Exit status: " + exitCode + "\nOutput:\n" + new String(output, 0, length, StandardCharsets.UTF_8)
                + (truncated ? "\n[Output truncated]" : "");
    }
}
