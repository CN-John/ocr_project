package com.john3.ocr.common;

import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

/**
 * 统一异常出口：任何异常都按 code/msg/requestId 结构返回，不泄露堆栈。
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(OcrException.class)
    public ResponseEntity<ErrorResponse> handleOcr(OcrException ex, HttpServletRequest request) {
        log.warn("业务异常 code={} msg={}", ex.getErrorCode().getCode(), ex.getMessage());
        ErrorResponse body = new ErrorResponse(
                ex.getErrorCode().getCode(), ex.getMessage(), RequestContext.resolveFrom(request));
        return ResponseEntity.status(ex.getHttpStatus()).body(body);
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<ErrorResponse> handleTooLarge(MaxUploadSizeExceededException ex,
                                                        HttpServletRequest request) {
        ErrorResponse body = new ErrorResponse(ErrorCode.PAYLOAD_TOO_LARGE.getCode(),
                "上传文件超出大小限制", RequestContext.resolveFrom(request));
        return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE).body(body);
    }

    @ExceptionHandler({MissingServletRequestPartException.class,
            MissingServletRequestParameterException.class,
            IllegalArgumentException.class})
    public ResponseEntity<ErrorResponse> handleBadRequest(Exception ex, HttpServletRequest request) {
        log.warn("请求参数异常: {}", ex.getMessage());
        ErrorResponse body = new ErrorResponse(ErrorCode.BAD_REQUEST.getCode(),
                ex.getMessage() == null ? ErrorCode.BAD_REQUEST.getDefaultMsg() : ex.getMessage(),
                RequestContext.resolveFrom(request));
        return ResponseEntity.badRequest().body(body);
    }

    /**
     * 静态资源不存在：浏览器自动请求的 favicon.ico、Chrome DevTools 的
     * {@code /.well-known/appspecific/com.chrome.devtools.json}，以及调用方输错的静态路径。
     * <p>
     * 这类请求属于 404，不是服务故障，因此不打 ERROR 与堆栈（否则每个浏览器标签页都会刷一条）。
     */
    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<ErrorResponse> handleNoResource(NoResourceFoundException ex,
                                                          HttpServletRequest request) {
        String path = request.getRequestURI();
        if (log.isDebugEnabled()) {
            log.debug("资源不存在 path={}", path);
        }
        ErrorResponse body = new ErrorResponse(ErrorCode.NOT_FOUND.getCode(),
                "资源不存在: " + path, RequestContext.resolveFrom(request));
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(body);
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ErrorResponse> handleUnexpected(Exception ex, HttpServletRequest request) {
        log.error("未处理异常 requestId={}", RequestContext.resolveFrom(request), ex);
        ErrorResponse body = new ErrorResponse(ErrorCode.INTERNAL_ERROR.getCode(),
                "服务内部异常，请携带 requestId 联系管理员", RequestContext.resolveFrom(request));
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(body);
    }
}
