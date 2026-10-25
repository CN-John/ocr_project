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
    private Parallel parallel = new Parallel();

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

    public Parallel getParallel() {
        return parallel;
    }

    public void setParallel(Parallel parallel) {
        this.parallel = parallel;
    }

    public static class Engine {
        private String primary = "http";
        private List<String> fallback = new ArrayList<>();
        /**
         * 全局在途识别上限：同步 / 异步 / 批量 / PDF 逐页所有入口加起来，
         * 同时打到边车的请求数不超过该值。取值应接近边车能真正并行推理的数量
         * （进程数 × 每进程推理并发），超过它只会让每张图一起变慢。
         * 默认 16 = 32 核机器 16 个边车进程 × 1 个推理槽位（与 application.yml 保持一致）；
         * 小机器上边车进程少，要同步改小，否则多出的请求只是换个地方排队。
         */
        private int maxInFlight = 16;
        /** 拿不到槽位时最多等多久；超时直接 503，避免把 Tomcat 线程排到读超时。 */
        private long acquireTimeoutMs = 5000;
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

        public int getMaxInFlight() {
            return maxInFlight;
        }

        public void setMaxInFlight(int maxInFlight) {
            this.maxInFlight = maxInFlight;
        }

        public long getAcquireTimeoutMs() {
            return acquireTimeoutMs;
        }

        public void setAcquireTimeoutMs(long acquireTimeoutMs) {
            this.acquireTimeoutMs = acquireTimeoutMs;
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
        /**
         * 简单写法：直接列密钥明文（向后兼容，便于快速起服务）。
         * 这些 key 自动启用，且使用全局默认限流/无每日配额。
         * 生产建议改用 {@link #keySpecs} 逐键配置限额与过期时间。
         */
        private List<String> apiKeys = new ArrayList<>();
        /**
         * 带元数据的密钥（推荐）：可逐键设置名称、启用状态、限流（QPS/突发）、
         * 每日配额与过期时间。与 {@link #apiKeys} 去重合并（以密钥明文为键）。
         */
        private List<ApiKeySpec> keySpecs = new ArrayList<>();
        /**
         * 管理接口凭证：配置后 {@code /api/v1/admin/**} 需要请求头 {@code X-Admin-Key} 才能调用；
         * 留空表示开发模式放行（不推荐生产）。
         */
        private String adminKey = "";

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

        public List<ApiKeySpec> getKeySpecs() {
            return keySpecs;
        }

        public void setKeySpecs(List<ApiKeySpec> keySpecs) {
            this.keySpecs = keySpecs;
        }

        public String getAdminKey() {
            return adminKey;
        }

        public void setAdminKey(String adminKey) {
            this.adminKey = adminKey;
        }
    }

    /**
     * 带元数据的 API Key 配置项（对应 {@code ocr.security.key-specs} 的一个元素）。
     * 所有限额字段均可为空：空表示「沿用全局默认」或「不限制」。
     */
    public static class ApiKeySpec {
        /** 密钥明文（与 {@code ocr.security.api-keys} 同义，但可附带限额）。 */
        private String key;
        /** 调用方名称 / 备注，便于在管理接口里辨认。 */
        private String name;
        private boolean enabled = true;
        /** 单 key 限流：每秒许可请求数；空或 <=0 沿用全局默认。 */
        private Double permitsPerSecond;
        /** 单 key 突发容量；空或 <=0 沿用全局默认。 */
        private Integer burst;
        /** 每日调用配额（自然日重置）；空或 <=0 表示不限制。 */
        private Long dailyQuota;
        /** 过期时间，ISO 日期或日期时间；空表示永不过期。 */
        private String expiresAt;

        public String getKey() {
            return key;
        }

        public void setKey(String key) {
            this.key = key;
        }

        public String getName() {
            return name;
        }

        public void setName(String name) {
            this.name = name;
        }

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public Double getPermitsPerSecond() {
            return permitsPerSecond;
        }

        public void setPermitsPerSecond(Double permitsPerSecond) {
            this.permitsPerSecond = permitsPerSecond;
        }

        public Integer getBurst() {
            return burst;
        }

        public void setBurst(Integer burst) {
            this.burst = burst;
        }

        public Long getDailyQuota() {
            return dailyQuota;
        }

        public void setDailyQuota(Long dailyQuota) {
            this.dailyQuota = dailyQuota;
        }

        public String getExpiresAt() {
            return expiresAt;
        }

        public void setExpiresAt(String expiresAt) {
            this.expiresAt = expiresAt;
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
        /**
         * 异步任务的执行线程数。注意这只是“提交方”的并发，真正的识别并发由
         * {@link Engine#getMaxInFlight()} 统一收口；这里刻意设得比它小，
         * 让同步请求优先，异步任务在队列里排队而不是抢空所有槽位。
         */
        private int maxConcurrent = 3;
        private int queueCapacity = 200;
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

    /**
     * 并行度：只决定“谁来跑这些子任务”，真正能同时打到边车的数量仍由
     * {@link Engine#getMaxInFlight()} 收口。池子开得比槽位大只是让排队发生在池里。
     */
    public static class Parallel {
        /** PDF 逐页并行线程数；0 表示与 engine.max-inflight 同值。 */
        private int pagePoolSize = 0;
        /** /batch 多文件并行线程数。与 page 池分开，避免“批量任务等待页任务”互相卡住。 */
        private int batchPoolSize = 3;
        /** 两个池的排队上限，超了由提交线程自己跑（CallerRuns），不会无限堆积内存。 */
        private int queueCapacity = 32;

        public int getPagePoolSize() {
            return pagePoolSize;
        }

        public void setPagePoolSize(int pagePoolSize) {
            this.pagePoolSize = pagePoolSize;
        }

        public int getBatchPoolSize() {
            return batchPoolSize;
        }

        public void setBatchPoolSize(int batchPoolSize) {
            this.batchPoolSize = batchPoolSize;
        }

        public int getQueueCapacity() {
            return queueCapacity;
        }

        public void setQueueCapacity(int queueCapacity) {
            this.queueCapacity = queueCapacity;
        }
    }
}
