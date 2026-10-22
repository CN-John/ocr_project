package com.john3.ocr.classify;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * auto 分类结果：docType + 置信度 + 各类型得分（便于排查误判）。
 */
public class Classification {

    private final String docType;
    private final double confidence;
    private final Map<String, Double> scores;
    private final String reason;

    public Classification(String docType, double confidence, Map<String, Double> scores, String reason) {
        this.docType = docType;
        this.confidence = confidence;
        this.scores = Collections.unmodifiableMap(new LinkedHashMap<>(scores));
        this.reason = reason;
    }

    public static Classification of(String docType, double confidence) {
        return new Classification(docType, confidence, new LinkedHashMap<>(), "explicit");
    }

    public String getDocType() {
        return docType;
    }

    public double getConfidence() {
        return confidence;
    }

    public Map<String, Double> getScores() {
        return scores;
    }

    public String getReason() {
        return reason;
    }
}
