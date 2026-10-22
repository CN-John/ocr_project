package com.john3.ocr.engine;

import com.john3.ocr.model.OcrImage;
import com.john3.ocr.model.RawOcrResult;
import com.john3.ocr.model.SealResult;

import java.util.Collections;
import java.util.List;

/**
 * 识别引擎 SPI（设计文档 §5.2）。
 * <p>
 * 上层只依赖本接口；替换 PaddleOCR / 商业引擎 / VLM 时无需改动接口层与解析层。
 * 实现类以 Spring Bean 形式注册，通过 {@code ocr.engine.primary} 选择。
 */
public interface OcrEngine {

    /** 引擎唯一名称，用于配置选择与日志。 */
    String name();

    /** 引擎是否可用（配置完整、依赖就绪）。 */
    default boolean available() {
        return true;
    }

    /**
     * 文本检测 + 识别。
     *
     * @param image 预处理后的单页图片
     * @param options 识别参数
     * @return 原始结果（文本/坐标/置信度，可选表格）
     */
    RawOcrResult recognize(OcrImage image, EngineOptions options);

    /**
     * 特殊检测（印章/车牌）。引擎不支持时返回空列表，不影响主流程。
     */
    default List<SealResult> detectSeals(OcrImage image, EngineOptions options) {
        return Collections.emptyList();
    }
}
