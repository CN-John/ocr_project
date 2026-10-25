package com.john3.ocr.controller;

import com.john3.ocr.security.ApiKey;
import com.john3.ocr.security.ApiKeyStore;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * API Key 管理接口：运行时创建 / 列出 / 吊销密钥。受 {@code AdminKeyFilter} 保护。
 *
 * <p>密钥明文只在创建响应里返回一次，之后不再出现；列表与详情均不含明文与哈希。</p>
 */
@RestController
@RequestMapping("/api/v1/admin")
public class ApiKeyAdminController {

    private final ApiKeyStore store;

    public ApiKeyAdminController(ApiKeyStore store) {
        this.store = store;
    }

    /** 列出所有密钥及其限额、用量与状态。 */
    @GetMapping(value = "/keys", produces = MediaType.APPLICATION_JSON_VALUE)
    public List<ApiKeyView> list() {
        return store.list().stream().map(ApiKeyView::from).toList();
    }

    /**
     * 创建一个新密钥。请求体可包含名称、单 key 限流、每日配额与过期时间；
     * 响应中的 {@code key} 字段是<b>唯一一次</b>返回明文，请妥善保存。
     */
    @PostMapping(value = "/keys", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ApiKeyView create(@RequestBody CreateApiKeyRequest req) {
        ApiKey created = store.create(req.name, req.permitsPerSecond,
                req.burst, req.dailyQuota, req.expiresAt);
        return ApiKeyView.withSecret(created, created.getAndClearRawKey());
    }

    /** 按内部 id 吊销密钥。 */
    @DeleteMapping(value = "/keys/{id}", produces = MediaType.APPLICATION_JSON_VALUE)
    public Map<String, Object> revoke(@PathVariable("id") String id) {
        boolean ok = store.revoke(id);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("id", id);
        body.put("revoked", ok);
        return body;
    }

    /** 创建密钥的请求体。所有字段均可空（用普通字段类以保证 Jackson 反序列化不依赖 -parameters）。 */
    public static class CreateApiKeyRequest {
        public String name;
        public Double permitsPerSecond;
        public Integer burst;
        public Long dailyQuota;
        public String expiresAt;
    }

    /** 密钥对外视图（不含哈希与明文）。 */
    public record ApiKeyView(
            String id,
            String name,
            boolean enabled,
            double permitsPerSecond,
            int burst,
            long dailyQuota,
            String createdAt,
            String expiresAt,
            String lastUsedAt,
            long usageToday,
            String key
    ) {
        private static final DateTimeFormatter FMT =
                DateTimeFormatter.ISO_LOCAL_DATE_TIME.withZone(ZoneId.systemDefault());

        public static ApiKeyView from(ApiKey k) {
            return new ApiKeyView(k.getId(), k.getName(), k.isEnabled(),
                    k.getPermitsPerSecond(), k.getBurst(), k.getDailyQuota(),
                    fmt(k.getCreatedAt()), fmt(k.getExpiresAt()), fmt(k.getLastUsedAt()),
                    k.currentUsage(), null);
        }

        public static ApiKeyView withSecret(ApiKey k, String rawKey) {
            ApiKeyView v = from(k);
            return new ApiKeyView(v.id(), v.name(), v.enabled(), v.permitsPerSecond(),
                    v.burst(), v.dailyQuota(), v.createdAt(), v.expiresAt(),
                    v.lastUsedAt(), v.usageToday(), rawKey);
        }

        private static String fmt(Instant t) {
            return t == null ? null : FMT.format(t);
        }
    }
}
