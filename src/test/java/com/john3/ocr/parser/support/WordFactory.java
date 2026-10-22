package com.john3.ocr.parser.support;

import com.john3.ocr.model.BoundingBox;
import com.john3.ocr.model.OcrWord;
import com.john3.ocr.model.PageResult;
import com.john3.ocr.model.RawOcrResult;

import java.util.ArrayList;
import java.util.List;

/**
 * 测试用版面构造：一行文本 -> 若干水平排列的 word，行高 30、行距 50。
 */
public final class WordFactory {

    private WordFactory() {
    }

    public static RawOcrResult raw(String[]... lines) {
        RawOcrResult result = new RawOcrResult();
        result.setEngine("test");
        PageResult page = new PageResult(1);
        page.setWidth(1000);
        page.setHeight(1400);
        page.setWords(words(lines));
        result.getPages().add(page);
        return result;
    }

    public static PageResult page(String[]... lines) {
        PageResult page = new PageResult(1);
        page.setWidth(1000);
        page.setHeight(1400);
        page.setWords(words(lines));
        return page;
    }

    public static List<OcrWord> words(String[]... lines) {
        List<OcrWord> words = new ArrayList<>();
        int top = 20;
        for (String[] line : lines) {
            int left = 20;
            for (String text : line) {
                int width = Math.max(40, text.length() * 22);
                words.add(new OcrWord(text, 0.98,
                        new BoundingBox(left, top, left + width, top + 30)));
                left += width + 14;
            }
            top += 50;
        }
        return words;
    }

    public static String[] line(String... words) {
        return words;
    }
}
