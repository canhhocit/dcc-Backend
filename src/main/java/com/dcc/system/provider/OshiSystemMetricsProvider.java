package com.dcc.system.provider;

import com.dcc.system.dto.DiskMetricsDto;
import com.dcc.system.dto.HostInfoDto;
import com.dcc.system.dto.SystemMetricsSnapshot;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import oshi.SystemInfo;
import oshi.hardware.CentralProcessor;
import oshi.hardware.GlobalMemory;
import oshi.hardware.HardwareAbstractionLayer;
import oshi.hardware.NetworkIF;
import oshi.software.os.OSFileStore;
import oshi.software.os.OperatingSystem;

import java.net.InetAddress;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

@Component
public class OshiSystemMetricsProvider implements SystemMetricsProvider {

    private static final Logger log = LoggerFactory.getLogger(OshiSystemMetricsProvider.class);

    private final HardwareAbstractionLayer hardware;
    private final OperatingSystem operatingSystem;
    private final String hostname;
    private final String osName;
    private final String osVersion;
    private final String architecture;
    private final String cpuModel;
    private final int physicalCores;
    private final int logicalCores;

    private long[] previousCpuTicks;
    private long previousNetRxBytes = -1L;
    private long previousNetTxBytes = -1L;
    private long previousNetTimestampNanos = -1L;

    public OshiSystemMetricsProvider() {
        SystemInfo systemInfo = new SystemInfo();
        this.hardware = systemInfo.getHardware();
        this.operatingSystem = systemInfo.getOperatingSystem();

        CentralProcessor processor = hardware.getProcessor();
        this.previousCpuTicks = processor.getSystemCpuLoadTicks();

        this.hostname = resolveHostname();
        this.osName = operatingSystem.getFamily();
        this.osVersion = operatingSystem.getVersionInfo() != null
                ? operatingSystem.getVersionInfo().toString()
                : System.getProperty("os.version", "unknown");
        this.architecture = System.getProperty("os.arch", "unknown");
        this.cpuModel = processor.getProcessorIdentifier() != null
                ? processor.getProcessorIdentifier().getName().trim()
                : "Unknown CPU";
        this.physicalCores = processor.getPhysicalProcessorCount();
        this.logicalCores = processor.getLogicalProcessorCount();
    }

    @Override
    public HostInfoDto getHostInfo() {
        return new HostInfoDto(
                hostname,
                osName,
                osVersion,
                architecture,
                cpuModel,
                physicalCores,
                logicalCores,
                Math.max(0L, operatingSystem.getSystemUptime())
        );
    }

    @Override
    public synchronized SystemMetricsSnapshot captureSnapshot() {
        double cpuPercent = sampleCpuUsagePercent();

        GlobalMemory memory = hardware.getMemory();
        long memTotal = Math.max(0L, memory.getTotal());
        long memAvailable = Math.max(0L, Math.min(memory.getAvailable(), memTotal));
        long memUsed = Math.max(0L, memTotal - memAvailable);
        double memPercent = calculatePercent(memUsed, memTotal);

        List<DiskMetricsDto> disks = sampleDisks();
        long diskTotal = 0L;
        long diskUsed = 0L;
        for (DiskMetricsDto disk : disks) {
            diskTotal += disk.totalBytes();
            diskUsed += disk.usedBytes();
        }
        double diskPercent = calculatePercent(diskUsed, diskTotal);

        double[] netRates = sampleNetworkRates();
        double[] loadAverages = hardware.getProcessor().getSystemLoadAverage(1);
        double loadAvg1m = (loadAverages != null && loadAverages.length > 0 && loadAverages[0] >= 0.0)
                ? Math.round(loadAverages[0] * 100.0) / 100.0
                : 0.0;
        int activeConnections = 0;
        try {
            activeConnections = (int) operatingSystem.getInternetProtocolStats().getConnections().stream()
                    .filter(conn -> "ESTABLISHED".equalsIgnoreCase(String.valueOf(conn.getState())))
                    .count();
        } catch (RuntimeException ignored) {
            activeConnections = 0;
        }

        return new SystemMetricsSnapshot(
                Instant.now(),
                cpuPercent,
                memUsed,
                memTotal,
                memPercent,
                diskUsed,
                diskTotal,
                diskPercent,
                netRates[0],
                netRates[1],
                disks,
                activeConnections,
                loadAvg1m
        );
    }

    private double sampleCpuUsagePercent() {
        try {
            CentralProcessor processor = hardware.getProcessor();
            long[] currentTicks = processor.getSystemCpuLoadTicks();
            double load = processor.getSystemCpuLoadBetweenTicks(previousCpuTicks);
            previousCpuTicks = currentTicks;
            if (Double.isNaN(load) || Double.isInfinite(load) || load < 0.0) {
                return 0.0;
            }
            return round2(Math.min(100.0, Math.max(0.0, load * 100.0)));
        } catch (Exception ex) {
            log.debug("Failed to sample CPU usage: {}", ex.getMessage());
            return 0.0;
        }
    }

    private List<DiskMetricsDto> sampleDisks() {
        List<DiskMetricsDto> result = new ArrayList<>();
        Set<String> seenMounts = new LinkedHashSet<>();
        try {
            List<OSFileStore> stores = operatingSystem.getFileSystem().getFileStores(true);
            for (OSFileStore store : stores) {
                long total = store.getTotalSpace();
                if (total <= 0) {
                    continue;
                }
                String mount = store.getMount() != null && !store.getMount().isBlank()
                        ? store.getMount()
                        : store.getName();
                if (!seenMounts.add(mount)) {
                    continue;
                }
                long usable = Math.max(0L, Math.min(store.getUsableSpace(), total));
                long used = Math.max(0L, total - usable);
                String name = store.getName() != null && !store.getName().isBlank()
                        ? store.getName()
                        : mount;
                result.add(new DiskMetricsDto(
                        name,
                        mount,
                        total,
                        used,
                        calculatePercent(used, total)
                ));
            }
        } catch (Exception ex) {
            log.debug("Failed to sample disks: {}", ex.getMessage());
        }
        return result;
    }

    private double[] sampleNetworkRates() {
        long nowNanos = System.nanoTime();
        long totalRx = 0L;
        long totalTx = 0L;
        try {
            for (NetworkIF netIf : hardware.getNetworkIFs(false)) {
                if (netIf.isKnownVmMacAddr()) {
                    continue;
                }
                netIf.updateAttributes();
                totalRx += Math.max(0L, netIf.getBytesRecv());
                totalTx += Math.max(0L, netIf.getBytesSent());
            }
        } catch (Exception ex) {
            log.debug("Failed to sample network metrics: {}", ex.getMessage());
            return new double[]{0.0, 0.0};
        }

        double rxPerSec = 0.0;
        double txPerSec = 0.0;
        if (previousNetTimestampNanos > 0 && nowNanos > previousNetTimestampNanos) {
            double elapsedSeconds = (nowNanos - previousNetTimestampNanos) / 1_000_000_000.0;
            if (elapsedSeconds > 0.05) {
                long deltaRx = totalRx - previousNetRxBytes;
                long deltaTx = totalTx - previousNetTxBytes;
                if (deltaRx >= 0) {
                    rxPerSec = round2(deltaRx / elapsedSeconds);
                }
                if (deltaTx >= 0) {
                    txPerSec = round2(deltaTx / elapsedSeconds);
                }
            }
        }

        previousNetRxBytes = totalRx;
        previousNetTxBytes = totalTx;
        previousNetTimestampNanos = nowNanos;
        return new double[]{rxPerSec, txPerSec};
    }

    private String resolveHostname() {
        try {
            String host = operatingSystem.getNetworkParams().getHostName();
            if (host != null && !host.isBlank()) {
                return host;
            }
        } catch (Exception ignored) {
        }
        try {
            return InetAddress.getLocalHost().getHostName();
        } catch (Exception ignored) {
            return "localhost";
        }
    }

    private static double calculatePercent(long used, long total) {
        if (total <= 0) {
            return 0.0;
        }
        return round2(Math.min(100.0, Math.max(0.0, (used * 100.0) / total)));
    }

    private static double round2(double value) {
        if (Double.isNaN(value) || Double.isInfinite(value)) {
            return 0.0;
        }
        return Math.round(value * 100.0) / 100.0;
    }
}
