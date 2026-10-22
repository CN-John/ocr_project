package com.john3.ocr.common;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * 失败响应体，与成功 Schema 的 code/msg/requestId 字段保持一致。
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public class ErrorResponse {

    private String code;
    private String msg;
    private String requestId;

    public ErrorResponse() {
    }

    public ErrorResponse(String code, String msg, String requestId) {
        this.code = code;
        this.msg = msg;
        this.requestId = requestId;
    }

    public String getCode() {
        return code;
    }

    public void setCode(String code) {
        this.code = code;
    }

    public String getMsg() {
        return msg;
    }

    public void setMsg(String msg) {
        this.msg = msg;
    }

    public String getRequestId() {
        return requestId;
    }

    public void setRequestId(String requestId) {
        this.requestId = requestId;
    }
}
