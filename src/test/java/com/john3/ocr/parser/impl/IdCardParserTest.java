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

    /**
     * 实测失败样例（重庆万州那张）：照片不是正放的，OCR 把「性别」和「男」切成两行，
     * 把住址的门牌续段「1441号2单元3-2」单独成行并排在「住址…」之前。
     * 修复前 gender=null（页面显示未识别）、address 丢掉门牌号。
     */
    @Test
    void recoversGenderAndAddressWhenRotatedLayoutSplitsLines() {
        RawOcrResult raw = raw(
                line("姓名", "吴思翰"),
                line("性别", "民族", "汉"),
                line("男"),
                line("出生", "2003年11月24日"),
                line("1441号2单元3-2"),
                line("住址重庆市万州区厦门大道"),
                line("公民身份号码", "50010120031124101X"));

        Map<String, Object> fields = parser.parse(raw, ParseOptions.defaults());

        assertEquals("front", fields.get("side"));
        assertEquals("吴思翰", fields.get("name"));
        assertEquals("男", fields.get("gender"));
        assertEquals("汉", fields.get("ethnicity"));
        assertEquals("2003-11-24", fields.get("birthDate"));
        assertEquals("重庆市万州区厦门大道1441号2单元3-2", fields.get("address"));
        assertEquals("50010120031124101X", fields.get("idNumber"));
    }

    /** 门牌续段落在「住址」标签同一行的左侧（180° 翻转后的典型顺序）。 */
    @Test
    void appendsAddressFragmentPlacedLeftOfLabel() {
        RawOcrResult raw = raw(
                line("姓名", "吴思翰"),
                line("1441号2单元3-2", "住址重庆市万州区厦门大道"),
                line("公民身份号码", "50010120031124101X"));

        Map<String, Object> fields = parser.parse(raw, ParseOptions.defaults());

        assertEquals("重庆市万州区厦门大道1441号2单元3-2", fields.get("address"));
    }

    /** 正常版式不能被邻行兜底污染：出生日期、民族、身份号码都不许拼进住址。 */
    @Test
    void doesNotPullNeighbourLinesIntoAddress() {
        RawOcrResult raw = raw(
                line("姓名", "张三"),
                line("性别", "男", "民族", "汉"),
                line("出生", "1990年3月7日"),
                line("住址", "北京市东城区景山前街4号"),
                line("公民身份号码", "110101199003071233"));

        Map<String, Object> fields = parser.parse(raw, ParseOptions.defaults());

        assertEquals("北京市东城区景山前街4号", fields.get("address"));
        assertEquals("男", fields.get("gender"));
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
