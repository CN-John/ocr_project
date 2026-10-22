package com.john3.ocr.classify;

import com.john3.ocr.model.PageResult;
import com.john3.ocr.model.RawOcrResult;
import com.john3.ocr.parser.DocTypes;
import com.john3.ocr.parser.support.DocLayout;
import com.john3.ocr.parser.support.FieldUtils;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 轻量文档类型分类器（设计文档 §4.3）：版面关键词 + 结构特征打分。
 * <p>
 * 刻意保持“轻”：只作为 docType 缺省时的路由建议，始终保留 words 供调用方自行判断；
 * 分类不确定时回落 document_text，而不是强行猜一个类型。
 */
@Component
public class DocTypeClassifier {

    private static final double MIN_SCORE = 3.0;

    private static final List<Rule> RULES = new ArrayList<>();

    static {
        add(DocTypes.BUSINESS_LICENSE, 6, "营业执照");
        add(DocTypes.BUSINESS_LICENSE, 4, "统一社会信用代码");
        add(DocTypes.BUSINESS_LICENSE, 3, "经营范围");
        add(DocTypes.BUSINESS_LICENSE, 2, "法定代表人");
        add(DocTypes.BUSINESS_LICENSE, 2, "注册资本");
        add(DocTypes.BUSINESS_LICENSE, 2, "登记机关");

        add(DocTypes.ID_CARD, 5, "公民身份号码");
        add(DocTypes.ID_CARD, 4, "居民身份证");
        add(DocTypes.ID_CARD, 3, "签发机关");
        add(DocTypes.ID_CARD, 2, "有效期限");
        add(DocTypes.ID_CARD, 2, "民族");

        add(DocTypes.DRIVER_LICENSE, 6, "机动车驾驶证");
        add(DocTypes.DRIVER_LICENSE, 5, "准驾车型");
        add(DocTypes.DRIVER_LICENSE, 4, "初次领证日期");
        add(DocTypes.DRIVER_LICENSE, 2, "档案编号");

        add(DocTypes.VEHICLE_LICENSE, 6, "机动车行驶证");
        add(DocTypes.VEHICLE_LICENSE, 5, "车辆识别代号");
        add(DocTypes.VEHICLE_LICENSE, 4, "号牌号码");
        add(DocTypes.VEHICLE_LICENSE, 3, "发动机号码");
        add(DocTypes.VEHICLE_LICENSE, 2, "注册日期");

        add(DocTypes.INVOICE, 5, "发票代码");
        add(DocTypes.INVOICE, 5, "价税合计");
        add(DocTypes.INVOICE, 4, "发票号码");
        add(DocTypes.INVOICE, 3, "纳税人识别号");
        add(DocTypes.INVOICE, 2, "开票日期");

        add(DocTypes.BANK_CARD, 4, "储蓄卡");
        add(DocTypes.BANK_CARD, 4, "信用卡");
        add(DocTypes.BANK_CARD, 4, "借记卡");
        add(DocTypes.BANK_CARD, 3, "银行卡");

        add(DocTypes.SEAL, 4, "专用章");
        add(DocTypes.SEAL, 3, "公章");
        add(DocTypes.SEAL, 2, "印章");

        add(DocTypes.HANDWRITING, 2, "手写");
    }

    private static void add(String docType, double weight, String keyword) {
        RULES.add(new Rule(docType, weight, keyword));
    }

    public Classification classify(RawOcrResult raw) {
        StringBuilder textBuilder = new StringBuilder();
        int sealCount = 0;
        int tableCount = 0;
        for (PageResult page : raw.getPages()) {
            textBuilder.append(DocLayout.of(page.getWords()).compactText());
            sealCount += page.getSeals().size();
            tableCount += page.getTables().size();
        }
        String compact = textBuilder.toString();

        Map<String, Double> scores = new LinkedHashMap<>();
        for (Rule rule : RULES) {
            if (compact.contains(rule.keyword)) {
                scores.merge(rule.docType, rule.weight, Double::sum);
            }
        }

        if (sealCount > 0) {
            scores.merge(DocTypes.SEAL, 2.0 * Math.min(sealCount, 3), Double::sum);
        }
        if (tableCount > 0) {
            scores.merge(DocTypes.TABLE, 3.0 * Math.min(tableCount, 2), Double::sum);
        }
        if (containsPlate(compact)) {
            scores.merge(DocTypes.VEHICLE_PLATE, 6.0, Double::sum);
        }
        if (FieldUtils.findBankCardNumber(compact) != null) {
            scores.merge(DocTypes.BANK_CARD, 4.0, Double::sum);
        }

        String bestType = DocTypes.DOCUMENT_TEXT;
        double bestScore = 0;
        for (Map.Entry<String, Double> entry : scores.entrySet()) {
            if (entry.getValue() > bestScore) {
                bestScore = entry.getValue();
                bestType = entry.getKey();
            }
        }

        Map<String, Double> rounded = new LinkedHashMap<>();
        for (Map.Entry<String, Double> entry : scores.entrySet()) {
            rounded.put(entry.getKey(), Math.round(entry.getValue() * 10) / 10.0);
        }

        if (bestScore < MIN_SCORE) {
            return new Classification(DocTypes.DOCUMENT_TEXT, 0.5, rounded,
                    "关键词得分不足，回落通用文本");
        }
        double confidence = Math.min(0.95, 0.4 + bestScore / 25.0);
        return new Classification(bestType, Math.round(confidence * 1000) / 1000.0, rounded,
                "关键词得分 " + bestScore);
    }

    private boolean containsPlate(String compact) {
        // 号牌间隔号（川A·88888）会切断正则，先去掉分隔符号
        String text = FieldUtils.stripPlateSeparators(compact);
        for (String candidate : FieldUtils.extractAll(text,
                "[京津沪渝冀豫云辽黑湘皖鲁新苏浙赣鄂桂甘晋蒙陕吉闽贵粤青藏川宁琼使领][A-HJ-NP-Z][A-HJ-NP-Z0-9]{4,6}")) {
            if (FieldUtils.isValidPlate(candidate)) {
                return true;
            }
        }
        return false;
    }

    private static final class Rule {
        private final String docType;
        private final double weight;
        private final String keyword;

        private Rule(String docType, double weight, String keyword) {
            this.docType = docType;
            this.weight = weight;
            this.keyword = keyword;
        }
    }
}
