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
 * 接入层限流：按 API Key（无鉴权时按客户端 IP）做令牌桶。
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
        String key = request.getHeader("X-Api-Key");
        if (key == null || key.isBlank()) {
            key = clientIp(request);
        }
        TokenBucket bucket = buckets.computeIfAbsent(key,
                k -> new TokenBucket(config.getPermitsPerSecond(), config.getBurst()));
        if (!bucket.tryAcquire()) {
            throw new OcrException(ErrorCode.RATE_LIMITED,
                    "请求过于频繁，当前限额 " + config.getPermitsPerSecond() + " QPS / 突发 "
                            + config.getBurst());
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
