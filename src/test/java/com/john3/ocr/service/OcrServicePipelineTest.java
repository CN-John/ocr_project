package com.john3.ocr.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.john3.ocr.classify.DocTypeClassifier;
import com.john3.ocr.config.OcrProperties;
import com.john3.ocr.dto.RecognizeResponse;
import com.john3.ocr.dto.SummaryResponse;
import com.john3.ocr.engine.EngineOptions;
import com.john3.ocr.engine.EngineRouter;
import com.john3.ocr.engine.InFlightGuard;
import com.john3.ocr.engine.OcrEngine;
import com.john3.ocr.model.BoundingBox;
import com.john3.ocr.model.OcrImage;
import com.john3.ocr.model.OcrWord;
import com.john3.ocr.model.PageResult;
import com.john3.ocr.model.RawOcrResult;
import com.john3.ocr.parser.DocParser;
import com.john3.ocr.parser.ParserRegistry;
import com.john3.ocr.parser.impl.BusinessLicenseParser;
import com.john3.ocr.preprocess.FilePreprocessor;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 端到端链路测试：真实预处理 + 桩引擎 + 真实 Parser，验证编排不依赖 Spring 容器。
 */
class OcrServicePipelineTest {

    @Test
    void runsFullPipelineWithStubEngine() throws Exception {
        OcrProperties properties = new OcrProperties();
        properties.getPreprocess().setDeskew(false);
        properties.getLimits().setAllowedExtensions(List.of("png"));

        OcrEngine stub = new OcrEngine() {
            @Override
            public String name() {
                return "stub";
            }

            @Override
            public RawOcrResult recognize(OcrImage image, EngineOptions options) {
                RawOcrResult result = new RawOcrResult();
                result.setEngine("stub");
                PageResult page = new PageResult(1);
                page.setWidth(image.getWidth());
                page.setHeight(image.getHeight());
                page.setWords(words());
                result.getPages().add(page);
                return result;
            }
        };

        EngineRouter router = new EngineRouter(List.of(stub), properties, new InFlightGuard(properties));
        List<DocParser> parsers = List.of(new BusinessLicenseParser());
        ExecutorService pageExecutor = Executors.newSingleThreadExecutor();
        OcrService service = new OcrService(new FilePreprocessor(properties), router,
                new ParserRegistry(parsers), new DocTypeClassifier(), properties, new ObjectMapper(),
                pageExecutor);

        try {
            RecognizeResponse response = service.recognize(pngBytes(), "license.png", "image/png",
                    "business_license", null, "req-test");

            assertEquals("200", response.getCode());
            assertEquals("business_license", response.getDocType());
            assertEquals(1, response.getPageCount());
            assertEquals("req-test", response.getRequestId());
            assertEquals("示例科技有限公司", response.getFields().get("companyName"));
            assertEquals("91330106MA2ABCDE0D", response.getFields().get("creditCode"));
            assertNotNull(response.getPages().get(0).getWords());
            assertTrue(response.getElapsedSeconds() >= 0);

            SummaryResponse summary = service.recognizeSummary(pngBytes(), "license.png", "image/png",
                    "business_license", null, "req-summary");
            assertEquals("business_license", summary.getDocType());
            assertEquals("示例科技有限公司", summary.getFields().get("companyName"));
            assertEquals("req-summary", summary.getRequestId());
            assertTrue(summary.getText().contains("营业执照"));
            assertTrue(summary.getElapsedSeconds() >= 0);
        } finally {
            pageExecutor.shutdownNow();
        }
    }

    private List<OcrWord> words() {
        List<OcrWord> words = new ArrayList<>();
        String[][] lines = {
                {"营业执照"},
                {"名称", "示例科技有限公司"},
                {"统一社会信用代码", "91330106MA2ABCDE0D"},
                {"法定代表人", "张三"}
        };
        int top = 20;
        for (String[] line : lines) {
            int left = 20;
            for (String text : line) {
                int width = Math.max(40, text.length() * 18);
                words.add(new OcrWord(text, 0.98, new BoundingBox(left, top, left + width, top + 26)));
                left += width + 12;
            }
            top += 44;
        }
        return words;
    }

    private byte[] pngBytes() throws Exception {
        BufferedImage image = new BufferedImage(600, 400, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, 600, 400);
        g.dispose();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, "png", out);
        return out.toByteArray();
    }
}
