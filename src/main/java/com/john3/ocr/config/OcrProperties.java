package com.john3.ocr.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * 服务级配置，全部带默认值，保证零配置可启动。
 */
@Component
@ConfigurationProperties(prefix = "ocr")
public class OcrProperties {

    private Engine engine = new Engine();
    private Preprocess preprocess = new Preprocess();
    private Limits limits = new Limits();
    private Security security = new Security();
    private RateLimit rateLimit = new RateLimit();
    private Task task = new Task();

    public Engine getEngine() {
        return engine;
    }

    public void setEngine(Engine engine) {
        this.engine = engine;
    }

    public Preprocess getPreprocess() {
        return preprocess;
    }

    public void setPreprocess(Preprocess preprocess) {
        this.preprocess = preprocess;
    }

    public Limits getLimits() {
        return limits;
    }

    public void setLimits(Limits limits) {
        this.limits = limits;
    }

    public Security getSecurity() {
        return security;
    }

    public void setSecurity(Security security) {
        this.security = security;
    }

    public RateLimit getRateLimit() {
        return rateLimit;
    }

    public void setRateLimit(RateLimit rateLimit) {
        this.rateLimit = rateLimit;
    }

    public Task getTask() {
        return task;
    }

    public void setTask(Task task) {
        this.task = task;
    }

    public static class Engine {
        private String primary = "http";
        private List<String> fallback = new ArrayList<>();
        private Http http = new Http();

        public String getPrimary() {
            return primary;
        }

        public void setPrimary(String primary) {
            this.primary = primary;
        }

        public List<String> getFallback() {
            return fallback;
        }

        public void setFallback(List<String> fallback) {
            this.fallback = fallback;
        }

        public Http getHttp() {
            return http;
        }

        public void setHttp(Http http) {
            this.http = http;
        }
    }

    public static class Http {
        private String baseUrl = "http://127.0.0.1:8100";
        private String recognizePath = "/v1/ocr";
        private String sealPath = "/v1/seal";
        private int connectTimeoutMs = 3000;
        private int readTimeoutMs = 60000;
        private String apiKey = "";

        public String getBaseUrl() {
            return baseUrl;
        }

        public void setBaseUrl(String baseUrl) {
            this.baseUrl = baseUrl;
        }

        public String getRecognizePath() {
            return recognizePath;
        }

        public void setRecognizePath(String recognizePath) {
            this.recognizePath = recognizePath;
        }

        public String getSealPath() {
            return sealPath;
        }

        public void setSealPath(String sealPath) {
            this.sealPath = sealPath;
        }

        public int getConnectTimeoutMs() {
            return connectTimeoutMs;
        }

        public void setConnectTimeoutMs(int connectTimeoutMs) {
            this.connectTimeoutMs = connectTimeoutMs;
        }

        public int getReadTimeoutMs() {
            return readTimeoutMs;
        }

        public void setReadTimeoutMs(int readTimeoutMs) {
            this.readTimeoutMs = readTimeoutMs;
        }

        public String getApiKey() {
            return apiKey;
        }

        public void setApiKey(String apiKey) {
            this.apiKey = apiKey;
        }
    }

    public static class Preprocess {
        private int dpi = 200;
        private int maxPages = 20;
        private int maxEdge = 2600;
        private boolean deskew = true;
        private boolean binarize = false;

        public int getDpi() {
            return dpi;
        }

        public void setDpi(int dpi) {
            this.dpi = dpi;
        }

        public int getMaxPages() {
            return maxPages;
        }

        public void setMaxPages(int maxPages) {
            this.maxPages = maxPages;
        }

        public int getMaxEdge() {
            return maxEdge;
        }

        public void setMaxEdge(int maxEdge) {
            this.maxEdge = maxEdge;
        }

        public boolean isDeskew() {
            return deskew;
        }

        public void setDeskew(boolean deskew) {
            this.deskew = deskew;
        }

        public boolean isBinarize() {
            return binarize;
        }

        public void setBinarize(boolean binarize) {
            this.binarize = binarize;
        }
    }

    public static class Limits {
        private long maxFileBytes = 30L * 1024 * 1024;
        private List<String> allowedExtensions =
                new ArrayList<>(Arrays.asList("jpg", "jpeg", "png", "bmp", "tif", "tiff", "webp", "pdf"));

        public long getMaxFileBytes() {
            return maxFileBytes;
        }

        public void setMaxFileBytes(long maxFileBytes) {
            this.maxFileBytes = maxFileBytes;
        }

        public List<String> getAllowedExtensions() {
            return allowedExtensions;
        }

        public void setAllowedExtensions(List<String> allowedExtensions) {
            this.allowedExtensions = allowedExtensions;
        }
    }

    public static class Security {
        private boolean enabled = false;
        private List<String> apiKeys = new ArrayList<>();

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public List<String> getApiKeys() {
            return apiKeys;
        }

        public void setApiKeys(List<String> apiKeys) {
            this.apiKeys = apiKeys;
        }
    }

    public static class RateLimit {
        private boolean enabled = true;
        private double permitsPerSecond = 20;
        private int burst = 40;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public double getPermitsPerSecond() {
            return permitsPerSecond;
        }

        public void setPermitsPerSecond(double permitsPerSecond) {
            this.permitsPerSecond = permitsPerSecond;
        }

        public int getBurst() {
            return burst;
        }

        public void setBurst(int burst) {
            this.burst = burst;
        }
    }

    public static class Task {
        private int maxConcurrent = 2;
        private int queueCapacity = 100;
        private long ttlSeconds = 1800;

        public int getMaxConcurrent() {
            return maxConcurrent;
        }

        public void setMaxConcurrent(int maxConcurrent) {
            this.maxConcurrent = maxConcurrent;
        }

        public int getQueueCapacity() {
            return queueCapacity;
        }

        public void setQueueCapacity(int queueCapacity) {
            this.queueCapacity = queueCapacity;
        }

        public long getTtlSeconds() {
            return ttlSeconds;
        }

        public void setTtlSeconds(long ttlSeconds) {
            this.ttlSeconds = ttlSeconds;
        }
    }
}
