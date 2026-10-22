package com.john3.ocr.parser;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Consumer;

/**
 * 解析层参数：只影响“如何抽取”，不承载业务规则。
 */
public class ParseOptions {

    private double minConfidence = 0.0;
    private Map<String, Object> extra = new LinkedHashMap<>();
    /** 解析过程中需要告知调用方的提示（校正、降级等）写到这里，不影响抽取结果。 */
    private Consumer<String> warningSink;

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

    /** 设置提示收集器；传 null 表示不收集（单测里通常不需要）。 */
    public ParseOptions setWarningSink(Consumer<String> warningSink) {
        this.warningSink = warningSink;
        return this;
    }

    /** 记录一条提示。没有设置收集器时静默丢弃。 */
    public void warn(String message) {
        if (warningSink != null && message != null && !message.isBlank()) {
            warningSink.accept(message);
        }
    }
}
