package com.john3.ocr.parser.support;

import com.john3.ocr.model.BoundingBox;
import com.john3.ocr.model.OcrWord;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 文本行：同一水平带内的文字块，按 x 排序。
 */
public class DocLine {

    private final List<OcrWord> words;
    private final BoundingBox box;

    public DocLine(List<OcrWord> words) {
        List<OcrWord> sorted = new ArrayList<>(words);
        sorted.sort(Comparator.comparingInt((OcrWord w) -> w.getBox() == null ? 0 : w.getBox().getX1()));
        this.words = sorted;
        BoundingBox union = null;
        for (OcrWord word : sorted) {
            if (word.getBox() == null) {
                continue;
            }
            union = union == null ? word.getBox() : union.union(word.getBox());
        }
        this.box = union == null ? new BoundingBox() : union;
    }

    public List<OcrWord> getWords() {
        return words;
    }

    public BoundingBox getBox() {
        return box;
    }

    public int getHeight() {
        return Math.max(1, box.height());
    }

    public String text() {
        List<String> parts = new ArrayList<>();
        for (OcrWord word : words) {
            parts.add(word.getText());
        }
        return FieldUtils.smartJoin(parts);
    }

    public String compact() {
        return FieldUtils.norm(text());
    }

    public double averageConfidence() {
        if (words.isEmpty()) {
            return 0;
        }
        double sum = 0;
        for (OcrWord word : words) {
            sum += word.getConfidence();
        }
        return sum / words.size();
    }

    public boolean contains(String label) {
        if (label == null) {
            return false;
        }
        for (OcrWord word : words) {
            if (FieldUtils.norm(word.getText()).contains(label)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public String toString() {
        return text();
    }
}
