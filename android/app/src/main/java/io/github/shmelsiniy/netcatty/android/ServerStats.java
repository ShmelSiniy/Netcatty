package io.github.shmelsiniy.netcatty.android;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Locale;

final class ServerStats {
    String distro = "";
    Integer cpuPercent;
    Integer cores;
    Long memUsedKb;
    Long memTotalKb;
    Long diskUsedKb;
    Long diskTotalKb;
    Integer diskPercent;
    Double fdUsed;
    Double fdMax;
    Double rxSpeed;
    Double txSpeed;
    Long latencyMs;

    static ServerStats parse(String output, Long latencyMs) {
        ServerStats stats = new ServerStats();
        stats.latencyMs = latencyMs;
        double[] cpu = null;
        double[] cpuNext = null;
        double[] net = null;
        double[] netNext = null;
        Double uptime = null;
        Double uptimeNext = null;
        for (String line : output.split("\n")) {
            line = line.trim();
            if (line.startsWith("NETCATTY_OS=")) {
                String value = line.substring(12).trim();
                if (value.matches("[A-Za-z0-9._-]{1,40}")) stats.distro = value;
                continue;
            }
            String[] part = line.split("\\s+");
            try {
                if (part[0].equals("C") && part.length == 3) {
                    double[] sample = {Double.parseDouble(part[1]), Double.parseDouble(part[2])};
                    if (cpu == null) cpu = sample;
                    else cpuNext = sample;
                } else if (part[0].equals("N") && part.length == 3) {
                    double[] sample = {Double.parseDouble(part[1]), Double.parseDouble(part[2])};
                    if (net == null) net = sample;
                    else netNext = sample;
                } else if (part[0].equals("U") && part.length == 2) {
                    if (uptime == null) uptime = Double.parseDouble(part[1]);
                    else uptimeNext = Double.parseDouble(part[1]);
                } else if (part[0].equals("CORES") && part.length == 2) {
                    int value = Integer.parseInt(part[1]);
                    if (value > 0) stats.cores = value;
                } else if (part[0].equals("M") && part.length == 5) {
                    long total = Long.parseLong(part[1]);
                    long used = total - Long.parseLong(part[2]) - Long.parseLong(part[3]) - Long.parseLong(part[4]);
                    if (total > 0) {
                        stats.memTotalKb = total;
                        stats.memUsedKb = Math.max(0, used);
                    }
                } else if (part[0].equals("D") && part.length == 4) {
                    long total = Long.parseLong(part[1]);
                    long used = Long.parseLong(part[2]);
                    int percent = Integer.parseInt(part[3].replace("%", ""));
                    if (total > 0) {
                        stats.diskTotalKb = total;
                        stats.diskUsedKb = used;
                        stats.diskPercent = percent;
                    }
                } else if (part[0].equals("F") && part.length == 3) {
                    double used = Double.parseDouble(part[1]);
                    double max = Double.parseDouble(part[2]);
                    if (max > 0) {
                        stats.fdUsed = used;
                        stats.fdMax = max;
                    }
                }
            } catch (NumberFormatException ignored) {
                continue;
            }
        }
        if (cpu != null && cpuNext != null && cpuNext[0] > cpu[0]) {
            double busy = 1 - (cpuNext[1] - cpu[1]) / (cpuNext[0] - cpu[0]);
            stats.cpuPercent = (int) Math.max(0, Math.min(100, Math.round(100 * busy)));
        }
        if (net != null && netNext != null) {
            double seconds = uptime != null && uptimeNext != null && uptimeNext - uptime >= 0.5
                    ? uptimeNext - uptime : 1;
            stats.rxSpeed = Math.max(0, (netNext[0] - net[0]) / seconds);
            stats.txSpeed = Math.max(0, (netNext[1] - net[1]) / seconds);
        }
        return stats;
    }

    boolean isEmpty() {
        return cpuPercent == null && memTotalKb == null && diskTotalKb == null && fdMax == null && rxSpeed == null;
    }

    String cpuText() {
        String value = cpuPercent == null ? "--" : cpuPercent + "%";
        return cores == null ? value : value + " (" + cores + "C)";
    }

    String memoryText() {
        if (memUsedKb == null || memTotalKb == null) return "--";
        return String.format(Locale.ROOT, "%.1f/%.1fG", memUsedKb / 1048576.0, memTotalKb / 1048576.0);
    }

    String diskText() {
        if (diskUsedKb == null || diskTotalKb == null || diskPercent == null) return "--";
        return capacityRange(diskUsedKb / 1048576.0, diskTotalKb / 1048576.0) + " (" + diskPercent + "%)";
    }

    String fdText() {
        return formatFdCount(fdUsed) + "/" + formatFdCount(fdMax);
    }

    static String capacityRange(double usedGb, double totalGb) {
        int used = unit(usedGb);
        int total = unit(totalGb);
        String usedText = trimmed(usedGb / Math.pow(1024, used));
        String totalText = trimmed(totalGb / Math.pow(1024, total));
        String units = "GTP";
        return used == total ? usedText + "/" + totalText + units.charAt(total)
                : usedText + units.charAt(used) + "/" + totalText + units.charAt(total);
    }

    private static int unit(double gigabytes) {
        double value = Math.abs(gigabytes);
        int index = 0;
        while (value >= 1024 && index < 2) {
            value /= 1024;
            index++;
        }
        return index;
    }

    private static String trimmed(double value) {
        BigDecimal scaled = BigDecimal.valueOf(value).setScale(2, RoundingMode.HALF_UP);
        return scaled.signum() == 0 ? "0" : scaled.stripTrailingZeros().toPlainString();
    }

    static String formatFdCount(double value) {
        if (value >= 1e12) return "\u221e";
        if (value >= 1_000_000) return String.format(Locale.ROOT, "%.1fM", value / 1_000_000);
        if (value >= 10_000) return Math.round(value / 1000) + "K";
        if (value >= 1000) return String.format(Locale.ROOT, "%.1fK", value / 1000);
        return Long.toString(Math.round(value));
    }

    static String formatSpeed(Double bytesPerSecond) {
        if (bytesPerSecond == null) return "--";
        double value = bytesPerSecond;
        if (value < 1024) return Math.round(value) + "B/s";
        if (value < 1024 * 1024) return String.format(Locale.ROOT, "%.1fK/s", value / 1024);
        if (value < 1024 * 1024 * 1024) return String.format(Locale.ROOT, "%.1fM/s", value / (1024 * 1024));
        return String.format(Locale.ROOT, "%.1fG/s", value / (1024 * 1024 * 1024));
    }

    static String formatLatency(Long milliseconds) {
        return milliseconds == null ? "--ms" : milliseconds + "ms";
    }
}
