package com.john3.ocr.model;

import java.util.ArrayList;
import java.util.List;

/**
 * 表格结构结果（通用原始结果的一部分，不做业务解释）。
 */
public class TableResult {

    private int rows;
    private int cols;
    private List<List<String>> cells = new ArrayList<>();
    private BoundingBox box;
    private double confidence;

    public TableResult() {
    }

    public TableResult(int rows, int cols, List<List<String>> cells, BoundingBox box, double confidence) {
        this.rows = rows;
        this.cols = cols;
        this.cells = cells;
        this.box = box;
        this.confidence = confidence;
    }

    public int getRows() {
        return rows;
    }

    public void setRows(int rows) {
        this.rows = rows;
    }

    public int getCols() {
        return cols;
    }

    public void setCols(int cols) {
        this.cols = cols;
    }

    public List<List<String>> getCells() {
        return cells;
    }

    public void setCells(List<List<String>> cells) {
        this.cells = cells;
    }

    public BoundingBox getBox() {
        return box;
    }

    public void setBox(BoundingBox box) {
        this.box = box;
    }

    public double getConfidence() {
        return confidence;
    }

    public void setConfidence(double confidence) {
        this.confidence = confidence;
    }

    /**
     * 转成 Markdown，调用方可直接展示。
     */
    public String toMarkdown() {
        if (cells == null || cells.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < cells.size(); i++) {
            List<String> row = cells.get(i);
            sb.append('|');
            for (String cell : row) {
                sb.append(' ').append(cell == null ? "" : cell.replace("|", "/")).append(" |");
            }
            sb.append('\n');
            if (i == 0) {
                sb.append('|');
                for (int c = 0; c < row.size(); c++) {
                    sb.append(" --- |");
                }
                sb.append('\n');
            }
        }
        return sb.toString();
    }
}
