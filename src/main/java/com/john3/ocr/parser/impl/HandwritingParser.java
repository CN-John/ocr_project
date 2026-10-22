package com.john3.ocr.parser.impl;

import com.john3.ocr.model.OcrWord;
import com.john3.ocr.model.RawOcrResult;
import com.john3.ocr.parser.DocTypes;
import com.john3.ocr.parser.ParseOptions;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/**
 * 手写体：引擎侧使用同一套识别流程，这里只补充质量指标，便于调用方判断是否需人工复核。
 */
@Component
public class HandwritingParser extends AbstractParser {

    @Override
    public String docType() {
        return DocTypes.HANDWRITING;
    }

    @Override
    public List<String> aliases() {
        return List.of("手写", "handwritten");
    }

    @Override
    public Map<String, Object> parse(RawOcrResult raw, ParseOptions options) {
        return parseBestPage(raw, options, (layout, page) -> {
            Map<String, Object> fields = fields();
            put(fields, "text", layout.text());
            fields.put("lineCount", layout.lineCount());
            fields.put("wordCount", page.getWords().size());
            fields.put("averageConfidence", round(averageConfidence(page.getWords())));
            fields.put("lowConfidenceWords", countLowConfidence(page.getWords()));
            return fields;
        });
    }

    private double averageConfidence(List<OcrWord> words) {
        if (words.isEmpty()) {
            return 0;
        }
        double sum = 0;
        for (OcrWord word : words) {
            sum += word.getConfidence();
        }
        return sum / words.size();
    }

    private int countLowConfidence(List<OcrWord> words) {
        int count = 0;
        for (OcrWord word : words) {
            if (word.getConfidence() < 0.8) {
                count++;
            }
        }
        return count;
    }

    private double round(double value) {
        return Math.round(value * 1000) / 1000.0;
    }
}
