package com.john3.ocr.parser.impl;

import com.john3.ocr.model.OcrWord;
import com.john3.ocr.model.RawOcrResult;
import com.john3.ocr.parser.DocTypes;
import com.john3.ocr.parser.ParseOptions;
import com.john3.ocr.parser.support.DocLayout;
import com.john3.ocr.parser.support.FieldUtils;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/**
 * 车牌号：纯 LPR 场景。识别层给出候选文本，解析层用正则收敛并回填匹配框的置信度。
 */
@Component
public class VehiclePlateParser extends AbstractParser {

    private static final String PLATE_REGEX =
            "[京津沪渝冀豫云辽黑湘皖鲁新苏浙赣鄂桂甘晋蒙陕吉闽贵粤青藏川宁琼使领]"
                    + "[A-HJ-NP-Z][A-HJ-NP-Z0-9]{4,6}";

    @Override
    public String docType() {
        return DocTypes.VEHICLE_PLATE;
    }

    @Override
    public List<String> aliases() {
        return List.of("plate");
    }

    @Override
    public Map<String, Object> parse(RawOcrResult raw, ParseOptions options) {
        Map<String, Object> best = fields();
        double bestConfidence = -1;
        for (int i = 0; i < raw.getPages().size(); i++) {
            DocLayout layout = DocLayout.of(filter(raw.getPages().get(i).getWords(), options));
            // 号牌自带的间隔号（川A·88888）会切断正则，先统一去掉再匹配
            String compact = FieldUtils.stripPlateSeparators(layout.compactText());
            for (String candidate : FieldUtils.extractAll(compact, PLATE_REGEX)) {
                if (!FieldUtils.isValidPlate(candidate)) {
                    continue;
                }
                double confidence = confidenceOf(layout, candidate);
                if (confidence > bestConfidence) {
                    bestConfidence = confidence;
                    Map<String, Object> fields = fields();
                    put(fields, "plateNumber", candidate);
                    fields.put("confidence", Math.round(confidence * 1000) / 1000.0);
                    best = fields;
                }
            }
        }
        if (best.isEmpty()) {
            put(best, "plateNumber", null);
        }
        return best;
    }

    private double confidenceOf(DocLayout layout, String plate) {
        double best = 0;
        for (OcrWord word : layout.getWords()) {
            // 词框里同样带间隔号（川A·88888），归一化后才能与去符号的候选比对
            String text = FieldUtils.stripPlateSeparators(FieldUtils.norm(word.getText()));
            if (text.contains(plate)) {
                best = Math.max(best, word.getConfidence());
            }
        }
        return best == 0 ? 0.5 : best;
    }
}
