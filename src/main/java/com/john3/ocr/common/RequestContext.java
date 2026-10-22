package com.john3.ocr.common;

import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.MDC;

/**
 * 请求链路标识：写入 MDC 与响应头，异常响应直接复用。
 */
public final class RequestContext {

    public static final String MDC_KEY = "requestId";
    public static final String HEADER = "X-Request-Id";

    private RequestContext() {
    }

    public static String currentRequestId() {
        String id = MDC.get(MDC_KEY);
        return id == null ? "req-unknown" : id;
    }

    public static String resolveFrom(HttpServletRequest request) {
        Object attr = request.getAttribute(MDC_KEY);
        if (attr instanceof String) {
            return (String) attr;
        }
        return currentRequestId();
    }
}
