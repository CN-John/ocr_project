package com.john3.ocr.parser.impl;

import com.john3.ocr.model.BoundingBox;
import com.john3.ocr.model.OcrWord;
import com.john3.ocr.model.PageResult;
import com.john3.ocr.model.RawOcrResult;
import com.john3.ocr.parser.ParseOptions;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static com.john3.ocr.parser.support.WordFactory.line;
import static com.john3.ocr.parser.support.WordFactory.raw;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BusinessLicenseParserTest {

    private final BusinessLicenseParser parser = new BusinessLicenseParser();

    @Test
    void extractsCoreFields() {
        RawOcrResult raw = raw(
                line("营业执照"),
                line("名称", "示例科技有限公司"),
                line("类型", "有限责任公司(自然人独资)"),
                line("法定代表人", "张三"),
                line("注册资本", "人民币100万元"),
                line("成立日期", "2020年1月1日"),
                line("住所", "浙江省杭州市西湖区文三路1号"),
                line("经营范围", "技术开发、技术服务"),
                line("统一社会信用代码", "91330106MA2ABCDE0D"),
                line("登记机关", "杭州市市场监督管理局"));

        Map<String, Object> fields = parser.parse(raw, ParseOptions.defaults());

        assertEquals("示例科技有限公司", fields.get("companyName"));
        assertEquals("91330106MA2ABCDE0D", fields.get("creditCode"));
        assertEquals("张三", fields.get("legalPerson"));
        assertEquals("人民币100万元", fields.get("registeredCapital"));
        assertEquals("2020-01-01", fields.get("establishedDate"));
        assertEquals("浙江省杭州市西湖区文三路1号", fields.get("address"));
        assertEquals("技术开发、技术服务", fields.get("businessScope"));
        assertEquals("杭州市市场监督管理局", fields.get("registrationAuthority"));
    }

    @Test
    void keepsNullForMissingFields() {
        Map<String, Object> fields = parser.parse(raw(line("营业执照"), line("名称", "某某公司")),
                ParseOptions.defaults());

        assertEquals("某某公司", fields.get("companyName"));
        assertNull(fields.get("legalPerson"));
        assertNull(fields.get("creditCode"));
    }

    /**
     * 真实版式：左右两栏 + 大字距标签被 OCR 拆成两个框（「名」+「称…」、「型」+值），
     * 经营范围左栏折行、右栏同时并列着住所，红章压字又切出一批高瘦框。
     * 期望：拆开的标签能拼回、经营范围不串到右栏、残缺的登记机关宁可留空。
     */
    @Test
    void readsTwoColumnLayoutWithSplitLabels() {
        List<OcrWord> words = new ArrayList<>();
        words.add(word(221, 518, 258, 550, "名"));
        words.add(word(334, 518, 660, 550, "称上海萌保网络科技有限公司"));
        words.add(word(1032, 524, 1427, 556, "注册资本人民币100.0000万元整"));
        words.add(word(336, 587, 372, 611, "型"));
        words.add(word(366, 587, 718, 613, "有限责任公司(自然人投资或控股)"));
        words.add(word(1034, 592, 1357, 619, "成立日期2017年01月20日"));
        words.add(word(216, 651, 370, 684, "法定代表人"));
        words.add(word(384, 651, 458, 678, "陈必龙"));
        words.add(word(1030, 653, 1515, 686, "营业期限2017年01月20日至不约定期限"));
        words.add(word(215, 708, 376, 747, "经营范围"));
        words.add(word(382, 716, 971, 745, "网络科技、信息技术、计算机科技、智能建筑科技、机电工"));
        words.add(word(997, 686, 1122, 770, "限公司"));
        words.add(word(1198, 718, 1616, 749, "上海市嘉定区安亭镇墨玉南路1080号508室"));
        words.add(word(387, 739, 964, 768, "一体化科技、通讯科技领域内的技术开发"));
        words.add(word(1195, 743, 1258, 770, "J1026"));
        words.add(word(1151, 941, 1332, 975, "登记机关"));
        words.add(word(1388, 905, 1474, 1020, "南海市"));
        words.add(word(1307, 1040, 1382, 1074, "2020"));
        words.add(word(1400, 1038, 1624, 1082, "年07月29日"));

        Map<String, Object> fields = parser.parse(rawWords(words), ParseOptions.defaults());

        assertEquals("上海萌保网络科技有限公司", fields.get("companyName"));
        assertEquals("有限责任公司(自然人投资或控股)", fields.get("companyType"));
        assertEquals("陈必龙", fields.get("legalPerson"));
        assertEquals("人民币100.0000万元整", fields.get("registeredCapital"));
        assertEquals("2017-01-20", fields.get("establishedDate"));
        assertEquals("2017年01月20日至不约定期限", fields.get("validPeriod"));
        assertEquals("上海市嘉定区安亭镇墨玉南路1080号508室", fields.get("address"));
        assertEquals("2020-07-29", fields.get("approvalDate"));
        // 红章压住「上海市嘉定区市场监督管理局」，只剩「南海市」这类碎片，不采纳
        assertNull(fields.get("registrationAuthority"));

        String scope = (String) fields.get("businessScope");
        assertTrue(scope.startsWith("网络科技、信息技术"));
        assertTrue(scope.contains("一体化科技"));
        assertFalse(scope.contains("J1026"), "右栏的邮编不该串进经营范围");
        assertFalse(scope.contains("上海市嘉定区"), "右栏的住所不该串进经营范围");
    }

    private static OcrWord word(int x1, int y1, int x2, int y2, String text) {
        return new OcrWord(text, 0.98, new BoundingBox(x1, y1, x2, y2));
    }

    private static RawOcrResult rawWords(List<OcrWord> words) {
        RawOcrResult result = new RawOcrResult();
        result.setEngine("test");
        PageResult page = new PageResult(1);
        page.setWidth(1832);
        page.setHeight(1280);
        page.setWords(words);
        result.getPages().add(page);
        return result;
    }
}
