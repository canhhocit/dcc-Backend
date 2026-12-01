package com.dcc.system;

import com.dcc.system.dto.SystemMetricsSnapshot;
import com.dcc.system.service.MetricsRingBuffer;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

class MetricsRingBufferTest {

    private static SystemMetricsSnapshot snapshot(double cpu) {
        return new SystemMetricsSnapshot(
                Instant.now(),
                cpu,
                1024L,
                4096L,
                25.0,
                5000L,
                10000L,
                50.0,
                100.0,
                50.0,
                List.of()
        );
    }

    @Test
    void clampsInitialCapacityToValidBounds() {
        assertThat(new MetricsRingBuffer(1).capacity()).isEqualTo(MetricsRingBuffer.MIN_CAPACITY);
        assertThat(new MetricsRingBuffer(999).capacity()).isEqualTo(MetricsRingBuffer.MAX_CAPACITY);
        assertThat(new MetricsRingBuffer(60).capacity()).isEqualTo(60);
    }

    @Test
    void evictsOldestSnapshotsWhenCapacityExceeded() {
        MetricsRingBuffer buffer = new MetricsRingBuffer(10);
        for (int i = 1; i <= 15; i++) {
            buffer.push(snapshot(i));
        }

        assertThat(buffer.size()).isEqualTo(10);
        List<SystemMetricsSnapshot> all = buffer.getLatest(20);
        assertThat(all).hasSize(10);
        assertThat(all.get(0).cpuUsagePercent()).isEqualTo(6.0);
        assertThat(all.get(9).cpuUsagePercent()).isEqualTo(15.0);
        assertThat(buffer.getLatestOne()).isPresent();
        assertThat(buffer.getLatestOne().get().cpuUsagePercent()).isEqualTo(15.0);
    }

    @Test
    void returnsRequestedTailInChronologicalOrder() {
        MetricsRingBuffer buffer = new MetricsRingBuffer(20);
        for (int i = 1; i <= 10; i++) {
            buffer.push(snapshot(i));
        }

        List<SystemMetricsSnapshot> lastThree = buffer.getLatest(3);
        assertThat(lastThree).extracting(SystemMetricsSnapshot::cpuUsagePercent)
                .containsExactly(8.0, 9.0, 10.0);
    }

    @Test
    void resizeShrinksBufferKeepingMostRecent() {
        MetricsRingBuffer buffer = new MetricsRingBuffer(20);
        for (int i = 1; i <= 20; i++) {
            buffer.push(snapshot(i));
        }

        buffer.resize(10);
        assertThat(buffer.size()).isEqualTo(10);
        assertThat(buffer.getLatest(10).get(0).cpuUsagePercent()).isEqualTo(11.0);
        assertThat(buffer.getLatest(10).get(9).cpuUsagePercent()).isEqualTo(20.0);
    }

    @Test
    void handlesConcurrentReadsAndWritesSafely() throws InterruptedException {
        MetricsRingBuffer buffer = new MetricsRingBuffer(50);
        ExecutorService pool = Executors.newFixedThreadPool(4);
        CountDownLatch latch = new CountDownLatch(4);

        for (int t = 0; t < 2; t++) {
            pool.submit(() -> {
                try {
                    for (int i = 0; i < 200; i++) {
                        buffer.push(snapshot(i % 100));
                    }
                } finally {
                    latch.countDown();
                }
            });
        }
        for (int t = 0; t < 2; t++) {
            pool.submit(() -> {
                try {
                    for (int i = 0; i < 200; i++) {
                        assertThat(buffer.getLatest(25).size()).isLessThanOrEqualTo(25);
                    }
                } finally {
                    latch.countDown();
                }
            });
        }

        assertThat(latch.await(5, TimeUnit.SECONDS)).isTrue();
        pool.shutdownNow();
        assertThat(buffer.size()).isLessThanOrEqualTo(50);
    }
}
