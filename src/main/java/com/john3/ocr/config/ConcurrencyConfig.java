package com.john3.ocr.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 并行执行器。两个池分开是刻意的：
 * <ul>
 *   <li>{@code pageExecutor} 跑 PDF 的单页识别；</li>
 *   <li>{@code batchExecutor} 跑 {@code /batch} 的单文件识别。</li>
 * </ul>
 * 如果共用一个池，批量任务会占着线程等自己提交的页任务（{@code future.get()}），
 * 池子满时就会互相等死（线程饥饿死锁）。分开后 page 池的线程永远不等待 batch 池。
 * <p>
 * 两个池都用 {@link ThreadPoolExecutor.CallerRunsPolicy}：队列满了就让提交线程自己跑，
 * 这样过载时只是变慢，不会丢任务也不会把内存堆爆。
 * 真正的并发上限仍在 {@code InFlightGuard}，池子大小只影响排队位置。
 */
@Configuration
public class ConcurrencyConfig {

    @Bean(name = "pageExecutor", destroyMethod = "shutdown")
    public ExecutorService pageExecutor(OcrProperties properties) {
        int size = properties.getParallel().getPagePoolSize() > 0
                ? properties.getParallel().getPagePoolSize()
                : Math.max(1, properties.getEngine().getMaxInFlight());
        return newPool("ocr-page-", size, properties.getParallel().getQueueCapacity());
    }

    @Bean(name = "batchExecutor", destroyMethod = "shutdown")
    public ExecutorService batchExecutor(OcrProperties properties) {
        int size = Math.max(1, properties.getParallel().getBatchPoolSize());
        return newPool("ocr-batch-", size, properties.getParallel().getQueueCapacity());
    }

    private ExecutorService newPool(String prefix, int size, int queueCapacity) {
        AtomicInteger seq = new AtomicInteger();
        ThreadPoolExecutor pool = new ThreadPoolExecutor(
                size, size, 60L, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(Math.max(1, queueCapacity)),
                runnable -> {
                    Thread thread = new Thread(runnable, prefix + seq.incrementAndGet());
                    // 守护线程：容器关闭时不阻塞 JVM 退出
                    thread.setDaemon(true);
                    return thread;
                },
                new ThreadPoolExecutor.CallerRunsPolicy());
        pool.allowCoreThreadTimeOut(true);
        return pool;
    }
}
