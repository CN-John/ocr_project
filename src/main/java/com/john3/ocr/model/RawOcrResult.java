package com.john3.ocr.model;

import com.fasterxml.jackson.annotation.JsonIgnore;

import java.util.ArrayList;
import java.util.List;

/**
 * 引擎原始输出。解析层只依赖该对象，不感知具体引擎。
 */
public class RawOcrResult {

    private String engine;
    private List<PageResult> pages = new ArrayList<>();
    private long elapsedMs;
    /** 降级/局部失败提示，不进入 pages 结构 */
    @JsonIgnore
    private List<String> warnings = new ArrayList<>();

    public RawOcrResult() {
    }

    public String getEngine() {
        return engine;
    }

    public void setEngine(String engine) {
        this.engine = engine;
    }

    public List<PageResult> getPages() {
        return pages;
    }

    public void setPages(List<PageResult> pages) {
        this.pages = pages == null ? new ArrayList<>() : pages;
    }

    public long getElapsedMs() {
        return elapsedMs;
    }

    public void setElapsedMs(long elapsedMs) {
        this.elapsedMs = elapsedMs;
    }

    public List<String> getWarnings() {
        return warnings;
    }

    public void setWarnings(List<String> warnings) {
        this.warnings = warnings == null ? new ArrayList<>() : warnings;
    }

    public PageResult firstPage() {
        return pages.isEmpty() ? new PageResult(1) : pages.get(0);
    }
}
