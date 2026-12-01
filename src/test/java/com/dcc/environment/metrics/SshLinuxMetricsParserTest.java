package com.dcc.environment.metrics;

import com.dcc.system.dto.HostInfoDto;
import com.dcc.system.dto.SystemMetricsSnapshot;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;

class SshLinuxMetricsParserTest {

    private final SshLinuxMetricsParser parser = new SshLinuxMetricsParser();

    @Test
    void parsesUbuntuHostInfo() {
        String output = """
                ===HOSTNAME===
                ubuntu-prod-01
                ===OS_RELEASE===
                NAME="Ubuntu"
                VERSION="24.04.1 LTS (Noble Numbat)"
                PRETTY_NAME="Ubuntu 24.04.1 LTS"
                ===ARCH===
                x86_64
                ===CPUINFO===
                processor\t: 0
                model name\t: AMD EPYC 7763 64-Core Processor
                physical id\t: 0
                core id\t\t: 0
                cpu cores\t: 2

                processor\t: 1
                model name\t: AMD EPYC 7763 64-Core Processor
                physical id\t: 0
                core id\t\t: 1
                cpu cores\t: 2
                ===NPROC===
                2
                ===UPTIME===
                123456.78 234567.89
                """;

        HostInfoDto info = parser.parseHostInfo(output);
        assertEquals("ubuntu-prod-01", info.hostname());
        assertEquals("Ubuntu", info.osName());
        assertEquals("24.04.1 LTS (Noble Numbat)", info.osVersion());
        assertEquals("x86_64", info.architecture());
        assertEquals("AMD EPYC 7763 64-Core Processor", info.cpuModel());
        assertEquals(2, info.physicalCores());
        assertEquals(2, info.logicalCores());
        assertEquals(123456L, info.uptimeSeconds());
    }

    @Test
    void parsesMetricsSnapshotDeltasMemoryDiskAndNetwork() {
        String output = """
                ===STAT1===
                cpu  1000 0 200 8800 0 0 0 0 0 0
                ===NET1===
                Inter-|   Receive                                                |  Transmit
                 face |bytes    packets errs drop fifo frame compressed multicast|bytes    packets errs drop fifo colls carrier compressed
                    lo: 10000 100 0 0 0 0 0 0 10000 100 0 0 0 0 0 0
                  eth0: 1000000 500 0 0 0 0 0 0 500000 300 0 0 0 0 0 0
                ===STAT2===
                cpu  1050 0 250 8900 0 0 0 0 0 0
                ===NET2===
                  eth0: 1500000 600 0 0 0 0 0 0 750000 400 0 0 0 0 0 0
                ===MEMINFO===
                MemTotal:        8000000 kB
                MemAvailable:    2000000 kB
                ===DF===
                Filesystem     1B-blocks        Used   Available Capacity Mounted on
                /dev/sda1     1000000000   400000000   600000000      40% /
                """;

        Instant now = Instant.parse("2026-12-01T08:00:00Z");
        SystemMetricsSnapshot snapshot = parser.parseMetricsSnapshot(output, 0.5, now);

        assertEquals(now, snapshot.timestamp());
        // Total delta = 200, idle delta = 100 -> 50.0%
        assertEquals(50.0, snapshot.cpuUsagePercent(), 0.01);
        assertEquals(8_000_000L * 1024L, snapshot.memoryTotalBytes());
        assertEquals(6_000_000L * 1024L, snapshot.memoryUsedBytes());
        assertEquals(75.0, snapshot.memoryUsagePercent(), 0.01);
        assertEquals(1_000_000_000L, snapshot.diskTotalBytes());
        assertEquals(400_000_000L, snapshot.diskUsedBytes());
        assertEquals(40.0, snapshot.diskUsagePercent(), 0.01);
        assertEquals(1, snapshot.disks().size());
        assertEquals("/", snapshot.disks().get(0).mount());
        // (1500000 - 1000000) / 0.5 = 1000000 B/s
        assertEquals(1_000_000.0, snapshot.networkRxBytesPerSec(), 0.01);
        // (750000 - 500000) / 0.5 = 500000 B/s
        assertEquals(500_000.0, snapshot.networkTxBytesPerSec(), 0.01);
    }
}
