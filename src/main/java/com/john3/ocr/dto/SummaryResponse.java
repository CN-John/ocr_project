package com.john3.ocr.dto;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 精简返回结构：只给业务真正要用的东西——类型判定、结构化字段、按阅读顺序拼接的纯文本。
 * <p>
 * 不含 words 明细、坐标、表格单元格、印章明细，响应体积通常只有完整结果的百分之几到三分之一，
 * 适合「只要结果、不要调试信息」的线上调用场景。
 */
public class SummaryResponse {

    private String code = "200";
    private String msg = "success";
    private String requestId;
    /** auto 模式下为分类后的真实类型。 */
    private String docType;
    private String engine;
    private int pageCount;
    /** 按 docType 抽取的结构化字段，未识别为 null。 */
    private Map<String, Object> fields = new LinkedHashMap<>();
    /** 按版面阅读顺序拼接的纯文本，多页之间空一行。 */
    private String text;
    private List<String> warnings = new ArrayList<>();
    /** 整次识别墙钟耗时，秒，保留两位小数。 */
    private double elapsedSeconds;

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

    public String getDocType() {
        return docType;
    }

    public void setDocType(String docType) {
        this.docType = docType;
    }

    public String getEngine() {
        return engine;
    }

    public void setEngine(String engine) {
        this.engine = engine;
    }

    public int getPageCount() {
        return pageCount;
    }

    public void setPageCount(int pageCount) {
        this.pageCount = pageCount;
    }

    public Map<String, Object> getFields() {
        return fields;
    }

    public void setFields(Map<String, Object> fields) {
        this.fields = fields == null ? new LinkedHashMap<>() : fields;
    }

    public String getText() {
        return text;
    }

    public void setText(String text) {
        this.text = text;
    }

    public List<String> getWarnings() {
        return warnings;
    }

    public void setWarnings(List<String> warnings) {
        this.warnings = warnings == null ? new ArrayList<>() : warnings;
    }

    public double getElapsedSeconds() {
        return elapsedSeconds;
    }

    public void setElapsedSeconds(double elapsedSeconds) {
        this.elapsedSeconds = elapsedSeconds;
    }
}
