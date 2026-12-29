package io.github.shmelsiniy.netcatty.android;

class SftpGate {
    private boolean cancelled;
    private boolean committed;
    private boolean claimed;

    synchronized boolean cancel() {
        if (committed) return false;
        cancelled = true;
        return true;
    }

    synchronized boolean commit() {
        if (cancelled) return false;
        committed = true;
        return true;
    }

    synchronized boolean claim() {
        if (claimed) return false;
        claimed = true;
        return true;
    }

    synchronized boolean cancelled() {
        return cancelled;
    }

    synchronized boolean committed() {
        return committed;
    }
}
