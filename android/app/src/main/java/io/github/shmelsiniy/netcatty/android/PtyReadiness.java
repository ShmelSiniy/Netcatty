package io.github.shmelsiniy.netcatty.android;

/** Tracks explicit OSC 133 shell prompt boundaries; unknown state is never ready. */
final class PtyReadiness {
    private static final int TEXT = 0;
    private static final int ESCAPE = 1;
    private static final int OSC = 2;
    private static final int OSC_ESCAPE = 3;
    private static final int CSI = 4;
    private static final int OSC_DISCARD = 5;
    private static final int OSC_DISCARD_ESCAPE = 6;
    private int parser = TEXT;
    private final StringBuilder osc = new StringBuilder();
    private final StringBuilder csi = new StringBuilder();
    private boolean promptStarted;
    private boolean ready;
    private boolean hardBusy;
    private long busyGeneration;
    private long generation;
    private String requiredNonce;

    synchronized void requireNonce(String nonce) {
        if (nonce != null && !nonce.matches("[a-f0-9]{32}")) throw new IllegalArgumentException("Invalid nonce");
        requiredNonce = nonce;
        userInput();
    }

    synchronized void userInput() {
        ready = false;
        promptStarted = false;
        parser = TEXT;
        osc.setLength(0);
        csi.setLength(0);
        generation++;
    }

    synchronized void output(byte[] bytes, int length) {
        for (int i = 0; i < length; i++) {
            int b = bytes[i] & 0xff;
            switch (parser) {
                case TEXT:
                    if (b == 27) parser = ESCAPE;
                    else if (ready && b != 7) invalidate(); // BEL prints nothing
                    break;
                case ESCAPE:
                    if (b == ']') { osc.setLength(0); parser = OSC; }
                    else if (b == '[') { csi.setLength(0); parser = CSI; }
                    else { if (ready) invalidate(); parser = TEXT; }
                    break;
                case CSI:
                    if (b >= 0x40 && b <= 0x7e) {
                        String sequence = csi.toString() + (char) b;
                        // Bash in a POSIX locale erases to the end of the line after its prompt.
                        if (ready && !sequence.matches("[0-9;:]*m|\\?2004[hl]|0?K")) invalidate();
                        parser = TEXT;
                    } else if (b >= 0x20 && b <= 0x3f && csi.length() < 32) csi.append((char) b);
                    else { invalidate(); parser = TEXT; }
                    break;
                case OSC:
                    if (b == 7) finishOsc();
                    else if (b == 27) parser = OSC_ESCAPE;
                    else if (osc.length() < 128) osc.append((char) b);
                    else {
                        if (ready || osc.toString().startsWith("133;")) invalidate();
                        parser = OSC_DISCARD;
                    }
                    break;
                case OSC_DISCARD:
                    if (b == 7) parser = TEXT;
                    else if (b == 27) parser = OSC_DISCARD_ESCAPE;
                    break;
                case OSC_DISCARD_ESCAPE:
                    if (b == '\\') parser = TEXT;
                    else parser = OSC_DISCARD;
                    break;
                case OSC_ESCAPE:
                    if (b == '\\') finishOsc();
                    else { invalidate(); parser = TEXT; }
                    break;
                default:
                    invalidate();
                    parser = TEXT;
            }
        }
    }

    private void finishOsc() {
        String marker = osc.toString();
        boolean start = requiredNonce == null ? marker.equals("133;A") || marker.startsWith("133;A;")
                : marker.equals("133;A;nc=" + requiredNonce);
        boolean end = requiredNonce == null ? marker.equals("133;B") || marker.startsWith("133;B;")
                : marker.equals("133;B;nc=" + requiredNonce);
        if (start) {
            ready = false;
            promptStarted = true;
            generation++;
        } else if (end) {
            ready = promptStarted;
            if (ready) hardBusy = false;
            promptStarted = false;
            generation++;
        } else if (marker.equals("133;A") || marker.startsWith("133;A;")
                || marker.equals("133;B") || marker.startsWith("133;B;")
                || marker.equals("133;C") || marker.startsWith("133;C;")
                || marker.equals("133;D") || marker.startsWith("133;D;")) {
            if (marker.equals("133;C") || marker.startsWith("133;C;")
                    || marker.equals("133;D") || marker.startsWith("133;D;")) { hardBusy = true; busyGeneration++; }
            // An untagged prompt end never grants readiness, but it ends the busy state so the
            // user-approved prompt heuristic keeps working with ordinary OSC 133 shell integrations.
            else if (requiredNonce != null && (marker.equals("133;B") || marker.startsWith("133;B;"))) hardBusy = false;
            invalidate();
        } else if (ready) {
            // A title or cwd update between prompt start and end does not close the prompt.
            // Output after the end remains ambiguous and must invalidate readiness.
            invalidate();
        }
        parser = TEXT;
    }

    private void invalidate() {
        ready = false;
        promptStarted = false;
        generation++;
    }

    synchronized long readyGeneration() {
        return ready && parser == TEXT ? generation : -1;
    }

    synchronized boolean isHardBusy() { return hardBusy; }
    synchronized long busyGeneration() { return busyGeneration; }

    synchronized boolean consume(long expectedGeneration) {
        if (expectedGeneration < 0 || !ready || parser != TEXT || generation != expectedGeneration) return false;
        invalidate();
        return true;
    }
}
