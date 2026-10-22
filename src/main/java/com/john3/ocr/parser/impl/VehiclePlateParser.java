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

    /** 第 2 位被校正过的号牌，置信度封顶值：提示「值可信但原图需要复核」。 */
    private static final double REPAIRED_CONFIDENCE_CAP = 0.6;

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
        String bestWarning = null;
        for (int i = 0; i < raw.getPages().size(); i++) {
            DocLayout layout = DocLayout.of(filter(raw.getPages().get(i).getWords(), options));
            // 号牌自带的间隔号（川A·88888）会切断正则，先统一去掉再匹配
            String compact = FieldUtils.stripPlateSeparators(layout.compactText());
            for (String candidate : FieldUtils.extractAll(compact, FieldUtils.PLATE_SCAN_REGEX)) {
                // 第 2 位是数字 0 时按公安专段「O 牌」校正：鲁05N555 → 鲁O5N555
                String plate = FieldUtils.repairPlateSecondDigit(candidate);
                if (!FieldUtils.isValidPlate(plate)) {
                    continue;
                }
                boolean repaired = !plate.equals(candidate);
                double confidence = confidenceOf(layout, candidate);
                if (repaired) {
                    // 校正过就不能沿用 OCR 原置信度，压低以提示复核
                    confidence = Math.min(confidence, REPAIRED_CONFIDENCE_CAP);
                }
                if (confidence > bestConfidence) {
                    bestConfidence = confidence;
                    Map<String, Object> fields = fields();
                    put(fields, "plateNumber", plate);
                    fields.put("confidence", Math.round(confidence * 1000) / 1000.0);
                    best = fields;
                    bestWarning = repaired
                            ? "号牌第 2 位识别为数字 0，已按公安专段「O 牌」校正为 " + plate
                            + "（OCR 原文 " + candidate + "），请人工复核"
                            : null;
                }
            }
        }
        if (bestWarning != null && options != null) {
            options.warn(bestWarning);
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
