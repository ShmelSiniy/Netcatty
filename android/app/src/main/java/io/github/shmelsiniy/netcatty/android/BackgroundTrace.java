package io.github.shmelsiniy.netcatty.android;

final class BackgroundTrace {
    static final long TICK_MS = 10000;
    static final long GAP_MS = 30000;
    private static final long NETWORK_SLACK_MS = 5000;
    private static final long[] networkChanges = new long[32];
    private static int networkCount;

    private long since = -1;
    private long left = -1;
    private long lost = -1;
    private long lastTick;
    private long pause;

    synchronized void enter(long now) {
        if (lost >= 0) return;
        since = now;
        left = -1;
        lastTick = now;
        pause = 0;
    }

    synchronized void tick(long now) {
        if (since < 0 || left >= 0 || lost >= 0) return;
        long gap = now - lastTick;
        lastTick = now;
        if (gap > GAP_MS) pause = Math.max(pause, gap);
    }

    synchronized void leave(long now) {
        if (since < 0 || left >= 0 || lost >= 0) return;
        tick(now);
        left = now;
    }

    synchronized void lost(long now) {
        if (since < 0 || lost >= 0) return;
        tick(now);
        lost = now;
    }

    synchronized long backgroundMillis() {
        if (since < 0 || lost < 0) return -1;
        return (left >= 0 ? Math.min(left, lost) : lost) - since;
    }

    synchronized long pauseMillis() {
        return pause;
    }

    synchronized boolean networkChanged() {
        return since >= 0 && lost >= 0 && changedBetween(since, lost + NETWORK_SLACK_MS);
    }

    static void recordNetworkChange(long now) {
        synchronized (networkChanges) {
            networkChanges[networkCount++ % networkChanges.length] = now;
        }
    }

    static boolean changedBetween(long from, long to) {
        synchronized (networkChanges) {
            for (int i = 0; i < Math.min(networkCount, networkChanges.length); i++) {
                if (networkChanges[i] >= from && networkChanges[i] <= to) return true;
            }
            return false;
        }
    }

    static String duration(long millis) {
        long seconds = Math.max(0, millis) / 1000;
        if (seconds < 60) return Tr.f("%d s", seconds);
        if (seconds < 3600) return Tr.f("%1$d min %2$d s", seconds / 60, seconds % 60);
        return Tr.f("%1$d h %2$d min", seconds / 3600, seconds % 3600 / 60);
    }
}
