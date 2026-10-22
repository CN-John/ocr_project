package com.john3.ocr.parser;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * 文档类型常量与元数据。类型清单是开放的，新增类型不修改本类以外的任何代码。
 */
public final class DocTypes {

    public static final String AUTO = "auto";
    public static final String DOCUMENT_TEXT = "document_text";
    public static final String BUSINESS_LICENSE = "business_license";
    public static final String ID_CARD = "id_card";
    public static final String DRIVER_LICENSE = "driver_license";
    public static final String VEHICLE_LICENSE = "vehicle_license";
    public static final String VEHICLE_PLATE = "vehicle_plate";
    public static final String BANK_CARD = "bank_card";
    public static final String INVOICE = "invoice";
    public static final String SEAL = "seal";
    public static final String TABLE = "table";
    public static final String HANDWRITING = "handwriting";

    public static final List<String> ALL = Collections.unmodifiableList(Arrays.asList(
            DOCUMENT_TEXT, BUSINESS_LICENSE, ID_CARD, DRIVER_LICENSE, VEHICLE_LICENSE,
            VEHICLE_PLATE, BANK_CARD, INVOICE, SEAL, TABLE, HANDWRITING));

    /** 常见别名，兼容不同项目命名习惯 */
    private static final List<String[]> ALIASES = Arrays.asList(
            new String[]{"idcard", ID_CARD},
            new String[]{"id-card", ID_CARD},
            new String[]{"businesslicense", BUSINESS_LICENSE},
            new String[]{"business-license", BUSINESS_LICENSE},
            new String[]{"license", BUSINESS_LICENSE},
            new String[]{"driverlicense", DRIVER_LICENSE},
            new String[]{"driving_license", DRIVER_LICENSE},
            new String[]{"vehiclelicense", VEHICLE_LICENSE},
            new String[]{"vehicle_registration", VEHICLE_LICENSE},
            new String[]{"plate", VEHICLE_PLATE},
            new String[]{"vehicleplate", VEHICLE_PLATE},
            new String[]{"bankcard", BANK_CARD},
            new String[]{"text", DOCUMENT_TEXT},
            new String[]{"general", DOCUMENT_TEXT},
            new String[]{"document", DOCUMENT_TEXT},
            new String[]{"table_recognition", TABLE}
    );

    private DocTypes() {
    }

    /**
     * 归一化类型名：大小写/连字符/别名统一。未知类型返回原值（由上层报错）。
     */
    public static String normalize(String raw) {
        if (raw == null || raw.isBlank()) {
            return AUTO;
        }
        String value = raw.trim().toLowerCase(Locale.ROOT);
        if (value.isEmpty()) {
            return AUTO;
        }
        if (AUTO.equals(value) || ALL.contains(value)) {
            return value;
        }
        String simplified = value.replace("-", "").replace("_", "");
        for (String[] alias : ALIASES) {
            if (alias[0].equals(simplified)) {
                return alias[1];
            }
        }
        for (String type : ALL) {
            if (type.replace("_", "").equals(simplified)) {
                return type;
            }
        }
        return value;
    }

    public static boolean isKnown(String docType) {
        return AUTO.equals(docType) || ALL.contains(docType);
    }

    /**
     * 该类型是否需要引擎执行印章特殊检测。
     */
    public static boolean needsSealDetection(String docType) {
        return SEAL.equals(docType) || BUSINESS_LICENSE.equals(docType) || INVOICE.equals(docType);
    }

    public static boolean needsTable(String docType) {
        return TABLE.equals(docType) || INVOICE.equals(docType) || DOCUMENT_TEXT.equals(docType);
    }

    public static List<String> list() {
        return new ArrayList<>(ALL);
    }
}
