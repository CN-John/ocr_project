package com.john3.ocr.engine;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 引擎调用参数，由解析层/服务层按文档类型生成。
 */
public class EngineOptions {

    private String language = "ch";
    private boolean returnBoxes = true;
    private boolean enableTable = true;
    private boolean enableSeal = false;
    private double minConfidence = 0.0;
    private Map<String, Object> extra = new LinkedHashMap<>();

    public static EngineOptions defaults() {
        return new EngineOptions();
    }

    public String getLanguage() {
        return language;
    }

    public EngineOptions setLanguage(String language) {
        this.language = language;
        return this;
    }

    public boolean isReturnBoxes() {
        return returnBoxes;
    }

    public EngineOptions setReturnBoxes(boolean returnBoxes) {
        this.returnBoxes = returnBoxes;
        return this;
    }

    public boolean isEnableTable() {
        return enableTable;
    }

    public EngineOptions setEnableTable(boolean enableTable) {
        this.enableTable = enableTable;
        return this;
    }

    public boolean isEnableSeal() {
        return enableSeal;
    }

    public EngineOptions setEnableSeal(boolean enableSeal) {
        this.enableSeal = enableSeal;
        return this;
    }

    public double getMinConfidence() {
        return minConfidence;
    }

    public EngineOptions setMinConfidence(double minConfidence) {
        this.minConfidence = minConfidence;
        return this;
    }

    public Map<String, Object> getExtra() {
        return extra;
    }

    public EngineOptions setExtra(Map<String, Object> extra) {
        this.extra = extra == null ? new LinkedHashMap<>() : extra;
        return this;
    }
}
