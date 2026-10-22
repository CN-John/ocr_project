package com.john3.ocr.parser.impl;

import com.john3.ocr.model.RawOcrResult;
import com.john3.ocr.parser.ParseOptions;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static com.john3.ocr.parser.support.WordFactory.line;
import static com.john3.ocr.parser.support.WordFactory.raw;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class BankCardAndPlateParserTest {

    @Test
    void extractsBankCard() {
        RawOcrResult raw = raw(
                line("招商银行"),
                line("储蓄卡"),
                line("卡号", "6222 0200 0000 0007"));

        Map<String, Object> fields = new BankCardParser().parse(raw, ParseOptions.defaults());

        assertEquals("6222020000000007", fields.get("cardNumber"));
        assertEquals("招商银行", fields.get("bankName"));
        assertEquals("借记卡", fields.get("cardType"));
        assertNull(fields.get("validDate"));
    }

    @Test
    void extractsPlate() {
        RawOcrResult raw = raw(line("京A12345"));

        Map<String, Object> fields = new VehiclePlateParser().parse(raw, ParseOptions.defaults());

        assertEquals("京A12345", fields.get("plateNumber"));
    }

    @Test
    void extractsPlateWithSeparatorDot() {
        // 号牌实物带分隔点，OCR 原文是「川A·88888」，不能因此抽不到字段
        RawOcrResult raw = raw(line("川A·88888"));

        Map<String, Object> fields = new VehiclePlateParser().parse(raw, ParseOptions.defaults());

        assertEquals("川A88888", fields.get("plateNumber"));
        assertEquals(0.98, ((Number) fields.get("confidence")).doubleValue(), 0.001);
    }

    @Test
    void extractsPlateSplitIntoSeparateWords() {
        // 分隔点被单独识别成一个词时也要能拼回
        RawOcrResult raw = raw(line("川A", "·", "88888"));

        Map<String, Object> fields = new VehiclePlateParser().parse(raw, ParseOptions.defaults());

        assertEquals("川A88888", fields.get("plateNumber"));
    }

    @Test
    void extractsVehicleLicense() {
        RawOcrResult raw = raw(
                line("机动车行驶证"),
                line("号牌号码", "浙A1234D"),
                line("车辆类型", "小型轿车"),
                line("所有人", "李四"),
                line("车辆识别代号", "LSVAM4185C2100001"),
                line("发动机号码", "ABC123456"),
                line("注册日期", "2021年6月1日"));

        Map<String, Object> fields = new VehicleLicenseParser().parse(raw, ParseOptions.defaults());

        assertEquals("浙A1234D", fields.get("plateNumber"));
        assertEquals("小型轿车", fields.get("vehicleType"));
        assertEquals("李四", fields.get("owner"));
        assertEquals("LSVAM4185C2100001", fields.get("vin"));
        assertEquals("2021-06-01", fields.get("registerDate"));
    }
}
