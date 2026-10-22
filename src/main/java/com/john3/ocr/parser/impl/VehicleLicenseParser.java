package com.john3.ocr.parser.impl;

import com.john3.ocr.model.RawOcrResult;
import com.john3.ocr.parser.DocTypes;
import com.john3.ocr.parser.ParseOptions;
import com.john3.ocr.parser.support.DocLayout;
import com.john3.ocr.parser.support.FieldUtils;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/**
 * 机动车行驶证：号牌号码、车辆识别代号（VIN）、发动机号码为核心字段。
 */
@Component
public class VehicleLicenseParser extends AbstractParser {

    private static final String[] STOP_LABELS = {
            "号牌号码", "车辆类型", "所有人", "住址", "使用性质", "品牌型号", "车辆识别代号",
            "发动机号码", "注册日期", "发证日期", "核定载人数", "总质量", "整备质量",
            "核定载质量", "外廓尺寸", "准牵引总质量", "备注", "检验记录", "档案编号"
    };

    @Override
    public String docType() {
        return DocTypes.VEHICLE_LICENSE;
    }

    @Override
    public List<String> aliases() {
        return List.of("行驶证", "vehicle_registration");
    }

    @Override
    public Map<String, Object> parse(RawOcrResult raw, ParseOptions options) {
        return parseBestPage(raw, options, (layout, page) -> {
            Map<String, Object> fields = fields();
            put(fields, "plateNumber", plateNumber(layout));
            put(fields, "vehicleType", FieldUtils.clean(layout.valueAfterLabel("车辆类型")));
            put(fields, "owner", FieldUtils.clean(layout.valueAfterLabel("所有人")));
            put(fields, "address", layout.valueWithContinuation("住址", 2, STOP_LABELS));
            put(fields, "useCharacter", FieldUtils.clean(layout.valueAfterLabel("使用性质")));
            put(fields, "model", FieldUtils.clean(layout.valueAfterLabel("品牌型号")));
            put(fields, "vin", vin(layout));
            put(fields, "engineNumber", FieldUtils.clean(
                    layout.valueAfterLabel("发动机号码", "发动机号")));
            put(fields, "registerDate", FieldUtils.normalizeDate(layout.valueAfterLabel("注册日期")));
            put(fields, "issueDate", FieldUtils.normalizeDate(layout.valueAfterLabel("发证日期")));
            put(fields, "issuingAuthority", FieldUtils.clean(layout.valueAfterLabel("发证机关")));
            put(fields, "archiveNumber", FieldUtils.clean(layout.valueAfterLabel("档案编号")));
            put(fields, "approvedPassengers", FieldUtils.clean(
                    layout.valueAfterLabel("核定载人数")));
            put(fields, "totalMass", FieldUtils.clean(layout.valueAfterLabel("总质量")));
            return fields;
        });
    }

    private String plateNumber(DocLayout layout) {
        // 号牌间隔号（川A·88888）会切断正则，先去掉分隔符号；第 2 位被认成 0 的按 O 牌校正
        String plate = FieldUtils.repairPlateSecondDigit(FieldUtils.extractFirst(
                FieldUtils.stripPlateSeparators(layout.compactText()), FieldUtils.PLATE_SCAN_REGEX));
        if (FieldUtils.isValidPlate(plate)) {
            return plate;
        }
        String labeled = FieldUtils.repairPlateSecondDigit(FieldUtils.stripPlateSeparators(
                FieldUtils.norm(layout.valueAfterLabel("号牌号码", "车牌号"))));
        return FieldUtils.isValidPlate(labeled) ? labeled : FieldUtils.clean(labeled);
    }

    private String vin(DocLayout layout) {
        String labeled = FieldUtils.norm(layout.valueAfterLabel("车辆识别代号", "车架号", "VIN"));
        if (labeled.matches("[A-HJ-NPR-Z0-9]{17}")) {
            return labeled;
        }
        for (String candidate : layout.allRegex("[A-HJ-NPR-Z0-9]{17}")) {
            if (candidate.matches(".*\\d.*")) {
                return candidate;
            }
        }
        return FieldUtils.clean(labeled);
    }
}
