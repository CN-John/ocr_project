package com.john3.ocr.security;

import com.john3.ocr.common.ErrorCode;
import com.john3.ocr.common.OcrException;
import com.john3.ocr.config.OcrProperties;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 接入层限流：按已解析的 API Key（无鉴权时按客户端 IP）做令牌桶。
 *
 * <p>与旧实现的关键区别：限流<b>限额是逐键的</b>——每个 API Key 使用自己的
 * {@code permitsPerSecond}/{@code burst}（缺省则沿用全局默认），并叠加可选的<b>每日配额</b>
 * （{@link ApiKey#getDailyQuota()}）。这让「apikey」成为真正的调用限制维度：
 * 不同调用方互不影响，单个 key 用尽自己的额度即被限流，不会拖垮其他 key。</p>
 */
@Component
public class RateLimitInterceptor implements HandlerInterceptor {

    private final OcrProperties properties;
    private final Map<String, TokenBucket> buckets = new ConcurrentHashMap<>();

    public RateLimitInterceptor(OcrProperties properties) {
        this.properties = properties;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        OcrProperties.RateLimit config = properties.getRateLimit();
        if (!config.isEnabled()) {
            return true;
        }

        Object attr = request.getAttribute(ApiKeyFilter.ATTR_API_KEY);
        ApiKey apiKey = (attr instanceof ApiKey) ? (ApiKey) attr : null;

        String identity;
        double qps;
        int burst;
        if (apiKey != null) {
            identity = "key:" + apiKey.getId();
            qps = apiKey.effectiveQps(config.getPermitsPerSecond());
            burst = apiKey.effectiveBurst(config.getBurst());
        } else {
            identity = "ip:" + clientIp(request);
            qps = config.getPermitsPerSecond();
            burst = config.getBurst();
        }

        TokenBucket bucket = buckets.computeIfAbsent(identity,
                k -> new TokenBucket(qps, burst));
        if (!bucket.tryAcquire()) {
            throw new OcrException(ErrorCode.RATE_LIMITED,
                    "请求过于频繁，当前限额 " + qps + " QPS / 突发 " + burst);
        }

        if (apiKey != null && !apiKey.tryConsumeQuota()) {
            throw new OcrException(ErrorCode.RATE_LIMITED,
                    "今日调用额度已用尽（" + apiKey.getDailyQuota() + " 次/日），请明日再试或联系管理员调整配额");
        }

        if (buckets.size() > 10000) {
            buckets.clear();
        }
        return true;
    }

    private String clientIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.split(",")[0].trim();
        }
        return request.getRemoteAddr();
    }

    /**
     * 简单的令牌桶，非阻塞、无额外依赖。
     */
    static final class TokenBucket {
        private final double permitsPerSecond;
        private final int capacity;
        private double tokens;
        private long lastRefillNanos;

        TokenBucket(double permitsPerSecond, int capacity) {
            this.permitsPerSecond = Math.max(0.01, permitsPerSecond);
            this.capacity = Math.max(1, capacity);
            this.tokens = this.capacity;
            this.lastRefillNanos = System.nanoTime();
        }

        synchronized boolean tryAcquire() {
            long now = System.nanoTime();
            double elapsedSeconds = (now - lastRefillNanos) / 1_000_000_000.0;
            tokens = Math.min(capacity, tokens + elapsedSeconds * permitsPerSecond);
            lastRefillNanos = now;
            if (tokens >= 1.0) {
                tokens -= 1.0;
                return true;
            }
            return false;
        }
    }
}
