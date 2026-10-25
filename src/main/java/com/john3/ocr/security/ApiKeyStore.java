package com.john3.ocr.security;

import com.john3.ocr.config.OcrProperties;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * API Key 的内存存储与运行时管理。
 *
 * <p>加载阶段把配置里的明文密钥（{@code api-keys} 与 {@code key-specs}）统一转成哈希后存入；
 * 运行时可通过管理接口创建/吊销密钥。整个生命周期内内存只保留哈希，不保留明文。</p>
 *
 * <p>注：与限流器一样是<b>单实例内存态</b>，多副本部署需要外置存储（Redis/DB）或前置网关统一管理。</p>
 */
@Component
public class ApiKeyStore {

    private final Map<String, ApiKey> byHash = new ConcurrentHashMap<>();
    private final OcrProperties properties;

    public ApiKeyStore(OcrProperties properties) {
        this.properties = properties;
        loadFromConfig();
    }

    private void loadFromConfig() {
        OcrProperties.Security sec = properties.getSecurity();
        int idx = 0;
        for (String raw : sec.getApiKeys()) {
            if (raw == null || raw.isBlank()) {
                continue;
            }
            String hash = ApiKey.hashKey(raw);
            byHash.put(hash, new ApiKey(
                    ApiKey.idFromHash(hash), hash, "config-key-" + (++idx),
                    true, 0, 0, 0, Instant.now(), null));
        }
        for (OcrProperties.ApiKeySpec spec : sec.getKeySpecs()) {
            if (spec == null || spec.getKey() == null || spec.getKey().isBlank()) {
                continue;
            }
            String raw = spec.getKey();
            String hash = ApiKey.hashKey(raw);
            byHash.put(hash, new ApiKey(
                    ApiKey.idFromHash(hash), hash,
                    spec.getName() == null ? "spec-key" : spec.getName(),
                    spec.isEnabled(),
                    spec.getPermitsPerSecond() != null ? spec.getPermitsPerSecond() : 0,
                    spec.getBurst() != null ? spec.getBurst() : 0,
                    spec.getDailyQuota() != null ? spec.getDailyQuota() : 0,
                    Instant.now(),
                    ApiKey.parseExpires(spec.getExpiresAt())));
        }
    }

    /**
     * 校验入参明文密钥：命中、启用且未过期才返回对应的 {@link ApiKey}，否则返回 null。
     */
    public ApiKey resolve(String rawKey) {
        if (rawKey == null || rawKey.isBlank()) {
            return null;
        }
        ApiKey key = byHash.get(ApiKey.hashKey(rawKey));
        if (key == null) {
            return null;
        }
        Instant now = Instant.now();
        if (!key.isEnabled() || key.isExpired(now)) {
            return null;
        }
        return key;
    }

    /**
     * 创建一个新密钥，随机生成明文并只在此刻返回一次（之后内存不再持有明文）。
     *
     * @param name     调用方名称 / 备注
     * @param qps      单 key 限流 QPS；null 表示沿用全局默认
     * @param burst    单 key 突发容量；null 表示沿用全局默认
     * @param quota    每日配额；null 或 <=0 表示不限制
     * @param expiresAt 过期时间（ISO 日期/日期时间）；null 表示永不过期
     */
    public synchronized ApiKey create(String name, Double qps, Integer burst, Long quota, String expiresAt) {
        String raw = ApiKey.generateRawKey();
        String hash = ApiKey.hashKey(raw);
        ApiKey key = new ApiKey(
                ApiKey.idFromHash(hash), hash,
                name == null || name.isBlank() ? "api-key" : name,
                true,
                qps != null ? qps : 0,
                burst != null ? burst : 0,
                quota != null ? quota : 0,
                Instant.now(),
                ApiKey.parseExpires(expiresAt));
        key.setRawKeyOnce(raw);
        byHash.put(hash, key);
        return key;
    }

    /** 按内部 id 吊销密钥；成功返回 true。 */
    public synchronized boolean revoke(String id) {
        Iterator<Map.Entry<String, ApiKey>> it = byHash.entrySet().iterator();
        while (it.hasNext()) {
            if (it.next().getValue().getId().equals(id)) {
                it.remove();
                return true;
            }
        }
        return false;
    }

    /** 列出当前所有密钥（不含哈希与明文，含用量统计）。 */
    public List<ApiKey> list() {
        return new ArrayList<>(byHash.values());
    }

    /** 当前在册密钥数量（含过期/禁用，供健康/调试查看）。 */
    public int size() {
        return byHash.size();
    }
}
