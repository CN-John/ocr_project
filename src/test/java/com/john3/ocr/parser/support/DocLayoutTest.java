package com.john3.ocr.parser.support;

import com.john3.ocr.model.RawOcrResult;
import org.junit.jupiter.api.Test;

import static com.john3.ocr.parser.support.WordFactory.line;
import static com.john3.ocr.parser.support.WordFactory.raw;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class DocLayoutTest {

    @Test
    void extractsValueRightOfLabelAcrossWords() {
        RawOcrResult result = raw(line("名称", "示例科技有限公司"));
        DocLayout layout = DocLayout.of(result.firstPage().getWords());

        assertEquals("示例科技有限公司", layout.valueAfterLabel("名称", "企业名称"));
    }

    @Test
    void extractsValueMergedWithLabel() {
        RawOcrResult result = raw(line("统一社会信用代码：91330106MA2ABCDE0D"));
        DocLayout layout = DocLayout.of(result.firstPage().getWords());

        assertEquals("91330106MA2ABCDE0D", layout.valueAfterLabel("统一社会信用代码"));
    }

    @Test
    void doesNotCrossIntoNextColumn() {
        RawOcrResult result = raw(line("法定代表人", "张三", "注册资本", "100万元"));
        DocLayout layout = DocLayout.of(result.firstPage().getWords());

        assertEquals("张三", layout.valueAfterLabel("法定代表人"));
        assertEquals("100万元", layout.valueAfterLabel("注册资本"));
    }

    @Test
    void joinsContinuationLinesBelow() {
        RawOcrResult result = raw(
                line("住址", "浙江省杭州市西湖区"),
                line("文三路1号"));
        DocLayout layout = DocLayout.of(result.firstPage().getWords());

        assertEquals("浙江省杭州市西湖区文三路1号", layout.valueWithContinuation("住址", 2, "公民身份号码"));
        assertNull(layout.valueAfterLabel("经营期限"));
    }
}
