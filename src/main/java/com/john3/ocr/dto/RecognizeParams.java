package com.john3.ocr.dto;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.john3.ocr.common.ErrorCode;
import com.john3.ocr.common.OcrException;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 识别开关（由 multipart 的 params 字段传入 JSON 字符串）。
 * <pre>
 * {
 *   "returnBoxes": true,
 *   "returnWords": true,
 *   "language": "ch",
 *   "enableTable": true,
 *   "enableSeal": false,
 *   "minConfidence": 0.0,
 *   "fieldMapping": {"company_name": "companyName"},
 *   "extra": {"engineParam": "value"}
 * }
 * </pre>
 */
public class RecognizeParams {

    private boolean returnBoxes = true;
    private boolean returnWords = true;
    private String language = "ch";
    private Boolean enableTable;
    private Boolean enableSeal;
    private double minConfidence = 0.0;
    /** 输出别名 -> 规范字段名，例如 {"company_name": "companyName"} */
    private Map<String, String> fieldMapping = new LinkedHashMap<>();
    private Map<String, Object> extra = new LinkedHashMap<>();

    public static RecognizeParams defaultParams() {
        return new RecognizeParams();
    }

    public static RecognizeParams fromJson(String json, ObjectMapper objectMapper) {
        if (json == null || json.isBlank()) {
            return defaultParams();
        }
        try {
            JsonNode node = objectMapper.readTree(json);
            if (node == null || !node.isObject()) {
                throw new OcrException(ErrorCode.BAD_REQUEST, "params 必须是 JSON 对象");
            }
            RecognizeParams params = new RecognizeParams();
            if (node.hasNonNull("returnBoxes")) {
                params.returnBoxes = node.get("returnBoxes").asBoolean(true);
            }
            if (node.hasNonNull("returnWords")) {
                params.returnWords = node.get("returnWords").asBoolean(true);
            }
            if (node.hasNonNull("language")) {
                params.language = node.get("language").asText("ch");
            }
            params.enableTable = optionalBoolean(node, "enableTable");
            params.enableSeal = optionalBoolean(node, "enableSeal");
            if (node.hasNonNull("minConfidence")) {
                params.minConfidence = node.get("minConfidence").asDouble(0.0);
            }
            if (node.has("fieldMapping") && node.get("fieldMapping").isObject()) {
                Iterator<Map.Entry<String, JsonNode>> it = node.get("fieldMapping").fields();
                while (it.hasNext()) {
                    Map.Entry<String, JsonNode> entry = it.next();
                    params.fieldMapping.put(entry.getKey(), entry.getValue().asText());
                }
            }
            if (node.has("extra") && node.get("extra").isObject()) {
                params.extra = objectMapper.convertValue(node.get("extra"), Map.class);
            }
            return params;
        } catch (OcrException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new OcrException(ErrorCode.BAD_REQUEST, "params 解析失败: " + ex.getMessage(), ex);
        }
    }

    private static Boolean optionalBoolean(JsonNode node, String key) {
        if (!node.hasNonNull(key)) {
            return null;
        }
        return node.get(key).asBoolean();
    }

    /** 按字段映射生成新增别名，不覆盖已有输出字段。 */
    public Map<String, Object> applyMapping(Map<String, Object> fields) {
        if (fieldMapping == null || fieldMapping.isEmpty() || fields == null) {
            return fields;
        }
        Map<String, Object> mapped = new LinkedHashMap<>(fields);
        for (Map.Entry<String, String> entry : fieldMapping.entrySet()) {
            String alias = entry.getKey();
            String source = entry.getValue();
            if (alias == null || alias.isBlank() || source == null) {
                continue;
            }
            if (mapped.containsKey(source)) {
                mapped.putIfAbsent(alias, mapped.get(source));
            }
        }
        return mapped;
    }

    public boolean isReturnBoxes() {
        return returnBoxes;
    }

    public void setReturnBoxes(boolean returnBoxes) {
        this.returnBoxes = returnBoxes;
    }

    public boolean isReturnWords() {
        return returnWords;
    }

    public void setReturnWords(boolean returnWords) {
        this.returnWords = returnWords;
    }

    public String getLanguage() {
        return language;
    }

    public void setLanguage(String language) {
        this.language = language;
    }

    public Boolean getEnableTable() {
        return enableTable;
    }

    public void setEnableTable(Boolean enableTable) {
        this.enableTable = enableTable;
    }

    public Boolean getEnableSeal() {
        return enableSeal;
    }

    public void setEnableSeal(Boolean enableSeal) {
        this.enableSeal = enableSeal;
    }

    public double getMinConfidence() {
        return minConfidence;
    }

    public void setMinConfidence(double minConfidence) {
        this.minConfidence = minConfidence;
    }

    public Map<String, String> getFieldMapping() {
        return fieldMapping;
    }

    public void setFieldMapping(Map<String, String> fieldMapping) {
        this.fieldMapping = fieldMapping == null ? new LinkedHashMap<>() : fieldMapping;
    }

    public Map<String, Object> getExtra() {
        return extra;
    }

    public void setExtra(Map<String, Object> extra) {
        this.extra = extra == null ? new LinkedHashMap<>() : extra;
    }
}
