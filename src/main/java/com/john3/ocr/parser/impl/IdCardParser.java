package com.john3.ocr.parser.impl;

import com.john3.ocr.model.RawOcrResult;
import com.john3.ocr.parser.DocTypes;
import com.john3.ocr.parser.ParseOptions;
import com.john3.ocr.parser.support.DocLayout;
import com.john3.ocr.parser.support.FieldUtils;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/**
 * 身份证（正/反面）：版式固定，按面分别抽取。
 * 正面为人像面（姓名/性别/民族/出生/住址/公民身份号码），反面为签发机关/有效期限。
 */
@Component
public class IdCardParser extends AbstractParser {

    private static final String[] STOP_LABELS = {
            "公民身份号码", "签发机关", "有效期限", "姓名", "性别", "民族", "出生", "住址"
    };

    @Override
    public String docType() {
        return DocTypes.ID_CARD;
    }

    @Override
    public List<String> aliases() {
        return List.of("身份证", "idcard");
    }

    @Override
    public Map<String, Object> parse(RawOcrResult raw, ParseOptions options) {
        return parseBestPage(raw, options, (layout, page) -> {
            Map<String, Object> fields = fields();
            String compact = layout.compactText();
            boolean back = compact.contains("签发机关") && !compact.contains("姓名");
            fields.put("side", back ? "back" : "front");

            if (back) {
                put(fields, "issuingAuthority", FieldUtils.clean(
                        layout.valueAfterLabel("签发机关", "签发机构")));
                put(fields, "validPeriod", FieldUtils.clean(
                        layout.valueAfterLabel("有效期限", "有效期")));
                return fields;
            }

            put(fields, "name", FieldUtils.clean(layout.valueAfterLabel("姓名")));
            put(fields, "gender", gender(layout));
            put(fields, "ethnicity", FieldUtils.clean(layout.valueAfterLabel("民族")));
            put(fields, "birthDate", FieldUtils.normalizeDate(layout.valueAfterLabel("出生", "出生日期")));
            put(fields, "address", layout.valueWithContinuation("住址", 2, STOP_LABELS));
            put(fields, "idNumber", idNumber(layout));
            return fields;
        });
    }

    private String gender(DocLayout layout) {
        String value = layout.valueAfterLabel("性别");
        if (value != null) {
            String normalized = FieldUtils.norm(value);
            if (normalized.contains("男")) {
                return "男";
            }
            if (normalized.contains("女")) {
                return "女";
            }
        }
        return FieldUtils.clean(value);
    }

    private String idNumber(DocLayout layout) {
        List<String> candidates = layout.allRegex("\\d{17}[\\dXx]");
        for (String candidate : candidates) {
            if (FieldUtils.isValidIdCard(candidate)) {
                return candidate.toUpperCase();
            }
        }
        String labeled = FieldUtils.norm(layout.valueAfterLabel("公民身份号码", "身份号码", "身份证号"));
        if (labeled.matches("\\d{17}[\\dXx]")) {
            return labeled.toUpperCase();
        }
        return candidates.isEmpty() ? null : candidates.get(0).toUpperCase();
    }
}
