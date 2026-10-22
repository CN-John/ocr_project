package com.john3.ocr.common;

/**
 * 业务异常：携带对外错误码与 HTTP 状态。
 */
public class OcrException extends RuntimeException {

    private final ErrorCode errorCode;
    private final int httpStatus;

    public OcrException(ErrorCode errorCode) {
        this(errorCode, errorCode.getDefaultMsg(), httpStatusOf(errorCode), null);
    }

    public OcrException(ErrorCode errorCode, String message) {
        this(errorCode, message, httpStatusOf(errorCode), null);
    }

    public OcrException(ErrorCode errorCode, String message, Throwable cause) {
        this(errorCode, message, httpStatusOf(errorCode), cause);
    }

    public OcrException(ErrorCode errorCode, String message, int httpStatus) {
        this(errorCode, message, httpStatus, null);
    }

    private OcrException(ErrorCode errorCode, String message, int httpStatus, Throwable cause) {
        super(message, cause);
        this.errorCode = errorCode;
        this.httpStatus = httpStatus;
    }

    private static int httpStatusOf(ErrorCode code) {
        switch (code) {
            case BAD_REQUEST:
            case UNSUPPORTED_DOC_TYPE:
                return 400;
            case UNAUTHORIZED:
                return 401;
            case NOT_FOUND:
                return 404;
            case METHOD_NOT_ALLOWED:
                return 405;
            case PAYLOAD_TOO_LARGE:
                return 413;
            case UNSUPPORTED_MEDIA_TYPE:
                return 415;
            case RATE_LIMITED:
                return 429;
            case SERVICE_BUSY:
                return 503;
            case OK:
                return 200;
            default:
                return 500;
        }
    }

    public ErrorCode getErrorCode() {
        return errorCode;
    }

    public int getHttpStatus() {
        return httpStatus;
    }
}
