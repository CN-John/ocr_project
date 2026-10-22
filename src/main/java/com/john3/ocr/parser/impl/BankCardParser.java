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
 * 银行卡：卡号用 Luhn 校验从数字串中挑选，避免把有效期/流水号误当卡号。
 */
@Component
public class BankCardParser extends AbstractParser {

    private static final String[] BANK_NAMES = {
            "中国工商银行", "中国农业银行", "中国银行", "中国建设银行", "交通银行",
            "招商银行", "上海浦东发展银行", "中国民生银行", "兴业银行", "中信银行",
            "中国光大银行", "华夏银行", "广发银行", "平安银行", "中国邮政储蓄银行",
            "北京银行", "上海银行", "江苏银行", "宁波银行", "南京银行", "杭州银行",
            "工商银行", "农业银行", "建设银行", "邮政储蓄", "浦发银行", "民生银行", "光大银行"
    };

    @Override
    public String docType() {
        return DocTypes.BANK_CARD;
    }

    @Override
    public List<String> aliases() {
        return List.of("bankcard", "银行卡");
    }

    @Override
    public Map<String, Object> parse(RawOcrResult raw, ParseOptions options) {
        return parseBestPage(raw, options, (layout, page) -> {
            Map<String, Object> fields = fields();
            put(fields, "cardNumber", cardNumber(layout));
            put(fields, "bankName", bankName(layout));
            put(fields, "cardType", cardType(layout));
            put(fields, "validDate", FieldUtils.clean(layout.valueAfterLabel("有效期", "VALID THRU")));
            put(fields, "cardHolder", FieldUtils.clean(layout.valueAfterLabel("持卡人", "CARD HOLDER")));
            return fields;
        });
    }

    private String cardNumber(DocLayout layout) {
        String fromText = FieldUtils.findBankCardNumber(layout.compactText());
        if (fromText != null) {
            return fromText;
        }
        String labeled = FieldUtils.digitsOnly(layout.valueAfterLabel("卡号", "银行卡号", "卡 号"));
        if (labeled != null && labeled.length() >= 12 && labeled.length() <= 19) {
            return labeled;
        }
        return null;
    }

    private String bankName(DocLayout layout) {
        String compact = layout.compactText().toUpperCase();
        String matched = null;
        for (String bank : BANK_NAMES) {
            if (compact.contains(FieldUtils.norm(bank).toUpperCase())
                    && (matched == null || bank.length() > matched.length())) {
                matched = bank;
            }
        }
        return matched;
    }

    private String cardType(DocLayout layout) {
        String compact = layout.compactText();
        if (compact.contains("信用卡") || compact.contains("贷记卡")) {
            return "信用卡";
        }
        if (compact.contains("储蓄卡") || compact.contains("借记卡")) {
            return "借记卡";
        }
        if (compact.contains("准贷记卡")) {
            return "准贷记卡";
        }
        return null;
    }
}
