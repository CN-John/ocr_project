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
import java.util.regex.Pattern;

/**
 * 营业执照：字段以「标签 + 右侧值」为主，经营范围/住所可能折行。
 * <p>这类证照是左右两栏排版（左栏名称/类型/法定代表人/经营范围，
 * 右栏注册资本/成立日期/营业期限/住所），且「名&nbsp;&nbsp;&nbsp;称」「类&nbsp;&nbsp;&nbsp;型」
 * 这种大字距标签经常被 OCR 拆成两个框，所以取值一律走 {@link DocLayout} 的
 * 跨词标签合并 + 同栏过滤能力，不在这里做行拼接。
 */
@Component
public class BusinessLicenseParser extends AbstractParser {

    private static final String[] STOP_LABELS = {
            "经营范围", "注册资本", "成立日期", "法定代表人", "登记机关", "营业期限",
            "住所", "经营场所", "类型", "统一社会信用代码", "名称", "经营范围"
    };

    /** 经营范围这类整段描述可能要占 8~10 行，给足行数再靠栏间距收住。 */
    private static final int SCOPE_MAX_LINES = 8;

    /** 登记机关必须是机关全称；残缺值（如红章压字识别出的「市海限」）宁可留空。 */
    private static final Pattern AUTHORITY_PATTERN =
            Pattern.compile(".*(?:局|厅|委|政府|管理|登记).*");

    private static final Pattern DATE_TEXT_PATTERN =
            Pattern.compile("\\d{4}年\\d{1,2}月\\d{1,2}日");

    @Override
    public String docType() {
        return DocTypes.BUSINESS_LICENSE;
    }

    @Override
    public List<String> aliases() {
        return List.of("营业执照");
    }

    @Override
    public Map<String, Object> parse(RawOcrResult raw, ParseOptions options) {
        return parseBestPage(raw, options, (layout, page) -> {
            Map<String, Object> fields = fields();
            put(fields, "companyName", FieldUtils.clean(
                    layout.valueAfterLabel("企业名称", "名称")));
            put(fields, "creditCode", creditCode(layout));
            put(fields, "legalPerson", FieldUtils.clean(
                    layout.valueAfterLabel("法定代表人", "法人代表", "负责人")));
            put(fields, "companyType", FieldUtils.clean(
                    layout.valueAfterLabel("企业类型", "类型", "公司类型")));
            put(fields, "address", address(layout));
            put(fields, "businessScope",
                    layout.valueWithContinuation("经营范围", SCOPE_MAX_LINES, STOP_LABELS));
            put(fields, "registeredCapital", FieldUtils.clean(
                    layout.valueAfterLabel("注册资本", "注册资金")));
            put(fields, "establishedDate", FieldUtils.normalizeDate(
                    layout.valueAfterLabel("成立日期", "成立时间")));
            put(fields, "validPeriod", FieldUtils.clean(
                    layout.valueAfterLabel("营业期限", "经营期限")));
            put(fields, "registrationAuthority", registrationAuthority(layout));
            put(fields, "approvalDate", approvalDate(layout));
            return fields;
        });
    }

    /**
     * 住所标签可能被发照机关红章压住而整块丢失，此时退回按内容特征找地址：
     * 「上海市某某区某某镇某某路 1080 号 508 室」这类带省市 + 区/镇/路/号的长文本。
     */
    private String address(DocLayout layout) {
        String labeled = layout.valueWithContinuation("住所", 2, STOP_LABELS);
        if (FieldUtils.meaningful(labeled)) {
            return labeled;
        }
        String best = null;
        for (OcrWord word : layout.getWords()) {
            String text = FieldUtils.clean(word.getText());
            if (text == null || text.length() < 10 || text.contains("公司")) {
                continue;
            }
            if (!text.matches(".*(?:省|市).*(?:区|县|镇|路|街).*")) {
                continue;
            }
            if (best == null || text.length() > best.length()) {
                best = text;
            }
        }
        return best;
    }

    private String registrationAuthority(DocLayout layout) {
        String value = FieldUtils.clean(layout.valueAfterLabel("登记机关", "登记机构"));
        if (value == null || value.length() < 4) {
            return null;
        }
        return AUTHORITY_PATTERN.matcher(value).matches() ? value : null;
    }

    /**
     * 核准日期常与发照日期同位、且没有独立标签（只在登记机关右下方印一个日期），
     * 因此标签取不到时退回「页面最靠下的日期」。
     */
    private String approvalDate(DocLayout layout) {
        String labeled = FieldUtils.normalizeDate(layout.valueAfterLabel("核准日期", "发照日期"));
        if (labeled != null) {
            return labeled;
        }
        List<String> dates = FieldUtils.extractAll(layout.compactText(), DATE_TEXT_PATTERN.pattern());
        if (dates.isEmpty()) {
            return null;
        }
        return FieldUtils.normalizeDate(dates.get(dates.size() - 1));
    }

    private String creditCode(DocLayout layout) {
        List<String> candidates = layout.allRegex("[0-9A-HJ-NPQRTUWXY]{18}");
        for (String candidate : candidates) {
            if (FieldUtils.isValidCreditCode(candidate)) {
                return candidate;
            }
        }
        String labeled = FieldUtils.norm(layout.valueAfterLabel("统一社会信用代码", "信用代码", "注册号"));
        if (labeled.matches("[0-9A-HJ-NPQRTUWXY]{18}")) {
            return labeled;
        }
        return candidates.isEmpty() ? null : candidates.get(0);
    }
}
