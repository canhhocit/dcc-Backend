package com.dcc.cloud.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

@Configuration
public class CloudExecutorConfiguration {

    @Bean(name = "cloudConnectionExecutor", destroyMethod = "shutdown")
    public ExecutorService cloudConnectionExecutor() {
        return fixedPool("cloud-connection", 6, 128);
    }

    @Bean(name = "cloudResourceExecutor", destroyMethod = "shutdown")
    public ExecutorService cloudResourceExecutor() {
        return fixedPool("cloud-resource", 8, 1024);
    }

    private static ExecutorService fixedPool(String name, int size, int queueSize) {
        return new ThreadPoolExecutor(
                size,
                size,
                0L,
                TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(queueSize),
                namedThreadFactory(name),
                new ThreadPoolExecutor.AbortPolicy()
        );
    }

    private static ThreadFactory namedThreadFactory(String prefix) {
        AtomicInteger sequence = new AtomicInteger();
        return runnable -> {
            Thread thread = new Thread(runnable, prefix + "-" + sequence.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        };
    }
}
