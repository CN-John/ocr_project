package com.john3.ocr.parser.impl;

import com.john3.ocr.model.RawOcrResult;
import com.john3.ocr.parser.DocTypes;
import com.john3.ocr.parser.ParseOptions;
import com.john3.ocr.parser.support.DocLayout;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/**
 * 通用文本类型：不做字段语义抽取，返回纯文本，坐标与置信度仍在 pages[].words 中。
 */
@Component
public class DocumentTextParser extends AbstractParser {

    @Override
    public String docType() {
        return DocTypes.DOCUMENT_TEXT;
    }

    @Override
    public List<String> aliases() {
        return List.of("text", "general");
    }

    @Override
    public Map<String, Object> parse(RawOcrResult raw, ParseOptions options) {
        return parseBestPage(raw, options, (layout, page) -> {
            Map<String, Object> fields = fields();
            put(fields, "text", layout.text());
            fields.put("lineCount", layout.lineCount());
            fields.put("wordCount", page.getWords().size());
            return fields;
        });
    }
}
