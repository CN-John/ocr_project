package com.john3.ocr.parser.impl;

import com.john3.ocr.model.OcrWord;
import com.john3.ocr.model.RawOcrResult;
import com.john3.ocr.parser.DocTypes;
import com.john3.ocr.parser.ParseOptions;
import com.john3.ocr.parser.support.DocLayout;
import com.john3.ocr.parser.support.DocLine;
import com.john3.ocr.parser.support.FieldUtils;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 身份证（正/反面）：版式固定，按面分别抽取。
 * 正面为人像面（姓名/性别/民族/出生/住址/公民身份号码），反面为签发机关/有效期限。
 * <p>
 * 实测照片经常不是正放的：手机翻拍会带 90°/180° 旋转，PaddleOCR 的行方向分类会把每一行
 * 的朝向纠正过来（文字仍然可读），但<b>行与行的先后、行内左右顺序</b>是图片上的顺序。
 * 于是「性别」与「男」、「住址」与门牌续行会被切到标签的另一侧，只向右/向下取值就会丢字段。
 * 本类对这两处做了邻域兜底，其余字段按标签右/下取值即可。
 */
@Component
public class IdCardParser extends AbstractParser {

    private static final String[] STOP_LABELS = {
            "公民身份号码", "签发机关", "有效期限", "姓名", "性别", "民族", "出生", "住址"
    };

    /** 地址续行的形态特征：门牌、单元、楼栋、小区等。用于把被切散的门牌段拼回住址。 */
    private static final Pattern ADDRESS_TAIL = Pattern.compile(
            ".*(号|单元|楼|室|栋|座|组|村|院|巷|大道|路|街|镇|乡|小区).*");

    private static final Pattern LONG_DIGITS = Pattern.compile("\\d{15,}");
    private static final Pattern DATE_LIKE = Pattern.compile(".*[年月日].*");

    @Override
    public String docType() {
        return DocTypes.ID_CARD;
    }

    @Override
    public List<String> aliases() {
        return List.of("身份证", "idcard");
    }

    @Override
    public Map<String, Object> parse(RawOcrResult raw, ParseOptions options) {
        return parseBestPage(raw, options, (layout, page) -> {
            Map<String, Object> fields = fields();
            String compact = layout.compactText();
            boolean back = compact.contains("签发机关") && !compact.contains("姓名");
            fields.put("side", back ? "back" : "front");

            if (back) {
                put(fields, "issuingAuthority", FieldUtils.clean(
                        layout.valueAfterLabel("签发机关", "签发机构")));
                put(fields, "validPeriod", FieldUtils.clean(
                        layout.valueAfterLabel("有效期限", "有效期")));
                return fields;
            }

            put(fields, "name", FieldUtils.clean(layout.valueAfterLabel("姓名")));
            put(fields, "gender", gender(layout));
            put(fields, "ethnicity", FieldUtils.clean(layout.valueAfterLabel("民族")));
            put(fields, "birthDate", FieldUtils.normalizeDate(layout.valueAfterLabel("出生", "出生日期")));
            put(fields, "address", address(layout));
            put(fields, "idNumber", idNumber(layout));
            return fields;
        });
    }

    private String gender(DocLayout layout) {
        String value = layout.valueAfterLabel("性别");
        String hit = genderOf(value);
        if (hit != null) {
            return hit;
        }
        String nearest = nearestGenderWord(layout);
        if (nearest != null) {
            return nearest;
        }
        // 既没有 男/女 也没有可用的右邻文字：标签右侧的短词（如「姓名」这类相邻标签残留）不当作性别
        String normalized = FieldUtils.norm(value);
        return normalized.length() <= 3 ? FieldUtils.clean(value) : null;
    }

    private static String genderOf(String value) {
        if (value == null) {
            return null;
        }
        String normalized = FieldUtils.norm(value);
        if (normalized.contains("男")) {
            return "男";
        }
        if (normalized.contains("女")) {
            return "女";
        }
        return null;
    }

    /**
     * 「性别」与「男/女」被切成两行（或中间隔着「民族」这类标签）时，取离标签最近的 男/女。
     * 身份证正面 男/女 只作为独立单字出现一次，按距离兜底的误判风险很低。
     */
    private String nearestGenderWord(DocLayout layout) {
        OcrWord label = labelWord(layout, "性别");
        int maxGap = Math.max(80, layout.medianHeight() * 6);
        String best = null;
        int bestScore = Integer.MAX_VALUE;
        for (OcrWord word : layout.getWords()) {
            String text = FieldUtils.norm(word.getText());
            if (!"男".equals(text) && !"女".equals(text)) {
                continue;
            }
            int score = 0;
            if (label != null) {
                int dy = Math.abs(word.getBox().centerY() - label.getBox().centerY());
                if (dy > maxGap) {
                    continue;
                }
                score = dy * 4 + Math.abs(word.getBox().centerX() - label.getBox().centerX());
            }
            if (score < bestScore) {
                bestScore = score;
                best = text;
            }
        }
        return best;
    }

    /**
     * 住址 = 标签右/下方取值 + 被切到标签左侧或邻近整行的门牌续段。
     * <p>
     * 例如照片旋转后 OCR 给出「…大道」一行、「1441号2单元3-2」另一行（甚至落在标签行左边），
     * 只取标签右侧就会得到「重庆市万州区厦门大道」，丢掉门牌号。
     */
    private String address(DocLayout layout) {
        String merged = layout.valueWithContinuation("住址", 2, STOP_LABELS);
        for (String fragment : addressFragments(layout)) {
            merged = appendAddress(merged, fragment);
        }
        return FieldUtils.clean(merged);
    }

    private static String appendAddress(String current, String fragment) {
        if (fragment == null || fragment.isEmpty()) {
            return current;
        }
        if (current == null || current.isEmpty()) {
            return fragment;
        }
        // 续段已被 valueWithContinuation 拼进去时不要重复追加
        if (current.contains(fragment) || fragment.contains(current)) {
            return current;
        }
        return current + fragment;
    }

    private List<String> addressFragments(DocLayout layout) {
        List<String> fragments = new ArrayList<>();
        DocLine anchor = layout.lineContaining("住址");
        if (anchor == null) {
            return fragments;
        }
        int anchorY = anchor.getBox().centerY();
        int maxGap = Math.max(60, layout.medianHeight() * 4);

        // 1) 同一行内、住在「住址」标签左侧的续段
        OcrWord label = labelWord(anchor, "住址");
        if (label != null) {
            for (OcrWord word : anchor.getWords()) {
                if (word == label) {
                    break;
                }
                int gap = label.getBox().getX1() - word.getBox().getX2();
                if (gap >= 0 && gap <= maxGap
                        && looksLikeAddressTail(FieldUtils.norm(word.getText()))) {
                    fragments.add(FieldUtils.clean(word.getText()));
                }
            }
        }

        // 2) 紧贴标签行的整行续段（照片旋转后可能出现在标签行上方）
        List<DocLine> nearby = new ArrayList<>();
        for (DocLine line : layout.getLines()) {
            if (line == anchor) {
                continue;
            }
            if (Math.abs(line.getBox().centerY() - anchorY) > maxGap) {
                continue;
            }
            if (!looksLikeAddressTail(line.compact())) {
                continue;
            }
            nearby.add(line);
        }
        nearby.sort(Comparator.comparingInt(
                (DocLine line) -> Math.abs(line.getBox().centerY() - anchorY)));
        for (DocLine line : nearby) {
            fragments.add(FieldUtils.clean(line.text()));
        }
        return fragments;
    }

    /** 是不是一段「地址尾巴」：带门牌/单元等特征，且不是字段标签、日期、长数字串。 */
    private static boolean looksLikeAddressTail(String compact) {
        if (compact == null || compact.isEmpty()) {
            return false;
        }
        if (isFieldLine(compact) || DATE_LIKE.matcher(compact).matches()) {
            return false;
        }
        if (LONG_DIGITS.matcher(compact).find()) {
            return false;
        }
        if (compact.replaceAll("\\D", "").length() > 12) {
            return false;
        }
        return ADDRESS_TAIL.matcher(compact).matches();
    }

    /** 整行以字段标签开头（含被 OCR 粘成「住址重庆市…」的形态）。 */
    private static boolean isFieldLine(String compact) {
        for (String stop : STOP_LABELS) {
            if (compact.startsWith(stop)) {
                return true;
            }
        }
        return compact.contains("公民身份号码") || compact.contains("签发机关")
                || compact.contains("有效期限");
    }

    private static OcrWord labelWord(DocLine line, String label) {
        for (OcrWord word : line.getWords()) {
            if (FieldUtils.norm(word.getText()).contains(label)) {
                return word;
            }
        }
        return null;
    }

    private static OcrWord labelWord(DocLayout layout, String label) {
        for (DocLine line : layout.getLines()) {
            OcrWord word = labelWord(line, label);
            if (word != null) {
                return word;
            }
        }
        return null;
    }

    private String idNumber(DocLayout layout) {
        List<String> candidates = layout.allRegex("\\d{17}[\\dXx]");
        for (String candidate : candidates) {
            if (FieldUtils.isValidIdCard(candidate)) {
                return candidate.toUpperCase();
            }
        }
        String labeled = FieldUtils.norm(layout.valueAfterLabel("公民身份号码", "身份号码", "身份证号"));
        if (labeled.matches("\\d{17}[\\dXx]")) {
            return labeled.toUpperCase();
        }
        return candidates.isEmpty() ? null : candidates.get(0).toUpperCase();
    }
}
