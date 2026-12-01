package com.dcc.system.service;

import com.dcc.system.dto.SystemMetricsSnapshot;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/**
 * Bounded, thread-safe in-memory ring buffer for recent system metrics snapshots.
 * Metrics are intentionally never persisted to SQLite.
 */
public class MetricsRingBuffer {

    public static final int MIN_CAPACITY = 10;
    public static final int MAX_CAPACITY = 300;

    private final Deque<SystemMetricsSnapshot> buffer = new ArrayDeque<>();
    private final ReentrantReadWriteLock lock = new ReentrantReadWriteLock();
    private int capacity;

    public MetricsRingBuffer(int initialCapacity) {
        this.capacity = clampCapacity(initialCapacity);
    }

    public void push(SystemMetricsSnapshot snapshot) {
        if (snapshot == null) {
            return;
        }
        lock.writeLock().lock();
        try {
            buffer.addLast(snapshot);
            while (buffer.size() > capacity) {
                buffer.removeFirst();
            }
        } finally {
            lock.writeLock().unlock();
        }
    }

    public List<SystemMetricsSnapshot> getLatest(int limit) {
        int clampedLimit = Math.max(1, Math.min(limit, MAX_CAPACITY));
        lock.readLock().lock();
        try {
            int size = buffer.size();
            if (size == 0) {
                return List.of();
            }
            int skip = Math.max(0, size - clampedLimit);
            List<SystemMetricsSnapshot> result = new ArrayList<>(Math.min(size, clampedLimit));
            int index = 0;
            for (SystemMetricsSnapshot snapshot : buffer) {
                if (index++ >= skip) {
                    result.add(snapshot);
                }
            }
            return result;
        } finally {
            lock.readLock().unlock();
        }
    }

    public Optional<SystemMetricsSnapshot> getLatestOne() {
        lock.readLock().lock();
        try {
            return Optional.ofNullable(buffer.peekLast());
        } finally {
            lock.readLock().unlock();
        }
    }

    public void resize(int newCapacity) {
        int clamped = clampCapacity(newCapacity);
        lock.writeLock().lock();
        try {
            this.capacity = clamped;
            while (buffer.size() > this.capacity) {
                buffer.removeFirst();
            }
        } finally {
            lock.writeLock().unlock();
        }
    }

    public int size() {
        lock.readLock().lock();
        try {
            return buffer.size();
        } finally {
            lock.readLock().unlock();
        }
    }

    public int capacity() {
        lock.readLock().lock();
        try {
            return capacity;
        } finally {
            lock.readLock().unlock();
        }
    }

    private static int clampCapacity(int value) {
        return Math.max(MIN_CAPACITY, Math.min(value, MAX_CAPACITY));
    }
}
