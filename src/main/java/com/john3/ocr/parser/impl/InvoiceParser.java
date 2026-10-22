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
 * 发票：版式多变，字段以正则为主、标签兜底；金额统一转数值。
 * 发票代码/号码/税号容错度高，正则允许 8~20 位。
 */
@Component
public class InvoiceParser extends AbstractParser {

    @Override
    public String docType() {
        return DocTypes.INVOICE;
    }

    @Override
    public List<String> aliases() {
        return List.of("发票", "invoice_vat");
    }

    @Override
    public Map<String, Object> parse(RawOcrResult raw, ParseOptions options) {
        return parseBestPage(raw, options, (layout, page) -> {
            Map<String, Object> fields = fields();
            String compact = layout.compactText();

            put(fields, "invoiceType", invoiceType(compact));
            put(fields, "invoiceCode", FieldUtils.firstNonBlank(
                    FieldUtils.extractFirst(compact, "发票代码:?(\\d{10,12})"),
                    FieldUtils.norm(layout.valueAfterLabel("发票代码"))));
            put(fields, "invoiceNumber", FieldUtils.firstNonBlank(
                    FieldUtils.extractFirst(compact, "发票号码:?(\\d{8,20})"),
                    FieldUtils.norm(layout.valueAfterLabel("发票号码"))));
            put(fields, "invoiceDate", FieldUtils.normalizeDate(FieldUtils.firstNonBlank(
                    FieldUtils.extractFirst(compact, "开票日期:?([0-9]{4}[年./-][0-9]{1,2}[月./-][0-9]{1,2}日?)"),
                    layout.valueAfterLabel("开票日期"))));
            put(fields, "buyerName", FieldUtils.clean(
                    layout.valueAfterLabel("购买方名称", "购方名称")));
            put(fields, "sellerName", FieldUtils.clean(
                    layout.valueAfterLabel("销售方名称", "销方名称")));

            List<String> taxNumbers = FieldUtils.extractAll(compact,
                    "纳税人识别号:?([0-9A-Z]{15,20})");
            put(fields, "buyerTaxNo", taxNumbers.size() > 0 ? taxNumbers.get(0) : null);
            put(fields, "sellerTaxNo", taxNumbers.size() > 1 ? taxNumbers.get(1) : null);

            put(fields, "amount", FieldUtils.normalizeAmount(FieldUtils.firstNonBlank(
                    FieldUtils.extractFirst(compact, "合计[^0-9]{0,20}[¥￥]?([0-9,]+\\.\\d{2})"),
                    layout.valueAfterLabel("合计金额", "金额"))));
            put(fields, "taxAmount", FieldUtils.normalizeAmount(FieldUtils.firstNonBlank(
                    FieldUtils.extractFirst(compact, "税额[^0-9]{0,20}[¥￥]?([0-9,]+\\.\\d{2})"),
                    layout.valueAfterLabel("税额"))));
            put(fields, "totalAmount", FieldUtils.normalizeAmount(FieldUtils.firstNonBlank(
                    FieldUtils.extractFirst(compact, "价税合计[^0-9]{0,40}[¥￥]?([0-9,]+\\.\\d{2})"),
                    layout.valueAfterLabel("价税合计", "小写"))));
            put(fields, "checkCode", FieldUtils.extractFirst(compact, "校验码:?(\\d{6,20})"));
            return fields;
        });
    }

    private String invoiceType(String compact) {
        if (compact.contains("增值税专用发票")) {
            return "增值税专用发票";
        }
        if (compact.contains("增值税普通发票") || compact.contains("增值税电子普通发票")) {
            return "增值税普通发票";
        }
        if (compact.contains("电子发票")) {
            return "电子发票";
        }
        if (compact.contains("发票")) {
            return "发票";
        }
        return null;
    }
}
