package com.john3.ocr.model;

import com.fasterxml.jackson.annotation.JsonValue;

/**
 * 轴对齐矩形框，坐标原点为图片左上角，单位像素。
 * 序列化为 [x1, y1, x2, y2]，与设计文档 §4.2 一致。
 */
public class BoundingBox {

    private int x1;
    private int y1;
    private int x2;
    private int y2;

    public BoundingBox() {
    }

    public BoundingBox(int x1, int y1, int x2, int y2) {
        this.x1 = Math.min(x1, x2);
        this.y1 = Math.min(y1, y2);
        this.x2 = Math.max(x1, x2);
        this.y2 = Math.max(y1, y2);
    }

    public static BoundingBox of(int x1, int y1, int x2, int y2) {
        return new BoundingBox(x1, y1, x2, y2);
    }

    @JsonValue
    public int[] toArray() {
        return new int[]{x1, y1, x2, y2};
    }

    public int getX1() {
        return x1;
    }

    public void setX1(int x1) {
        this.x1 = x1;
    }

    public int getY1() {
        return y1;
    }

    public void setY1(int y1) {
        this.y1 = y1;
    }

    public int getX2() {
        return x2;
    }

    public void setX2(int x2) {
        this.x2 = x2;
    }

    public int getY2() {
        return y2;
    }

    public void setY2(int y2) {
        this.y2 = y2;
    }

    public int width() {
        return Math.max(0, x2 - x1);
    }

    public int height() {
        return Math.max(0, y2 - y1);
    }

    public int centerY() {
        return (y1 + y2) / 2;
    }

    public int centerX() {
        return (x1 + x2) / 2;
    }

    public boolean intersects(BoundingBox other) {
        return x1 <= other.x2 && other.x1 <= x2 && y1 <= other.y2 && other.y1 <= y2;
    }

    public BoundingBox union(BoundingBox other) {
        return new BoundingBox(Math.min(x1, other.x1), Math.min(y1, other.y1),
                Math.max(x2, other.x2), Math.max(y2, other.y2));
    }

    @Override
    public String toString() {
        return "[" + x1 + "," + y1 + "," + x2 + "," + y2 + "]";
    }
}
