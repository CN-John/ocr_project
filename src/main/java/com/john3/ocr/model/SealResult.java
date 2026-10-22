package com.john3.ocr.model;

/**
 * 印章检测/识别结果。印章文本常为弧形排版，text 可能为极坐标展开后的拼接结果。
 */
public class SealResult {

    private String text;
    /** round / oval / square / unknown */
    private String shape = "unknown";
    private double confidence;
    private BoundingBox box;

    public SealResult() {
    }

    public SealResult(String text, String shape, double confidence, BoundingBox box) {
        this.text = text;
        this.shape = shape;
        this.confidence = confidence;
        this.box = box;
    }

    public String getText() {
        return text;
    }

    public void setText(String text) {
        this.text = text;
    }

    public String getShape() {
        return shape;
    }

    public void setShape(String shape) {
        this.shape = shape;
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
