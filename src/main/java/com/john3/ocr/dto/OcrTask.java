package com.john3.ocr.dto;

import com.john3.ocr.common.ErrorResponse;

/**
 * 异步识别任务。状态：PENDING / RUNNING / SUCCESS / FAILED。
 */
public class OcrTask {

    private final String taskId;
    private final String fileName;
    private final long createdAt;
    private volatile String status = "PENDING";
    private volatile long updatedAt;
    private volatile double elapsedSeconds;
    private volatile RecognizeResponse result;
    private volatile ErrorResponse error;

    public OcrTask(String taskId, String fileName) {
        this.taskId = taskId;
        this.fileName = fileName;
        this.createdAt = System.currentTimeMillis();
        this.updatedAt = this.createdAt;
    }

    public String getTaskId() {
        return taskId;
    }

    public String getFileName() {
        return fileName;
    }

    public long getCreatedAt() {
        return createdAt;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
        this.updatedAt = System.currentTimeMillis();
    }

    public long getUpdatedAt() {
        return updatedAt;
    }

    public double getElapsedSeconds() {
        return elapsedSeconds;
    }

    public void setElapsedSeconds(double elapsedSeconds) {
        this.elapsedSeconds = elapsedSeconds;
    }

    public RecognizeResponse getResult() {
        return result;
    }

    public void setResult(RecognizeResponse result) {
        this.result = result;
    }

    public ErrorResponse getError() {
        return error;
    }

    public void setError(ErrorResponse error) {
        this.error = error;
    }

    public boolean finished() {
        return "SUCCESS".equals(status) || "FAILED".equals(status);
    }
}
