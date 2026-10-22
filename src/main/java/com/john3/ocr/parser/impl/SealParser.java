package com.john3.ocr.parser.impl;

import com.john3.ocr.model.PageResult;
import com.john3.ocr.model.RawOcrResult;
import com.john3.ocr.model.SealResult;
import com.john3.ocr.parser.DocTypes;
import com.john3.ocr.parser.ParseOptions;
import com.john3.ocr.parser.support.DocLine;
import com.john3.ocr.parser.support.DocLayout;
import com.john3.ocr.parser.support.FieldUtils;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 印章：优先消费引擎的印章检测结果（弧形排版已展开）；引擎不支持时退化为关键词召回。
 */
@Component
public class SealParser extends AbstractParser {

    private static final String[] SEAL_KEYWORDS = {
            "专用章", "公章", "合同章", "财务章", "发票章", "印章", "有限公司"
    };

    @Override
    public String docType() {
        return DocTypes.SEAL;
    }

    @Override
    public List<String> aliases() {
        return List.of("印章", "stamp");
    }

    @Override
    public Map<String, Object> parse(RawOcrResult raw, ParseOptions options) {
        Map<String, Object> fields = fields();
        List<String> sealTexts = new ArrayList<>();
        String shape = null;
        double bestConfidence = 0;
        int count = 0;

        for (PageResult page : raw.getPages()) {
            for (SealResult seal : page.getSeals()) {
                count++;
                if (FieldUtils.meaningful(seal.getText())) {
                    sealTexts.add(FieldUtils.toHalfWidth(seal.getText()).trim());
                }
                if (seal.getConfidence() > bestConfidence) {
                    bestConfidence = seal.getConfidence();
                    shape = seal.getShape();
                }
            }
        }

        if (count == 0) {
            for (PageResult page : raw.getPages()) {
                DocLayout layout = DocLayout.of(filter(page.getWords(), options));
                for (String keyword : SEAL_KEYWORDS) {
                    for (DocLine line : layout.getLines()) {
                        if (line.contains(keyword)) {
                            count++;
                            sealTexts.add(line.text());
                        }
                    }
                }
            }
            if (count > 0) {
                shape = "unknown";
            }
        }

        fields.put("hasSeal", count > 0);
        fields.put("sealCount", count);
        put(fields, "sealText", sealTexts.isEmpty() ? null : String.join(" | ", dedupe(sealTexts)));
        put(fields, "sealShape", shape);
        fields.put("sealConfidence", Math.round(bestConfidence * 1000) / 1000.0);
        return fields;
    }

    private List<String> dedupe(List<String> values) {
        List<String> result = new ArrayList<>();
        for (String value : values) {
            if (!result.contains(value)) {
                result.add(value);
            }
        }
        return result;
    }
}
