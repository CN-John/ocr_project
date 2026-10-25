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

/**
 * 管理接口保护：仅作用于 {@code /api/v1/admin/**}。
 *
 * <p>当 {@code ocr.security.admin-key} 配置后，管理接口必须携带正确的 {@code X-Admin-Key}
 * （常数时间比较）。未配置时放行，便于本地开发；生产务必配置。</p>
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 25)
public class AdminKeyFilter extends OncePerRequestFilter {

    private static final String HEADER = "X-Admin-Key";

    private final OcrProperties properties;
    private final ObjectMapper objectMapper;

    public AdminKeyFilter(OcrProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI();
        if (!path.startsWith("/api/v1/admin/")) {
            return true;
        }
        String adminKey = properties.getSecurity().getAdminKey();
        return adminKey == null || adminKey.isBlank(); // 未配置 => 开发模式放行
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String provided = request.getHeader(HEADER);
        String expected = properties.getSecurity().getAdminKey();
        if (provided == null || !constantTimeEquals(provided, expected)) {
            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            response.setCharacterEncoding(StandardCharsets.UTF_8.name());
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            ErrorResponse body = new ErrorResponse(ErrorCode.UNAUTHORIZED.getCode(),
                    "管理接口需要正确的 X-Admin-Key", RequestContext.resolveFrom(request));
            response.getWriter().write(objectMapper.writeValueAsString(body));
            return;
        }
        chain.doFilter(request, response);
    }

    private boolean constantTimeEquals(String a, String b) {
        byte[] ab = a.getBytes(StandardCharsets.UTF_8);
        byte[] bb = b.getBytes(StandardCharsets.UTF_8);
        return MessageDigest.isEqual(ab, bb);
    }
}
