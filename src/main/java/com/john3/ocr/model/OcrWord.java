package com.john3.ocr.model;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * 识别层输出的最小单元：一段文本 + 置信度 + 位置。
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public class OcrWord {

    private String text;
    private double confidence;
    private BoundingBox box;

    public OcrWord() {
    }

    public OcrWord(String text, double confidence, BoundingBox box) {
        this.text = text;
        this.confidence = confidence;
        this.box = box;
    }

    public String getText() {
        return text;
    }

    public void setText(String text) {
        this.text = text;
    }

    public double getConfidence() {
        return confidence;
    }

    public void setConfidence(double confidence) {
        this.confidence = confidence;
    }

    public BoundingBox getBox() {
        return box;
    }

    public void setBox(BoundingBox box) {
        this.box = box;
    }
}
