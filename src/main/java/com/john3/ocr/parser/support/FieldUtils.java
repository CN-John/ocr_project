package com.john3.ocr.parser.support;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 字段抽取通用工具：文本归一化、正则提取、证件号/金额校验。
 * 只做结构层面的清洗，不做业务规则判断。
 */
public final class FieldUtils {

    private static final Pattern ID_CARD_18 = Pattern.compile("\\d{17}[\\dXx]");
    private static final Pattern CREDIT_CODE_18 = Pattern.compile("[0-9A-HJ-NPQRTUWXY]{18}");
    private static final Pattern DATE_PATTERN = Pattern.compile(
            "(\\d{4})\\s*[年./-]\\s*(\\d{1,2})\\s*[月./-]\\s*(\\d{1,2})\\s*日?");
    private static final Pattern DATE_COMPACT = Pattern.compile("(?<!\\d)(\\d{4})(\\d{2})(\\d{2})(?!\\d)");
    private static final Pattern AMOUNT_PATTERN = Pattern.compile("[-+]?\\d{1,3}(?:,\\d{3})*(?:\\.\\d{1,2})?|[-+]?\\d+(?:\\.\\d{1,2})?");
    /** 号牌分隔符：间隔号、着重号、各种点、全角标点、连字符/短横线、下划线、波浪号、空白。 */
    private static final Pattern PLATE_SEPARATOR = Pattern.compile(
            "[\\s\\u00A0\\u00B7\\u2022\\u2027\\u2219\\u22C5\\u3002\\u30FB\\uFF61\\uFF65\\uFF0E\\uFF0D"
                    + "\\u2010\\u2011\\u2012\\u2013\\u2014\\u2015.\\-_~]+");

    /** 号牌首字：省份简称 + 使领馆。 */
    public static final String PLATE_PROVINCE = "京津沪渝冀豫云辽黑湘皖鲁新苏浙赣鄂桂甘晋蒙陕吉闽贵粤青藏川宁琼使领";

    /**
     * 号牌主体（省份简称之后的部分）：第 2 位是发牌机关代号，只可能是字母，
     * 但保留 O（公安专段「O 牌」，如 {@code 鲁O12345}）；序号 4~6 位，不含 I、O。
     */
    private static final String PLATE_BODY = "[A-HJ-PZ][A-HJ-NP-Z0-9]{4,6}";

    /**
     * 号牌扫描正则：第 2 位额外接受数字 0，先宽松取出候选，再用
     * {@link #repairPlateSecondDigit(String)} 校正 {@code 鲁05N555 → 鲁O5N555}。
     */
    public static final String PLATE_SCAN_REGEX = "[" + PLATE_PROVINCE + "][A-HJ-PZ0][A-HJ-NP-Z0-9]{4,6}";

    private static final int[] CREDIT_WEIGHTS = {1, 3, 9, 27, 19, 26, 16, 17, 20, 29, 25, 13, 8, 24, 10, 30, 28};
    private static final String CREDIT_CHARS = "0123456789ABCDEFGHJKLMNPQRTUWXY";
    private static final int[] ID_WEIGHTS = {7, 9, 10, 5, 8, 4, 2, 1, 6, 3, 7, 9, 10, 5, 8, 4, 2};
    private static final char[] ID_CHECK_CODES = "10X98765432".toCharArray();

    private FieldUtils() {
    }

    /**
     * 归一化：全角转半角、去除所有空白。字段匹配统一在归一化文本上进行。
     */
    public static String norm(String text) {
        if (text == null) {
            return "";
        }
        String half = toHalfWidth(text);
        return half.replaceAll("[\\s\\u00A0]+", "").trim();
    }

    public static String toHalfWidth(String text) {
        if (text == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(text.length());
        for (char c : text.toCharArray()) {
            if (c == '\u3000') {
                sb.append(' ');
            } else if (c >= '\uFF01' && c <= '\uFF5E') {
                sb.append((char) (c - 0xFEE0));
            } else {
                sb.append(c);
            }
        }
        String normalized = Normalizer.normalize(sb.toString(), Normalizer.Form.NFKC);
        return normalized.replace('：', ':').replace('，', ',')
                .replace('（', '(').replace('）', ')')
                .replace('　', ' ');
    }

    /** 去掉值前面常见的分隔符。 */
    public static String stripLeadingSeparators(String value) {
        if (value == null) {
            return null;
        }
        String result = value;
        while (!result.isEmpty()) {
            char c = result.charAt(0);
            if (c == ':' || c == ';' || c == ',' || c == '.' || c == '-' || c == '_'
                    || c == '、' || c == '。' || c == '/' || c == '*' || c == '#') {
                result = result.substring(1);
            } else {
                break;
            }
        }
        return result;
    }

    /** 去掉值尾部多余标点。 */
    public static String clean(String value) {
        if (value == null) {
            return null;
        }
        String result = stripLeadingSeparators(toHalfWidth(value).trim());
        if (result == null) {
            return null;
        }
        result = result.replaceAll("[;；,，。、\\s]+$", "").trim();
        return result.isEmpty() ? null : result;
    }

    public static boolean meaningful(String value) {
        if (value == null) {
            return false;
        }
        String trimmed = value.trim();
        if (trimmed.isEmpty()) {
            return false;
        }
        return trimmed.replaceAll("[\\s:;,.、。_\\-—()/]", "").length() > 0;
    }

    /**
     * 智能拼接：中文片段直接相连，纯 ASCII 片段之间补空格，避免破坏英文单词。
     */
    public static String smartJoin(Collection<String> parts) {
        StringBuilder sb = new StringBuilder();
        String previous = null;
        for (String part : parts) {
            if (part == null || part.isEmpty()) {
                continue;
            }
            if (previous != null && needsSpace(previous, part)) {
                sb.append(' ');
            }
            sb.append(part);
            previous = part;
        }
        return sb.toString();
    }

    private static boolean needsSpace(String previous, String next) {
        char a = previous.charAt(previous.length() - 1);
        char b = next.charAt(0);
        if (!isLatin(a) || !isLatin(b)) {
            return false;
        }
        return true;
    }

    private static boolean isLatin(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9');
    }

    public static String extractFirst(String text, String regex) {
        if (text == null || text.isEmpty()) {
            return null;
        }
        Matcher matcher = Pattern.compile(regex).matcher(text);
        if (matcher.find()) {
            return matcher.groupCount() >= 1 ? matcher.group(1) : matcher.group();
        }
        return null;
    }

    public static List<String> extractAll(String text, String regex) {
        List<String> results = new ArrayList<>();
        if (text == null || text.isEmpty()) {
            return results;
        }
        Matcher matcher = Pattern.compile(regex).matcher(text);
        while (matcher.find()) {
            results.add(matcher.groupCount() >= 1 ? matcher.group(1) : matcher.group());
        }
        return results;
    }

    /**
     * 日期归一化为 yyyy-MM-dd，无法识别时返回原值。
     */
    public static String normalizeDate(String raw) {
        String value = norm(raw);
        Matcher matcher = DATE_PATTERN.matcher(value);
        if (matcher.find()) {
            return String.format("%04d-%02d-%02d", Integer.parseInt(matcher.group(1)),
                    Integer.parseInt(matcher.group(2)), Integer.parseInt(matcher.group(3)));
        }
        matcher = DATE_COMPACT.matcher(value);
        if (matcher.find()) {
            int year = Integer.parseInt(matcher.group(1));
            int month = Integer.parseInt(matcher.group(2));
            int day = Integer.parseInt(matcher.group(3));
            if (year >= 1900 && year <= 2100 && month >= 1 && month <= 12 && day >= 1 && day <= 31) {
                return String.format("%04d-%02d-%02d", year, month, day);
            }
        }
        return clean(raw);
    }

    /**
     * 金额归一化为数值（去掉 ¥、千分位、元）。无法识别返回 null。
     */
    public static Double normalizeAmount(String raw) {
        if (raw == null) {
            return null;
        }
        String value = norm(raw).replace("¥", "").replace("￥", "")
                .replace("元", "").replace("RMB", "").replace("人民币", "");
        Matcher matcher = AMOUNT_PATTERN.matcher(value);
        String best = null;
        while (matcher.find()) {
            best = matcher.group();
        }
        if (best == null) {
            return null;
        }
        try {
            return Double.parseDouble(best.replace(",", ""));
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    public static String digitsOnly(String text) {
        return text == null ? null : text.replaceAll("\\D", "");
    }

    /**
     * 18 位统一社会信用代码校验（GB 32100-2015），用于过滤误识别的数字串。
     */
    public static boolean isValidCreditCode(String code) {
        if (code == null) {
            return false;
        }
        String normalized = code.trim().toUpperCase();
        if (!CREDIT_CODE_18.matcher(normalized).matches()) {
            return false;
        }
        int sum = 0;
        for (int i = 0; i < 17; i++) {
            int index = CREDIT_CHARS.indexOf(normalized.charAt(i));
            if (index < 0) {
                return false;
            }
            sum += index * CREDIT_WEIGHTS[i];
        }
        int check = 31 - sum % 31;
        if (check == 31) {
            check = 0;
        }
        return CREDIT_CHARS.charAt(check) == normalized.charAt(17);
    }

    /**
     * 18 位身份证号校验（GB 11643），同时校验出生日期合理性。
     */
    public static boolean isValidIdCard(String id) {
        if (id == null) {
            return false;
        }
        String normalized = id.trim().toUpperCase();
        if (!ID_CARD_18.matcher(normalized).matches()) {
            return false;
        }
        int sum = 0;
        for (int i = 0; i < 17; i++) {
            sum += (normalized.charAt(i) - '0') * ID_WEIGHTS[i];
        }
        if (ID_CHECK_CODES[sum % 11] != normalized.charAt(17)) {
            return false;
        }
        int year = Integer.parseInt(normalized.substring(6, 10));
        int month = Integer.parseInt(normalized.substring(10, 12));
        int day = Integer.parseInt(normalized.substring(12, 14));
        return year >= 1900 && year <= 2100 && month >= 1 && month <= 12 && day >= 1 && day <= 31;
    }

    /**
     * 银行卡 Luhn 校验，用于从文本中挑出真正的卡号而非任意数字串。
     */
    public static boolean luhnCheck(String number) {
        if (number == null) {
            return false;
        }
        String digits = number.replaceAll("\\D", "");
        if (digits.length() < 12 || digits.length() > 19) {
            return false;
        }
        int sum = 0;
        boolean doubleDigit = false;
        for (int i = digits.length() - 1; i >= 0; i--) {
            int digit = digits.charAt(i) - '0';
            if (doubleDigit) {
                digit *= 2;
                if (digit > 9) {
                    digit -= 9;
                }
            }
            sum += digit;
            doubleDigit = !doubleDigit;
        }
        return sum % 10 == 0;
    }

    /**
     * 去掉号牌上的分隔符号：发牌机关代号与序号之间的分隔点（{@code 川A·88888}）、
     * OCR 常把分隔点识别成的小圆点/短横线/下划线，以及空白。
     * 这些字符会把「省份简称 + 字母 + 序号」的正则切断，导致整块号牌匹配不上。
     */
    public static String stripPlateSeparators(String text) {
        if (text == null) {
            return "";
        }
        return PLATE_SEPARATOR.matcher(text).replaceAll("");
    }

    public static boolean isValidPlate(String plate) {
        return plate != null && stripPlateSeparators(plate).matches(
                "[" + PLATE_PROVINCE + "]" + PLATE_BODY);
    }

    /**
     * 修正第 2 位（发牌机关代号）被认成数字 0 的号牌。
     * <p>
     * 发牌机关代号只可能是字母，而号牌字体里 {@code O} 与 {@code 0} 几乎同形，
     * OCR 常把公安专段的 {@code 鲁O5N555} 认成 {@code 鲁05N555}。
     * 这里只做 {@code 0 → O} 这一种高置信度映射，其余数字不猜（{@code 1} 可能对应 I/J/L 等多种情形）。
     * 校正后会重新校验，不合法则原样返回。
     */
    public static String repairPlateSecondDigit(String plate) {
        if (plate == null || plate.length() < 6 || plate.charAt(1) != '0') {
            return plate;
        }
        String repaired = plate.charAt(0) + "O" + plate.substring(2);
        return isValidPlate(repaired) ? repaired : plate;
    }

    /**
     * 在文本中查找最长的合法卡号（优先通过 Luhn 校验）。
     */
    public static String findBankCardNumber(String text) {
        List<String> candidates = extractAll(norm(text), "(?<!\\d)(\\d{16,19})(?!\\d)");
        for (String candidate : candidates) {
            if (luhnCheck(candidate)) {
                return candidate;
            }
        }
        for (String candidate : extractAll(norm(text), "(?<!\\d)(\\d{12,19})(?!\\d)")) {
            if (luhnCheck(candidate)) {
                return candidate;
            }
        }
        return null;
    }

    public static String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        return null;
    }
}
