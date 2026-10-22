package com.john3.ocr.parser.impl;

import com.john3.ocr.model.RawOcrResult;
import com.john3.ocr.parser.ParseOptions;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static com.john3.ocr.parser.support.WordFactory.line;
import static com.john3.ocr.parser.support.WordFactory.raw;
import static org.junit.jupiter.api.Assertions.assertEquals;

class IdCardParserTest {

    private final IdCardParser parser = new IdCardParser();

    @Test
    void extractsFrontSide() {
        RawOcrResult raw = raw(
                line("姓名", "张三"),
                line("性别", "男"),
                line("民族", "汉"),
                line("出生", "1990年3月7日"),
                line("住址", "北京市东城区景山前街4号"),
                line("公民身份号码", "110101199003071233"));

        Map<String, Object> fields = parser.parse(raw, ParseOptions.defaults());

        assertEquals("front", fields.get("side"));
        assertEquals("张三", fields.get("name"));
        assertEquals("男", fields.get("gender"));
        assertEquals("1990-03-07", fields.get("birthDate"));
        assertEquals("北京市东城区景山前街4号", fields.get("address"));
        assertEquals("110101199003071233", fields.get("idNumber"));
    }

    @Test
    void extractsBackSide() {
        RawOcrResult raw = raw(
                line("签发机关", "北京市公安局东城分局"),
                line("有效期限", "2015.01.01-2035.01.01"));

        Map<String, Object> fields = parser.parse(raw, ParseOptions.defaults());

        assertEquals("back", fields.get("side"));
        assertEquals("北京市公安局东城分局", fields.get("issuingAuthority"));
        assertEquals("2015.01.01-2035.01.01", fields.get("validPeriod"));
    }
}
