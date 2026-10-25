package com.john3.ocr.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.john3.ocr.common.ErrorCode;
import com.john3.ocr.common.ErrorResponse;
import com.john3.ocr.common.RequestContext;
import com.john3.ocr.config.OcrProperties;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;

/**
 * 接入层鉴权：校验 {@code X-Api-Key} 是否命中启用的密钥（经 {@link ApiKeyStore} 按哈希比对）。
 * 默认关闭，私有化部署可开启。
 *
 * <p>校验通过后，把解析出的 {@link ApiKey} 写入请求属性 {@link #ATTR_API_KEY}，
 * 下游的 {@link RateLimitInterceptor} 据此施加<b>逐键</b>限流与每日配额。</p>
 *
 * <p>不拦截：未开启、非 {@code /api/} 路径、健康检查、以及管理接口（管理接口由
 * {@link AdminKeyFilter} 单独保护）。</p>
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 20)
public class ApiKeyFilter extends OncePerRequestFilter {

    /** 解析后的 {@link ApiKey} 在请求属性中的键，供限流拦截器读取。 */
    public static final String ATTR_API_KEY = "ocr.resolvedApiKey";

    private static final String HEADER = "X-Api-Key";

    private final OcrProperties properties;
    private final ApiKeyStore apiKeyStore;
    private final ObjectMapper objectMapper;

    public ApiKeyFilter(OcrProperties properties, ApiKeyStore apiKeyStore, ObjectMapper objectMapper) {
        this.properties = properties;
        this.apiKeyStore = apiKeyStore;
        this.objectMapper = objectMapper;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        if (!properties.getSecurity().isEnabled()) {
            return true;
        }
        String path = request.getRequestURI();
        if (path.startsWith("/api/v1/admin/")) {
            return true; // 管理接口由 AdminKeyFilter 保护
        }
        return !path.startsWith("/api/") || path.equals("/api/v1/ocr/health");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String provided = request.getHeader(HEADER);
        ApiKey resolved = apiKeyStore.resolve(provided);
        if (resolved == null) {
            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            response.setCharacterEncoding(StandardCharsets.UTF_8.name());
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            ErrorResponse body = new ErrorResponse(ErrorCode.UNAUTHORIZED.getCode(),
                    "无效或已过期的 X-Api-Key", RequestContext.resolveFrom(request));
            response.getWriter().write(objectMapper.writeValueAsString(body));
            return;
        }
        resolved.touch(Instant.now());
        request.setAttribute(ATTR_API_KEY, resolved);
        chain.doFilter(request, response);
    }
}
