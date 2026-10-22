package com.john3.ocr.parser;

import com.john3.ocr.common.ErrorCode;
import com.john3.ocr.common.OcrException;
import com.john3.ocr.model.RawOcrResult;
import org.springframework.stereotype.Component;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Parser 注册表：Spring 自动收集所有 {@link DocParser} Bean。
 * 新增类型 = 新增一个 Bean，注册表与引擎均无需改动。
 */
@Component
public class ParserRegistry {

    private final Map<String, DocParser> parsers = new LinkedHashMap<>();

    public ParserRegistry(List<DocParser> beans) {
        for (DocParser parser : beans) {
            String key = normalize(parser.docType());
            DocParser previous = parsers.put(key, parser);
            if (previous != null && previous != parser) {
                throw new IllegalStateException("docType 重复注册: " + parser.docType());
            }
            for (String alias : parser.aliases()) {
                parsers.putIfAbsent(normalize(alias), parser);
            }
        }
    }

    private String normalize(String key) {
        return key == null ? "" : key.trim().toLowerCase(Locale.ROOT);
    }

    public Optional<DocParser> find(String docType) {
        return Optional.ofNullable(parsers.get(normalize(docType)));
    }

    public DocParser require(String docType) {
        return find(docType).orElseThrow(() -> new OcrException(ErrorCode.UNSUPPORTED_DOC_TYPE,
                "不支持的文档类型: " + docType + "，可选值: " + supportedTypes()));
    }

    public Map<String, Object> parse(String docType, RawOcrResult raw, ParseOptions options) {
        return require(docType).parse(raw, options);
    }

    public Set<String> supportedTypes() {
        return Collections.unmodifiableSet(new LinkedHashSet<>(parsers.keySet()));
    }
}
