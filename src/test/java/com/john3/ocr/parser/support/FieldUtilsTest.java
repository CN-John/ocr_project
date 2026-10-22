package com.john3.ocr.parser.support;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FieldUtilsTest {

    @Test
    void normalizesFullWidthAndSpaces() {
        assertEquals("名称:张三", FieldUtils.norm(" 名 称 ： 张 三 "));
        assertEquals("91330106MA2ABCDE0D", FieldUtils.norm("91330106MA2ABCDE0D"));
    }

    @Test
    void validatesCreditCode() {
        assertTrue(FieldUtils.isValidCreditCode("91330106MA2ABCDE0D"));
        assertFalse(FieldUtils.isValidCreditCode("91330106MA2ABCDE0X"));
        assertFalse(FieldUtils.isValidCreditCode("12345"));
    }

    @Test
    void validatesIdCard() {
        assertTrue(FieldUtils.isValidIdCard("110101199003071233"));
        assertFalse(FieldUtils.isValidIdCard("110101199003071234"));
        // 校验位为 X 的样例（原样例 11010119900307123x 校验位应为 3，属测试数据错误）
        assertTrue(FieldUtils.isValidIdCard("11010119900307125X"));
        // 末位 x 小写同样接受
        assertTrue(FieldUtils.isValidIdCard("11010119900307125x"));
    }

    @Test
    void validatesLuhn() {
        assertTrue(FieldUtils.luhnCheck("6222020000000007"));
        assertFalse(FieldUtils.luhnCheck("6222020000000008"));
        assertEquals("6222020000000007", FieldUtils.findBankCardNumber("卡号 6222 0200 0000 0007"));
    }

    @Test
    void normalizesDateAndAmount() {
        assertEquals("2020-01-01", FieldUtils.normalizeDate("2020年1月1日"));
        assertEquals("2026-10-01", FieldUtils.normalizeDate("2026.10.01"));
        assertEquals(1130.0, FieldUtils.normalizeAmount("¥1,130.00 元"), 0.001);
        assertEquals(1000.0, FieldUtils.normalizeAmount("人民币 1,000.00"), 0.001);
    }

    @Test
    void validatesPlate() {
        assertTrue(FieldUtils.isValidPlate("京A12345"));
        assertTrue(FieldUtils.isValidPlate("浙A1234D"));
        assertFalse(FieldUtils.isValidPlate("AB12345"));
        // 实物号牌的分隔点不应影响校验
        assertTrue(FieldUtils.isValidPlate("川A·88888"));
        assertTrue(FieldUtils.isValidPlate("川A-88888"));
    }

    @Test
    void stripsPlateSeparators() {
        assertEquals("川A88888", FieldUtils.stripPlateSeparators("川A·88888"));
        assertEquals("川A88888", FieldUtils.stripPlateSeparators("川 A · 88888"));
        assertEquals("川A88888", FieldUtils.stripPlateSeparators("川A•88888"));
        assertEquals("", FieldUtils.stripPlateSeparators(null));
    }

    @Test
    void repairsPlateSecondDigitMisreadAsZero() {
        // 发牌机关代号只能是字母，0 只可能来自 O（公安专段「O 牌」）
        assertEquals("鲁O5N555", FieldUtils.repairPlateSecondDigit("鲁05N555"));
        assertTrue(FieldUtils.isValidPlate("鲁O5N555"));
        // 本身合法的号牌不动
        assertEquals("鲁O12345", FieldUtils.repairPlateSecondDigit("鲁O12345"));
        assertEquals("京A12345", FieldUtils.repairPlateSecondDigit("京A12345"));
        // 其它位置的 0 不是发牌机关代号，不猜
        assertEquals("京A01234", FieldUtils.repairPlateSecondDigit("京A01234"));
        assertNull(FieldUtils.repairPlateSecondDigit(null));
    }
}
