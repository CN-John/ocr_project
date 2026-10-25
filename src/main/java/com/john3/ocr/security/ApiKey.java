package com.john3.ocr.security;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.HexFormat;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 一个完整的 API Key：既承载「身份/状态」也承载「限额」。
 *
 * <p>设计要点：
 * <ul>
 *   <li>内存里只存 <b>SHA-256 哈希</b>，不保存明文，校验时同样对入参做哈希后做常数时间比较，
 *       即使内存被 dump 也拿不到可用密钥；</li>
 *   <li>{@code permitsPerSecond <= 0} / {@code burst <= 0} 表示「沿用全局默认限额」；</li>
 *   <li>{@code dailyQuota <= 0} 表示不限制每日调用次数；</li>
 *   <li>支持按 key 设置过期时间；过期的 key 在 {@link #resolve} 阶段即被拒绝；</li>
 *   <li>{@code usageToday} 按自然日重置，用于「以限制调用」的硬配额。</li>
 * </ul>
 */
public class ApiKey {

    private final String id;
    private final String keyHash;
    private final String name;
    private volatile boolean enabled;
    private final double permitsPerSecond;
    private final int burst;
    private final long dailyQuota;
    private final Instant createdAt;
    private final Instant expiresAt;
    private volatile Instant lastUsedAt;
    private final AtomicLong usageToday = new AtomicLong(0);
    private volatile LocalDate usageDate;
    /** 仅 create 时短暂持有明文，取走即清空；存量/配置密钥永不出现。 */
    private volatile String rawKeyOnce;

    public ApiKey(String id, String keyHash, String name, boolean enabled,
                  double permitsPerSecond, int burst, long dailyQuota,
                  Instant createdAt, Instant expiresAt) {
        this.id = id;
        this.keyHash = keyHash;
        this.name = name;
        this.enabled = enabled;
        this.permitsPerSecond = permitsPerSecond;
        this.burst = burst;
        this.dailyQuota = dailyQuota;
        this.createdAt = createdAt;
        this.expiresAt = expiresAt;
    }

    /** 对明文密钥做 SHA-256，返回十六进制串。 */
    public static String hashKey(String rawKey) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] h = md.digest(rawKey.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(h);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }

    /** 生成一个高熵明文密钥，形如 {@code ocr_<48 hex>}。 */
    public static String generateRawKey() {
        byte[] b = new byte[24];
        new SecureRandom().nextBytes(b);
        return "ocr_" + HexFormat.of().formatHex(b);
    }

    /** 由哈希派生稳定的内部 id（仅用于展示与管理，不参与鉴权）。 */
    public static String idFromHash(String hash) {
        return "key_" + hash.substring(0, Math.min(8, hash.length()));
    }

    /** 解析可选的过期时间：支持日期（当天 0 点）或日期时间。 */
    public static Instant parseExpires(String s) {
        if (s == null || s.isBlank()) {
            return null;
        }
        try {
            return LocalDateTime.parse(s, DateTimeFormatter.ISO_LOCAL_DATE_TIME)
                    .atZone(ZoneId.systemDefault()).toInstant();
        } catch (Exception ignored) {
            // 退化成纯日期
            return LocalDate.parse(s, DateTimeFormatter.ISO_LOCAL_DATE)
                    .atStartOfDay(ZoneId.systemDefault()).toInstant();
        }
    }

    private synchronized void resetIfNewDay() {
        LocalDate today = LocalDate.now();
        if (usageDate == null || !usageDate.equals(today)) {
            usageToday.set(0);
            usageDate = today;
        }
    }

    /** 消耗一次每日配额；不足或超额返回 false。无配额限制时恒返回 true。 */
    public synchronized boolean tryConsumeQuota() {
        if (dailyQuota <= 0) {
            return true;
        }
        resetIfNewDay();
        if (usageToday.get() >= dailyQuota) {
            return false;
        }
        usageToday.incrementAndGet();
        return true;
    }

    /** 当前自然日的已用次数（用于管理接口展示，按天重置）。 */
    public long currentUsage() {
        synchronized (this) {
            resetIfNewDay();
            return usageToday.get();
        }
    }

    public boolean isExpired(Instant now) {
        return expiresAt != null && now.isAfter(expiresAt);
    }

    public double effectiveQps(double globalQps) {
        return permitsPerSecond > 0 ? permitsPerSecond : globalQps;
    }

    public int effectiveBurst(int globalBurst) {
        return burst > 0 ? burst : globalBurst;
    }

    public void touch(Instant now) {
        this.lastUsedAt = now;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public void setRawKeyOnce(String raw) {
        this.rawKeyOnce = raw;
    }

    /** 取走一次性明文（创建接口返回给调用方后清空）。 */
    public String getAndClearRawKey() {
        String r = rawKeyOnce;
        rawKeyOnce = null;
        return r;
    }

    public String getId() {
        return id;
    }

    public String getKeyHash() {
        return keyHash;
    }

    public String getName() {
        return name;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public double getPermitsPerSecond() {
        return permitsPerSecond;
    }

    public int getBurst() {
        return burst;
    }

    public long getDailyQuota() {
        return dailyQuota;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getExpiresAt() {
        return expiresAt;
    }

    public Instant getLastUsedAt() {
        return lastUsedAt;
    }
}
