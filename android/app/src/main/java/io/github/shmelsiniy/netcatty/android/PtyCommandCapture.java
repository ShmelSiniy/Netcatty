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

    /**
     * Builds the single-line terminal script for one agent command. A bash-only, idempotent prefix tags the
     * current shell's PS1 with OSC 133 markers carrying the session nonce (literal backslash-e / backslash-a,
     * interpreted by bash's prompt expansion), so later commands in this shell are verified automatically.
     * {@code plain} is for a prompt not known to be Bash's: ash needs {@code command eval} to survive a syntax
     * error, while zsh, which has bracketed paste, would look for an external program of that name.
     */
    static String agentScript(String marker, String nonce, String command, boolean plain) {
        if (!marker.matches("[a-f0-9]{32}") || !nonce.matches("[a-f0-9]{32}")) throw new IllegalArgumentException("Invalid marker");
        String encodedCommand = java.util.Base64.getEncoder().encodeToString(command.getBytes(StandardCharsets.UTF_8));
        String variable = "__nc_" + marker;
        String bootstrap = "if [ -n \"${BASH_VERSION-}\" ]; then case \"$PS1\" in *'nc=" + nonce + "'*) ;; "
                + "*) PS1='\\[\\e]133;A;nc=" + nonce + "\\a\\]'\"$PS1\"'\\[\\e]133;B;nc=" + nonce + "\\a\\]';; esac; fi; ";
        return " " + bootstrap + "printf '\\n%s%s\\n' '__NC_" + marker + "' '_S'; "
                + "if " + variable + "=$(printf %s '" + encodedCommand + "' | command base64 -d && printf .); then "
                + (plain ? "command " : "") + "eval \"${" + variable + "%.}\"; else printf '%s\\n' 'Cannot decode command'; false; fi; "
                + "printf '\\n%s%s%s\\n' '__NC_" + marker + "' '_E:' \"$?\"; unset " + variable + "\r";
    }

    /**
     * The script for a prompt that is not known to be Bash's: BusyBox ash may limit a line to 512 characters and
     * lack base64, so the command is quoted directly. Null when it has control characters and must be encoded.
     * {@code command eval} keeps a syntax error from discarding the rest of the line, end marker included.
     */
    static String shortScript(String marker, String command) {
        if (!marker.matches("[a-f0-9]{32}")) throw new IllegalArgumentException("Invalid marker");
        for (int i = 0; i < command.length(); i++) if (Character.isISOControl(command.charAt(i))) return null;
        return " printf '\\n%s%s\\n' '__NC_" + marker + "' '_S'; command eval '" + command.replace("'", "'\\''")
                + "'; printf '\\n%s%s%s\\n' '__NC_" + marker + "' '_E:' \"$?\"\r";
    }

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
    synchronized boolean isStarted() { return started; }
    synchronized String partial() {
        if (!started) return "";
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] done = captured.toByteArray();
        output.write(done, 0, done.length);
        byte[] rest = pending.toByteArray();
        output.write(rest, 0, Math.min(rest.length, Math.max(0, OUTPUT_LIMIT - done.length)));
        return new String(output.toByteArray(), StandardCharsets.UTF_8) + (truncated ? "\n[Output truncated]" : "");
    }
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
