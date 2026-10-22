package com.john3.ocr.common;

/**
 * 对外错误码。成功码按设计文档使用字符串 "200"。
 */
public enum ErrorCode {

    OK("200", "success"),
    BAD_REQUEST("400", "请求参数不合法"),
    UNAUTHORIZED("401", "鉴权失败"),
    NOT_FOUND("404", "资源不存在"),
    METHOD_NOT_ALLOWED("405", "不支持的请求方法"),
    PAYLOAD_TOO_LARGE("413", "文件超出大小限制"),
    UNSUPPORTED_MEDIA_TYPE("415", "不支持的文件类型"),
    UNSUPPORTED_DOC_TYPE("422", "不支持的文档类型"),
    RATE_LIMITED("429", "请求过于频繁"),
    SERVICE_BUSY("503", "服务繁忙，请稍后重试"),
    ENGINE_ERROR("500", "识别引擎调用失败"),
    INTERNAL_ERROR("500", "服务内部异常");

    private final String code;
    private final String defaultMsg;

    ErrorCode(String code, String defaultMsg) {
        this.code = code;
        this.defaultMsg = defaultMsg;
    }

    public String getCode() {
        return code;
    }

    public String getDefaultMsg() {
        return defaultMsg;
    }
}
