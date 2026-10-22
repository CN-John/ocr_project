package com.john3.ocr.classify;

import com.john3.ocr.model.PageResult;
import com.john3.ocr.model.RawOcrResult;
import com.john3.ocr.model.TableResult;
import com.john3.ocr.parser.DocTypes;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static com.john3.ocr.parser.support.WordFactory.line;
import static com.john3.ocr.parser.support.WordFactory.page;
import static com.john3.ocr.parser.support.WordFactory.raw;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DocTypeClassifierTest {

    private final DocTypeClassifier classifier = new DocTypeClassifier();

    @Test
    void classifiesBusinessLicense() {
        RawOcrResult raw = raw(
                line("营业执照"),
                line("统一社会信用代码", "91330106MA2ABCDE0D"),
                line("名称", "示例科技有限公司"),
                line("法定代表人", "张三"),
                line("经营范围", "技术开发"));

        assertEquals(DocTypes.BUSINESS_LICENSE, classifier.classify(raw).getDocType());
    }

    @Test
    void classifiesIdCard() {
        RawOcrResult raw = raw(
                line("姓名", "张三"),
                line("公民身份号码", "110101199003071233"),
                line("民族", "汉"));

        assertEquals(DocTypes.ID_CARD, classifier.classify(raw).getDocType());
    }

    @Test
    void classifiesTableWhenNoTextField() {
        PageResult page = page(line("项目", "金额"), line("服务费", "100"));
        TableResult table = new TableResult(2, 2,
                List.of(List.of("项目", "金额"), List.of("服务费", "100")), null, 0.95);
        page.setTables(List.of(table));
        RawOcrResult raw = new RawOcrResult();
        raw.getPages().add(page);

        assertEquals(DocTypes.TABLE, classifier.classify(raw).getDocType());
    }

    @Test
    void fallsBackToDocumentText() {
        RawOcrResult raw = raw(line("这是一段普通的说明文字，没有证件特征。"));
        Classification classification = classifier.classify(raw);

        assertEquals(DocTypes.DOCUMENT_TEXT, classification.getDocType());
        Map<String, Double> scores = classification.getScores();
        assertTrue(scores.isEmpty());
    }
}
