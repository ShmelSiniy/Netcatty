package io.github.shmelsiniy.netcatty.android;

final class BackgroundTraceCheck {
    public static void main(String[] args) {
        BackgroundTrace trace = new BackgroundTrace();
        trace.lost(5);
        truth(trace.backgroundMillis() == -1 && !trace.networkChanged());

        trace.enter(1000);
        for (long now = 11000; now <= 61000; now += 10000) trace.tick(now);
        trace.lost(131000);
        truth(trace.backgroundMillis() == 130000);
        truth(trace.pauseMillis() == 70000);
        truth(!trace.networkChanged());
        BackgroundTrace.recordNetworkChange(132000);
        truth(trace.networkChanged());

        BackgroundTrace steady = new BackgroundTrace();
        steady.enter(200000);
        steady.tick(210000);
        steady.leave(215000);
        steady.lost(225000);
        truth(steady.backgroundMillis() == 15000 && steady.pauseMillis() == 0 && !steady.networkChanged());

        equal("5 s", BackgroundTrace.duration(5999));
        equal("2 min 10 s", BackgroundTrace.duration(130000));
        equal("1 h 2 min", BackgroundTrace.duration(3725000));
        System.out.println("Background trace checks passed");
    }

    private static void truth(boolean value) {
        if (!value) throw new AssertionError();
    }

    private static void equal(String expected, String actual) {
        if (!expected.equals(actual)) throw new AssertionError(expected + " != " + actual);
    }
}
