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
import java.security.MessageDigest;
import java.util.List;

/**
 * 接入层鉴权：X-Api-Key 静态密钥校验。默认关闭，私有化部署可开启。
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 20)
public class ApiKeyFilter extends OncePerRequestFilter {

    private static final String HEADER = "X-Api-Key";

    private final OcrProperties properties;
    private final ObjectMapper objectMapper;

    public ApiKeyFilter(OcrProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        if (!properties.getSecurity().isEnabled()) {
            return true;
        }
        String path = request.getRequestURI();
        return !path.startsWith("/api/") || path.equals("/api/v1/ocr/health");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String provided = request.getHeader(HEADER);
        if (!matches(provided)) {
            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            response.setCharacterEncoding(StandardCharsets.UTF_8.name());
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            ErrorResponse body = new ErrorResponse(ErrorCode.UNAUTHORIZED.getCode(),
                    "缺少或错误的 X-Api-Key", RequestContext.resolveFrom(request));
            response.getWriter().write(objectMapper.writeValueAsString(body));
            return;
        }
        chain.doFilter(request, response);
    }

    private boolean matches(String provided) {
        if (provided == null) {
            return false;
        }
        List<String> keys = properties.getSecurity().getApiKeys();
        boolean ok = false;
        for (String key : keys) {
            if (key != null && constantTimeEquals(key, provided)) {
                ok = true;
            }
        }
        return ok;
    }

    private boolean constantTimeEquals(String a, String b) {
        return MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
    }
}
