package com.john3.ocr.parser;

import com.john3.ocr.model.RawOcrResult;

import java.util.List;
import java.util.Map;

/**
 * 类型解析器 SPI（设计文档 §5.1）。
 * <p>
 * 新增文档类型：实现本接口并注册为 Spring Bean 即可，无需改动识别引擎与接口层。
 * 解析器只做“哪个字是哪个字段”的结构抽取，不做名称比对、金额校验等业务判断。
 */
public interface DocParser {

    /** 该解析器负责的 docType。 */
    String docType();

    /** 可选别名，注册表会一并建立映射。 */
    default List<String> aliases() {
        return List.of();
    }

    /**
     * 从原始结果抽取类型化字段。未识别到的字段应以 null 值放入 Map。
     */
    Map<String, Object> parse(RawOcrResult raw, ParseOptions options);
}
