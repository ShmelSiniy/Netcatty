package io.github.shmelsiniy.netcatty.android;

final class ServerStatsCheck {
    public static void main(String[] args) {
        ServerStats stats = ServerStats.parse("NETCATTY_OS=ubuntu\n"
                + "C 1000 800\nN 1000 2000\nU 50.00\nC 1100 888\nN 88654 44291\nU 51.00\n"
                + "CORES 1\nM 943718 200000 100000 224288\nD 15372000 11157000 73%\n"
                + "F 1824 9223372036854775807\n", 82L);
        equal("ubuntu", stats.distro);
        equal("12% (1C)", stats.cpuText());
        equal("0.4/0.9G", stats.memoryText());
        equal("10.64/14.66G (73%)", stats.diskText());
        equal("1.8K/\u221e", stats.fdText());
        equal("85.6K/s", ServerStats.formatSpeed(stats.rxSpeed));
        equal("41.3K/s", ServerStats.formatSpeed(stats.txSpeed));
        equal("82ms", ServerStats.formatLatency(stats.latencyMs));
        equal("512", ServerStats.formatFdCount(512));
        equal("1.5K", ServerStats.formatFdCount(1500));
        equal("52K", ServerStats.formatFdCount(52000));
        equal("9.2M", ServerStats.formatFdCount(9_200_000));
        equal("136.37G/6.93T", ServerStats.capacityRange(136.37, 7096.47));
        equal("--ms", ServerStats.formatLatency(null));
        equal("--", ServerStats.formatSpeed(null));
        if (!ServerStats.parse("garbage\nC x y\n", null).isEmpty()) throw new AssertionError();
        System.out.println("Server stats checks passed");
    }

    private static void equal(String expected, String actual) {
        if (!expected.equals(actual)) throw new AssertionError(expected + " != " + actual);
    }
}
