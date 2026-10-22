package com.john3.ocr.service;

import com.john3.ocr.common.ErrorCode;
import com.john3.ocr.common.ErrorResponse;
import com.john3.ocr.common.OcrException;
import com.john3.ocr.config.OcrProperties;
import com.john3.ocr.dto.OcrTask;
import com.john3.ocr.dto.RecognizeResponse;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Service;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 异步任务：为大批量场景预留（设计文档 §5.3）。
 * <p>
 * 任务结果保存在内存中并设置 TTL；生产多实例部署时应替换为 Redis/DB 存储，本类只需替换存储实现。
 */
@Service
public class AsyncOcrTaskService {

    private static final Logger log = LoggerFactory.getLogger(AsyncOcrTaskService.class);

    private final OcrService ocrService;
    private final OcrProperties properties;
    private final Map<String, OcrTask> tasks = new ConcurrentHashMap<>();
    private final ThreadPoolTaskExecutor executor;

    public AsyncOcrTaskService(OcrService ocrService, OcrProperties properties) {
        this.ocrService = ocrService;
        this.properties = properties;

        int concurrency = Math.max(1, properties.getTask().getMaxConcurrent());
        this.executor = new ThreadPoolTaskExecutor();
        this.executor.setCorePoolSize(concurrency);
        this.executor.setMaxPoolSize(concurrency);
        this.executor.setQueueCapacity(Math.max(1, properties.getTask().getQueueCapacity()));
        this.executor.setThreadNamePrefix("ocr-task-");
        this.executor.setWaitForTasksToCompleteOnShutdown(true);
        this.executor.setAwaitTerminationSeconds(30);
        this.executor.initialize();
    }

    public OcrTask submit(byte[] data, String fileName, String contentType,
                          String docType, String paramsJson, String requestId) {
        purgeExpired();
        String taskId = "task-" + UUID.randomUUID().toString().replace("-", "");
        OcrTask task = new OcrTask(taskId, fileName);
        tasks.put(taskId, task);

        executor.execute(() -> {
            long start = System.currentTimeMillis();
            task.setStatus("RUNNING");
            try {
                RecognizeResponse response = ocrService.recognizeJson(
                        data, fileName, contentType, docType, paramsJson, requestId);
                task.setResult(response);
                task.setElapsedSeconds(
                        Math.round((System.currentTimeMillis() - start) / 10.0) / 100.0);
                task.setStatus("SUCCESS");
            } catch (OcrException ex) {
                task.setError(new ErrorResponse(ex.getErrorCode().getCode(), ex.getMessage(), requestId));
                task.setStatus("FAILED");
            } catch (Exception ex) {
                log.error("异步任务失败 taskId={}", taskId, ex);
                task.setError(new ErrorResponse(ErrorCode.INTERNAL_ERROR.getCode(),
                        "服务内部异常: " + ex.getMessage(), requestId));
                task.setStatus("FAILED");
            }
        });
        return task;
    }

    public OcrTask get(String taskId) {
        purgeExpired();
        OcrTask task = tasks.get(taskId);
        if (task == null) {
            throw new OcrException(ErrorCode.NOT_FOUND, "任务不存在或已过期: " + taskId);
        }
        return task;
    }

    public int runningTasks() {
        int count = 0;
        for (OcrTask task : tasks.values()) {
            if (!task.finished()) {
                count++;
            }
        }
        return count;
    }

    private void purgeExpired() {
        long ttlMillis = Math.max(60, properties.getTask().getTtlSeconds()) * 1000;
        long now = System.currentTimeMillis();
        tasks.entrySet().removeIf(entry -> entry.getValue().finished()
                && now - entry.getValue().getUpdatedAt() > ttlMillis);
    }

    @PreDestroy
    public void shutdown() {
        executor.shutdown();
    }
}
