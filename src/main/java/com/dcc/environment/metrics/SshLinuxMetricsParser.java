package com.dcc.environment.metrics;

import com.dcc.system.dto.DiskMetricsDto;
import com.dcc.system.dto.HostInfoDto;
import com.dcc.system.dto.SystemMetricsSnapshot;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Parses standard Linux /proc and POSIX utility output collected over SSH into DCC DTOs.
 */
@Component
public class SshLinuxMetricsParser {

    public static final double DEFAULT_SAMPLE_WINDOW_SECONDS = 0.25;

    public static final String HOST_INFO_COMMAND =
            "echo '===HOSTNAME==='; hostname 2>/dev/null || uname -n; " +
            "echo '===OS_RELEASE==='; cat /etc/os-release 2>/dev/null || true; " +
            "echo '===ARCH==='; uname -m 2>/dev/null || true; " +
            "echo '===CPUINFO==='; cat /proc/cpuinfo 2>/dev/null || true; " +
            "echo '===NPROC==='; nproc 2>/dev/null || true; " +
            "echo '===UPTIME==='; cat /proc/uptime 2>/dev/null || true";

    public static final String METRICS_COMMAND =
            "echo '===STAT1==='; head -n 1 /proc/stat 2>/dev/null || true; " +
            "echo '===NET1==='; cat /proc/net/dev 2>/dev/null || true; " +
            "sleep 0.25; " +
            "echo '===STAT2==='; head -n 1 /proc/stat 2>/dev/null || true; " +
            "echo '===NET2==='; cat /proc/net/dev 2>/dev/null || true; " +
            "echo '===MEMINFO==='; cat /proc/meminfo 2>/dev/null || true; " +
            "echo '===DF==='; df -B1 -P -x tmpfs -x devtmpfs -x squashfs -x overlay 2>/dev/null || df -B1 -P 2>/dev/null || true; " +
            "echo '===LOADAVG==='; cat /proc/loadavg 2>/dev/null || true; " +
            "echo '===CONN==='; (ss -tanH state established 2>/dev/null | wc -l) || awk 'NR>1 && $4==\"01\"{c++} END{print c+0}' /proc/net/tcp /proc/net/tcp6 2>/dev/null || echo 0";

    public HostInfoDto parseHostInfo(String output) {
        Map<String, String> sections = splitSections(output);

        String hostname = firstLineOrDefault(sections.get("HOSTNAME"), "unknown");
        Map<String, String> osRelease = parseOsRelease(sections.get("OS_RELEASE"));
        String osName = osRelease.getOrDefault("NAME", osRelease.getOrDefault("PRETTY_NAME", "Linux"));
        String osVersion = osRelease.getOrDefault("VERSION", osRelease.getOrDefault("VERSION_ID", ""));
        String arch = firstLineOrDefault(sections.get("ARCH"), "unknown");

        CpuInfoParsed cpuInfo = parseCpuInfo(sections.get("CPUINFO"), sections.get("NPROC"));
        long uptimeSeconds = parseUptimeSeconds(sections.get("UPTIME"));

        return new HostInfoDto(
                hostname,
                osName,
                osVersion,
                arch,
                cpuInfo.model(),
                cpuInfo.physicalCores(),
                cpuInfo.logicalCores(),
                uptimeSeconds
        );
    }

    public SystemMetricsSnapshot parseMetricsSnapshot(String output) {
        return parseMetricsSnapshot(output, DEFAULT_SAMPLE_WINDOW_SECONDS, Instant.now());
    }

    public SystemMetricsSnapshot parseMetricsSnapshot(String output, double sampleWindowSeconds, Instant timestamp) {
        Map<String, String> sections = splitSections(output);

        double cpuUsagePercent = parseCpuDeltaPercent(sections.get("STAT1"), sections.get("STAT2"));

        MemoryParsed mem = parseMemInfo(sections.get("MEMINFO"));
        List<DiskMetricsDto> disks = parseDf(sections.get("DF"));

        long diskTotalBytes = 0L;
        long diskUsedBytes = 0L;
        for (DiskMetricsDto disk : disks) {
            diskTotalBytes += disk.totalBytes();
            diskUsedBytes += disk.usedBytes();
        }
        double diskUsagePercent = diskTotalBytes > 0
                ? round2((diskUsedBytes * 100.0) / diskTotalBytes)
                : 0.0;

        NetTotals net1 = parseNetDev(sections.get("NET1"));
        NetTotals net2 = parseNetDev(sections.get("NET2"));
        double window = sampleWindowSeconds > 0 ? sampleWindowSeconds : DEFAULT_SAMPLE_WINDOW_SECONDS;
        double rxPerSec = net2.rxBytes() >= net1.rxBytes()
                ? round2((net2.rxBytes() - net1.rxBytes()) / window)
                : 0.0;
        double txPerSec = net2.txBytes() >= net1.txBytes()
                ? round2((net2.txBytes() - net1.txBytes()) / window)
                : 0.0;

        double loadAvg1m = parseLoadAvg1m(sections.get("LOADAVG"));
        int activeConnections = parseActiveConnections(sections.get("CONN"));

        return new SystemMetricsSnapshot(
                timestamp != null ? timestamp : Instant.now(),
                cpuUsagePercent,
                mem.usedBytes(),
                mem.totalBytes(),
                mem.usagePercent(),
                diskUsedBytes,
                diskTotalBytes,
                diskUsagePercent,
                rxPerSec,
                txPerSec,
                disks,
                activeConnections,
                loadAvg1m
        );
    }

    static Map<String, String> splitSections(String output) {
        Map<String, String> sections = new LinkedHashMap<>();
        if (output == null || output.isEmpty()) {
            return sections;
        }
        String currentKey = null;
        StringBuilder currentBody = new StringBuilder();

        for (String line : output.split("\\r?\\n")) {
            String trimmed = line.trim();
            if (trimmed.startsWith("===") && trimmed.endsWith("===") && trimmed.length() > 6) {
                if (currentKey != null) {
                    sections.put(currentKey, currentBody.toString().trim());
                }
                currentKey = trimmed.substring(3, trimmed.length() - 3).trim();
                currentBody.setLength(0);
            } else if (currentKey != null) {
                if (currentBody.length() > 0) {
                    currentBody.append('\n');
                }
                currentBody.append(line);
            }
        }
        if (currentKey != null) {
            sections.put(currentKey, currentBody.toString().trim());
        }
        return sections;
    }

    static double parseCpuDeltaPercent(String stat1, String stat2) {
        long[] c1 = parseCpuStatLine(stat1);
        long[] c2 = parseCpuStatLine(stat2);
        if (c1 == null || c2 == null) {
            return 0.0;
        }
        long total1 = c1[0];
        long idle1 = c1[1];
        long total2 = c2[0];
        long idle2 = c2[1];

        long totalDelta = total2 - total1;
        long idleDelta = idle2 - idle1;
        if (totalDelta <= 0) {
            return 0.0;
        }
        double activeRatio = (double) Math.max(0L, totalDelta - Math.max(0L, idleDelta)) / (double) totalDelta;
        return round2(Math.max(0.0, Math.min(100.0, activeRatio * 100.0)));
    }

    private static long[] parseCpuStatLine(String statSection) {
        if (statSection == null || statSection.isBlank()) {
            return null;
        }
        for (String line : statSection.split("\\r?\\n")) {
            String trimmed = line.trim();
            if (trimmed.startsWith("cpu ")) {
                String[] parts = trimmed.split("\\s+");
                if (parts.length < 5) {
                    return null;
                }
                long total = 0L;
                for (int i = 1; i < parts.length; i++) {
                    total += parseLongSafe(parts[i]);
                }
                long idle = parseLongSafe(parts[4]);
                long iowait = parts.length > 5 ? parseLongSafe(parts[5]) : 0L;
                return new long[]{total, idle + iowait};
            }
        }
        return null;
    }

    static MemoryParsed parseMemInfo(String memInfo) {
        if (memInfo == null || memInfo.isBlank()) {
            return new MemoryParsed(0L, 0L, 0.0);
        }
        Map<String, Long> kbMap = new HashMap<>();
        for (String line : memInfo.split("\\r?\\n")) {
            int colon = line.indexOf(':');
            if (colon <= 0) {
                continue;
            }
            String key = line.substring(0, colon).trim();
            String rest = line.substring(colon + 1).trim();
            String[] parts = rest.split("\\s+");
            if (parts.length > 0) {
                kbMap.put(key, parseLongSafe(parts[0]));
            }
        }
        long totalKb = kbMap.getOrDefault("MemTotal", 0L);
        long availableKb;
        if (kbMap.containsKey("MemAvailable")) {
            availableKb = kbMap.get("MemAvailable");
        } else {
            availableKb = kbMap.getOrDefault("MemFree", 0L)
                    + kbMap.getOrDefault("Buffers", 0L)
                    + kbMap.getOrDefault("Cached", 0L);
        }
        long totalBytes = Math.max(0L, totalKb * 1024L);
        long usedBytes = Math.max(0L, totalBytes - Math.max(0L, availableKb * 1024L));
        double usagePercent = totalBytes > 0 ? round2((usedBytes * 100.0) / totalBytes) : 0.0;
        return new MemoryParsed(usedBytes, totalBytes, usagePercent);
    }

    static List<DiskMetricsDto> parseDf(String dfOutput) {
        List<DiskMetricsDto> disks = new ArrayList<>();
        if (dfOutput == null || dfOutput.isBlank()) {
            return disks;
        }
        Set<String> seenMounts = new HashSet<>();
        String[] lines = dfOutput.split("\\r?\\n");
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i].trim();
            if (line.isEmpty() || (i == 0 && line.toLowerCase().startsWith("filesystem"))) {
                continue;
            }
            String[] parts = line.split("\\s+", 6);
            if (parts.length < 6) {
                continue;
            }
            String filesystem = parts[0];
            long totalBytes = parseLongSafe(parts[1]);
            long usedBytes = parseLongSafe(parts[2]);
            String mount = parts[5].trim();
            if (totalBytes <= 0 || !seenMounts.add(mount)) {
                continue;
            }
            double usagePercent = round2((usedBytes * 100.0) / totalBytes);
            disks.add(new DiskMetricsDto(filesystem, mount, totalBytes, usedBytes, usagePercent));
        }
        return disks;
    }

    static NetTotals parseNetDev(String netDevOutput) {
        if (netDevOutput == null || netDevOutput.isBlank()) {
            return new NetTotals(0L, 0L);
        }
        long rxTotal = 0L;
        long txTotal = 0L;
        for (String line : netDevOutput.split("\\r?\\n")) {
            int colon = line.indexOf(':');
            if (colon <= 0) {
                continue;
            }
            String iface = line.substring(0, colon).trim();
            if ("lo".equals(iface)) {
                continue;
            }
            String rest = line.substring(colon + 1).trim();
            String[] parts = rest.split("\\s+");
            if (parts.length >= 9) {
                rxTotal += parseLongSafe(parts[0]);
                txTotal += parseLongSafe(parts[8]);
            }
        }
        return new NetTotals(rxTotal, txTotal);
    }

    private static Map<String, String> parseOsRelease(String osRelease) {
        Map<String, String> map = new HashMap<>();
        if (osRelease == null || osRelease.isBlank()) {
            return map;
        }
        for (String line : osRelease.split("\\r?\\n")) {
            int eq = line.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            String key = line.substring(0, eq).trim();
            String val = line.substring(eq + 1).trim();
            if (val.length() >= 2 && ((val.startsWith("\"") && val.endsWith("\"")) || (val.startsWith("'") && val.endsWith("'")))) {
                val = val.substring(1, val.length() - 1);
            }
            map.put(key, val);
        }
        return map;
    }

    private static CpuInfoParsed parseCpuInfo(String cpuInfo, String nprocSection) {
        String model = "Unknown CPU";
        int processorCount = 0;
        int cpuCoresField = 0;
        Set<String> physicalCorePairs = new HashSet<>();
        String currentPhysicalId = null;

        if (cpuInfo != null && !cpuInfo.isBlank()) {
            for (String line : cpuInfo.split("\\r?\\n")) {
                int colon = line.indexOf(':');
                if (colon <= 0) {
                    continue;
                }
                String key = line.substring(0, colon).trim().toLowerCase();
                String val = line.substring(colon + 1).trim();
                switch (key) {
                    case "model name", "hardware" -> {
                        if ("Unknown CPU".equals(model) && !val.isEmpty()) {
                            model = val;
                        }
                    }
                    case "processor" -> processorCount++;
                    case "physical id" -> currentPhysicalId = val;
                    case "core id" -> physicalCorePairs.add((currentPhysicalId != null ? currentPhysicalId : "0") + ":" + val);
                    case "cpu cores" -> {
                        if (cpuCoresField == 0) {
                            cpuCoresField = (int) parseLongSafe(val);
                        }
                    }
                    default -> {
                    }
                }
            }
        }

        int nproc = (int) parseLongSafe(firstLineOrDefault(nprocSection, "0"));
        int logicalCores = nproc > 0 ? nproc : Math.max(1, processorCount);
        int physicalCores = !physicalCorePairs.isEmpty()
                ? physicalCorePairs.size()
                : (cpuCoresField > 0 ? cpuCoresField : logicalCores);

        return new CpuInfoParsed(model, physicalCores, logicalCores);
    }

    private static long parseUptimeSeconds(String uptimeSection) {
        String line = firstLineOrDefault(uptimeSection, "");
        if (line.isBlank()) {
            return 0L;
        }
        String firstToken = line.split("\\s+")[0];
        try {
            return Math.max(0L, (long) Double.parseDouble(firstToken));
        } catch (NumberFormatException ex) {
            return 0L;
        }
    }

    private static String firstLineOrDefault(String text, String fallback) {
        if (text == null || text.isBlank()) {
            return fallback;
        }
        for (String line : text.split("\\r?\\n")) {
            if (!line.isBlank()) {
                return line.trim();
            }
        }
        return fallback;
    }

    private static long parseLongSafe(String value) {
        if (value == null || value.isBlank()) {
            return 0L;
        }
        try {
            return Long.parseLong(value.trim());
        } catch (NumberFormatException ex) {
            return 0L;
        }
    }

    private static double round2(double value) {
        return Math.round(value * 100.0) / 100.0;
    }

    static double parseLoadAvg1m(String body) {
        if (body == null || body.isBlank()) {
            return 0.0;
        }
        String[] parts = body.trim().split("\\s+");
        if (parts.length == 0) {
            return 0.0;
        }
        try {
            return round2(Math.max(0.0, Double.parseDouble(parts[0])));
        } catch (NumberFormatException ex) {
            return 0.0;
        }
    }

    static int parseActiveConnections(String body) {
        if (body == null || body.isBlank()) {
            return 0;
        }
        String first = firstLineOrDefault(body, "0").trim();
        try {
            return Math.max(0, Integer.parseInt(first));
        } catch (NumberFormatException ex) {
            return 0;
        }
    }

    record CpuInfoParsed(String model, int physicalCores, int logicalCores) {
    }

    record MemoryParsed(long usedBytes, long totalBytes, double usagePercent) {
    }

    record NetTotals(long rxBytes, long txBytes) {
    }
}
