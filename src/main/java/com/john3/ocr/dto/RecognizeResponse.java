package com.john3.ocr.dto;

import com.john3.ocr.model.PageResult;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 统一返回结构（设计文档 §4.2）。
 * 通用原始结果 pages 与类型化字段 fields 并存，调用方可任选其一消费。
 */
public class RecognizeResponse {

    private String code = "200";
    private String msg = "success";
    private String requestId;
    private String docType;
    private String engine;
    private int pageCount;
    private List<PageResult> pages = new ArrayList<>();
    private Map<String, Object> fields = new LinkedHashMap<>();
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

    public List<PageResult> getPages() {
        return pages;
    }

    public void setPages(List<PageResult> pages) {
        this.pages = pages == null ? new ArrayList<>() : pages;
    }

    public Map<String, Object> getFields() {
        return fields;
    }

    public void setFields(Map<String, Object> fields) {
        this.fields = fields == null ? new LinkedHashMap<>() : fields;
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
