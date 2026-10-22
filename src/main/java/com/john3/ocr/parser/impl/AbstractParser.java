package com.john3.ocr.parser.impl;

import com.john3.ocr.model.OcrWord;
import com.john3.ocr.model.PageResult;
import com.john3.ocr.model.RawOcrResult;
import com.john3.ocr.parser.DocParser;
import com.john3.ocr.parser.ParseOptions;
import com.john3.ocr.parser.support.DocLayout;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Parser 基类：逐页尝试抽取，取字段最完整的一页作为结果。
 * 多页文档（如 PDF 发票合集）不必关心页码，字段仍能命中。
 */
public abstract class AbstractParser implements DocParser {

    @FunctionalInterface
    protected interface PageExtractor {
        Map<String, Object> extract(DocLayout layout, PageResult page);
    }

    protected Map<String, Object> parseBestPage(RawOcrResult raw, ParseOptions options, PageExtractor extractor) {
        Map<String, Object> best = new LinkedHashMap<>();
        int bestScore = -1;
        for (PageResult page : raw.getPages()) {
            DocLayout layout = DocLayout.of(filter(page.getWords(), options));
            Map<String, Object> fields = extractor.extract(layout, page);
            int score = countFilled(fields);
            if (score > bestScore) {
                bestScore = score;
                best = fields;
            }
            if (score >= 5) {
                break;
            }
        }
        return best;
    }

    protected List<OcrWord> filter(List<OcrWord> words, ParseOptions options) {
        if (options == null || options.getMinConfidence() <= 0) {
            return words;
        }
        List<OcrWord> filtered = new ArrayList<>(words.size());
        for (OcrWord word : words) {
            if (word.getConfidence() >= options.getMinConfidence()) {
                filtered.add(word);
            }
        }
        return filtered;
    }

    protected static Map<String, Object> fields() {
        return new LinkedHashMap<>();
    }

    protected static void put(Map<String, Object> fields, String key, Object value) {
        if (value instanceof String) {
            String text = (String) value;
            if (text.isBlank()) {
                fields.put(key, null);
                return;
            }
        }
        fields.put(key, value);
    }

    protected static int countFilled(Map<String, Object> fields) {
        int count = 0;
        for (Object value : fields.values()) {
            if (value == null) {
                continue;
            }
            if (value instanceof String && ((String) value).isBlank()) {
                continue;
            }
            count++;
        }
        return count;
    }

    protected static String textOf(DocLayout layout, String... labels) {
        return layout.valueAfterLabel(labels);
    }
}
