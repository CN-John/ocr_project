package com.john3.ocr.security;

import com.john3.ocr.config.OcrProperties;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ApiKeyStoreTest {

    private OcrProperties securityWith(List<String> apiKeys,
                                       List<OcrProperties.ApiKeySpec> specs) {
        OcrProperties props = new OcrProperties();
        OcrProperties.Security sec = props.getSecurity();
        sec.setEnabled(true);
        if (apiKeys != null) {
            sec.setApiKeys(apiKeys);
        }
        if (specs != null) {
            sec.setKeySpecs(specs);
        }
        return props;
    }

    @Test
    void resolve_acceptsConfiguredPlainKey() {
        ApiKeyStore store = new ApiKeyStore(securityWith(List.of("ocr_demo123"), null));
        assertNotNull(store.resolve("ocr_demo123"));
        assertNull(store.resolve("wrong"));
        assertNull(store.resolve(null));
    }

    @Test
    void resolve_rejectsExpiredKey() {
        OcrProperties.ApiKeySpec spec = new OcrProperties.ApiKeySpec();
        spec.setKey("ocr_expired");
        spec.setName("old");
        spec.setExpiresAt("2000-01-01T00:00:00");
        ApiKeyStore store = new ApiKeyStore(securityWith(null, List.of(spec)));
        assertNull(store.resolve("ocr_expired"));
    }

    @Test
    void resolve_rejectsDisabledKey() {
        OcrProperties.ApiKeySpec spec = new OcrProperties.ApiKeySpec();
        spec.setKey("ocr_off");
        spec.setEnabled(false);
        ApiKeyStore store = new ApiKeyStore(securityWith(null, List.of(spec)));
        assertNull(store.resolve("ocr_off"));
    }

    @Test
    void create_returnsRawKeyOnceAndResolves() {
        ApiKeyStore store = new ApiKeyStore(securityWith(null, null));
        ApiKey created = store.create("svc", 5.0, 10, 0L, null);
        String raw = created.getAndClearRawKey();
        assertTrue(raw.startsWith("ocr_"));
        assertNull(created.getAndClearRawKey(), "明文只应返回一次");
        assertNotNull(store.resolve(raw), "用明文能解析回同一 key");
        assertEquals("svc", store.resolve(raw).getName());
    }

    @Test
    void quota_enforcedPerDay() {
        ApiKeyStore store = new ApiKeyStore(securityWith(null, null));
        ApiKey created = store.create("limited", 0.0, 0, 2L, null);
        assertTrue(created.tryConsumeQuota());
        assertTrue(created.tryConsumeQuota());
        assertFalse(created.tryConsumeQuota(), "超过每日配额后应被拒绝");
        assertEquals(2L, created.currentUsage());
    }

    @Test
    void revoke_removesKey() {
        ApiKeyStore store = new ApiKeyStore(securityWith(List.of("ocr_toberevoked"), null));
        String id = store.resolve("ocr_toberevoked").getId();
        assertTrue(store.revoke(id));
        assertNull(store.resolve("ocr_toberevoked"));
        assertFalse(store.revoke(id), "重复吊销返回 false");
    }

    @Test
    void effectiveLimits_fallbackToGlobal() {
        ApiKey key = new ApiKey("key_test", ApiKey.hashKey("ocr_x"),
                "t", true, 0, 0, 0, Instant.now(), null);
        assertEquals(20.0, key.effectiveQps(20.0));
        assertEquals(40, key.effectiveBurst(40));
        ApiKey limited = new ApiKey("key_test2", ApiKey.hashKey("ocr_y"),
                "t", true, 5.0, 12, 0, Instant.now(), null);
        assertEquals(5.0, limited.effectiveQps(20.0));
        assertEquals(12, limited.effectiveBurst(40));
    }
}
