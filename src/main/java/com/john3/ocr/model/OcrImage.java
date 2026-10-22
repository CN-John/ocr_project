package com.john3.ocr.model;

/**
 * 预处理后的单页图片，引擎只接受该对象。
 */
public class OcrImage {

    private final byte[] data;
    private final String mimeType;
    private final int width;
    private final int height;
    private final int pageNo;
    private final String sourceName;

    public OcrImage(byte[] data, String mimeType, int width, int height, int pageNo, String sourceName) {
        this.data = data;
        this.mimeType = mimeType;
        this.width = width;
        this.height = height;
        this.pageNo = pageNo;
        this.sourceName = sourceName;
    }

    public byte[] getData() {
        return data;
    }

    public String getMimeType() {
        return mimeType;
    }

    public int getWidth() {
        return width;
    }

    public int getHeight() {
        return height;
    }

    public int getPageNo() {
        return pageNo;
    }

    public String getSourceName() {
        return sourceName;
    }
}
