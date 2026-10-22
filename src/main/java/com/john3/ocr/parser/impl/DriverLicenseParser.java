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
 * 机动车驾驶证：准驾车型、档案编号、有效期限为该类型特有字段。
 */
@Component
public class DriverLicenseParser extends AbstractParser {

    private static final String[] STOP_LABELS = {
            "姓名", "性别", "国籍", "住址", "出生日期", "初次领证日期", "准驾车型",
            "有效期限", "档案编号", "证号", "发证机关"
    };

    @Override
    public String docType() {
        return DocTypes.DRIVER_LICENSE;
    }

    @Override
    public List<String> aliases() {
        return List.of("驾驶证", "driving_license");
    }

    @Override
    public Map<String, Object> parse(RawOcrResult raw, ParseOptions options) {
        return parseBestPage(raw, options, (layout, page) -> {
            Map<String, Object> fields = fields();
            put(fields, "name", FieldUtils.clean(layout.valueAfterLabel("姓名")));
            put(fields, "gender", FieldUtils.clean(layout.valueAfterLabel("性别")));
            put(fields, "nationality", FieldUtils.clean(layout.valueAfterLabel("国籍")));
            put(fields, "address", layout.valueWithContinuation("住址", 2, STOP_LABELS));
            put(fields, "birthDate", FieldUtils.normalizeDate(layout.valueAfterLabel("出生日期")));
            put(fields, "firstIssueDate", FieldUtils.normalizeDate(
                    layout.valueAfterLabel("初次领证日期")));
            put(fields, "licenseClass", FieldUtils.clean(
                    layout.valueAfterLabel("准驾车型")));
            put(fields, "validPeriod", FieldUtils.clean(layout.valueAfterLabel("有效期限")));
            put(fields, "licenseNumber", FieldUtils.clean(
                    layout.valueAfterLabel("档案编号", "档案号")));
            put(fields, "idNumber", idNumber(layout));
            put(fields, "issuingAuthority", FieldUtils.clean(
                    layout.valueAfterLabel("发证机关")));
            return fields;
        });
    }

    private String idNumber(DocLayout layout) {
        for (String candidate : layout.allRegex("\\d{17}[\\dXx]")) {
            if (FieldUtils.isValidIdCard(candidate)) {
                return candidate.toUpperCase();
            }
        }
        String labeled = FieldUtils.norm(layout.valueAfterLabel("证号", "身份证号", "身份证明号码"));
        return labeled.matches("\\d{17}[\\dXx]") ? labeled.toUpperCase() : FieldUtils.clean(labeled);
    }
}
