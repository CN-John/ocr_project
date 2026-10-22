package com.john3.ocr.parser.impl;

import com.john3.ocr.model.RawOcrResult;
import com.john3.ocr.parser.ParseOptions;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static com.john3.ocr.parser.support.WordFactory.line;
import static com.john3.ocr.parser.support.WordFactory.raw;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InvoiceParserTest {

    private final InvoiceParser parser = new InvoiceParser();

    @Test
    void extractsInvoiceFields() {
        RawOcrResult raw = raw(
                line("增值税专用发票"),
                line("发票代码", "033001900211"),
                line("发票号码", "12345678"),
                line("开票日期", "2026年10月1日"),
                line("购买方名称", "杭州某某科技有限公司"),
                line("纳税人识别号", "91330106MA2ABCDE0D"),
                line("销售方名称", "上海某某贸易有限公司"),
                line("纳税人识别号", "91310115MA1KABCD2H"),
                line("合计", "¥1000.00"),
                line("税额", "¥130.00"),
                line("价税合计(小写)", "¥1130.00"),
                line("校验码", "12345678901234567890"));

        Map<String, Object> fields = parser.parse(raw, ParseOptions.defaults());

        assertEquals("增值税专用发票", fields.get("invoiceType"));
        assertEquals("033001900211", fields.get("invoiceCode"));
        assertEquals("12345678", fields.get("invoiceNumber"));
        assertEquals("2026-10-01", fields.get("invoiceDate"));
        assertEquals("杭州某某科技有限公司", fields.get("buyerName"));
        assertEquals("上海某某贸易有限公司", fields.get("sellerName"));
        assertEquals("91330106MA2ABCDE0D", fields.get("buyerTaxNo"));
        assertEquals("91310115MA1KABCD2H", fields.get("sellerTaxNo"));
        assertEquals(1000.0, (Double) fields.get("amount"), 0.001);
        assertEquals(130.0, (Double) fields.get("taxAmount"), 0.001);
        assertEquals(1130.0, (Double) fields.get("totalAmount"), 0.001);
        assertTrue(fields.get("checkCode").toString().startsWith("12345678"));
    }
}
