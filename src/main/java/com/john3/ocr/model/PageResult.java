package com.john3.ocr.model;

import java.util.ArrayList;
import java.util.List;

/**
 * 单页识别结果：通用原始结果（文本/坐标/置信度 + 表格 + 印章）。
 */
public class PageResult {

    private int pageNo;
    private int width;
    private int height;
    private List<OcrWord> words = new ArrayList<>();
    private List<TableResult> tables = new ArrayList<>();
    private List<SealResult> seals = new ArrayList<>();

    public PageResult() {
    }

    public PageResult(int pageNo) {
        this.pageNo = pageNo;
    }

    public int getPageNo() {
        return pageNo;
    }

    public void setPageNo(int pageNo) {
        this.pageNo = pageNo;
    }

    public int getWidth() {
        return width;
    }

    public void setWidth(int width) {
        this.width = width;
    }

    public int getHeight() {
        return height;
    }

    public void setHeight(int height) {
        this.height = height;
    }

    public List<OcrWord> getWords() {
        return words;
    }

    public void setWords(List<OcrWord> words) {
        this.words = words == null ? new ArrayList<>() : words;
    }

    public List<TableResult> getTables() {
        return tables;
    }

    public void setTables(List<TableResult> tables) {
        this.tables = tables == null ? new ArrayList<>() : tables;
    }

    public List<SealResult> getSeals() {
        return seals;
    }

    public void setSeals(List<SealResult> seals) {
        this.seals = seals == null ? new ArrayList<>() : seals;
    }

    public String text() {
        StringBuilder sb = new StringBuilder();
        for (OcrWord word : words) {
            sb.append(word.getText() == null ? "" : word.getText()).append(' ');
        }
        return sb.toString().trim();
    }
}
