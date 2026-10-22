package com.john3.ocr.parser;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 解析层参数：只影响“如何抽取”，不承载业务规则。
 */
public class ParseOptions {

    private double minConfidence = 0.0;
    private Map<String, Object> extra = new LinkedHashMap<>();

    public static ParseOptions defaults() {
        return new ParseOptions();
    }

    public double getMinConfidence() {
        return minConfidence;
    }

    public ParseOptions setMinConfidence(double minConfidence) {
        this.minConfidence = minConfidence;
        return this;
    }

    public Map<String, Object> getExtra() {
        return extra;
    }

    public ParseOptions setExtra(Map<String, Object> extra) {
        this.extra = extra == null ? new LinkedHashMap<>() : extra;
        return this;
    }
}
