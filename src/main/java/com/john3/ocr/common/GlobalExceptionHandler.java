package com.john3.ocr.common;

import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartException;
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

    /**
     * multipart 解析失败（缺 boundary、临时文件无法创建等）。
     * <p>
     * 这类是「请求本身有问题」，不是服务故障；若不单独接住会落到下面的兜底方法被错报成 500，
     * 让排查方向完全跑偏。{@link MaxUploadSizeExceededException} 是其子类，仍走上方的 413。
     */
    @ExceptionHandler(MultipartException.class)
    public ResponseEntity<ErrorResponse> handleMultipart(MultipartException ex,
                                                         HttpServletRequest request) {
        log.warn("multipart 解析失败 contentType={} msg={}", request.getContentType(), ex.getMessage());
        ErrorResponse body = new ErrorResponse(ErrorCode.BAD_REQUEST.getCode(),
                "multipart 解析失败：" + ex.getMessage(), RequestContext.resolveFrom(request));
        return ResponseEntity.badRequest().body(body);
    }

    /**
     * Content-Type 与接口声明不符（例如接口只收 multipart/form-data，客户端却发 JSON）。
     */
    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    public ResponseEntity<ErrorResponse> handleUnsupportedMediaType(
            HttpMediaTypeNotSupportedException ex, HttpServletRequest request) {
        log.warn("Content-Type 不支持 contentType={} msg={}", request.getContentType(), ex.getMessage());
        ErrorResponse body = new ErrorResponse(ErrorCode.UNSUPPORTED_MEDIA_TYPE.getCode(),
                "请求 Content-Type 不支持，该接口需使用 multipart/form-data",
                RequestContext.resolveFrom(request));
        return ResponseEntity.status(HttpStatus.UNSUPPORTED_MEDIA_TYPE).body(body);
    }

    /**
     * 请求方法不匹配（例如该用 POST 却发了 GET）。
     */
    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<ErrorResponse> handleMethodNotAllowed(
            HttpRequestMethodNotSupportedException ex, HttpServletRequest request) {
        log.warn("请求方法不支持 method={} msg={}", request.getMethod(), ex.getMessage());
        ErrorResponse body = new ErrorResponse(ErrorCode.METHOD_NOT_ALLOWED.getCode(),
                "不支持的请求方法: " + request.getMethod(), RequestContext.resolveFrom(request));
        return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED).body(body);
    }

    /**
     * 异步任务队列已满（{@code ocr.task.queue-capacity}）：属于容量问题，返回 503 让调用方退避重试，
     * 而不是 500 让调用方以为服务写坏了。
     */
    @ExceptionHandler(TaskRejectedException.class)
    public ResponseEntity<ErrorResponse> handleTaskRejected(TaskRejectedException ex,
                                                            HttpServletRequest request) {
        log.warn("任务队列已满，拒绝受理: {}", ex.getMessage());
        ErrorResponse body = new ErrorResponse(ErrorCode.SERVICE_BUSY.getCode(),
                "识别任务队列已满，请稍后重试或调大 ocr.task.queue-capacity",
                RequestContext.resolveFrom(request));
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(body);
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ErrorResponse> handleUnexpected(Exception ex, HttpServletRequest request) {
        log.error("未处理异常 requestId={}", RequestContext.resolveFrom(request), ex);
        ErrorResponse body = new ErrorResponse(ErrorCode.INTERNAL_ERROR.getCode(),
                "服务内部异常，请携带 requestId 联系管理员", RequestContext.resolveFrom(request));
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(body);
    }
}
