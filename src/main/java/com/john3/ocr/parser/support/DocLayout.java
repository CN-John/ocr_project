package com.john3.ocr.parser.support;

import com.john3.ocr.model.BoundingBox;
import com.john3.ocr.model.OcrWord;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 版面文本模型：把 words 还原成“行”，提供「标签右侧取值 / 标签下方取值」两类抽取能力。
 * <p>
 * 这是所有 Parser 的公共基础：证件类版式的字段几乎都是「标签 + 右侧值」或「标签 + 下方值」。
 */
public class DocLayout {

    /**
     * 常见字段标签，用于在“同一行内”判断下一段文字是否已经是新字段，
     * 避免把「法定代表人 张三 注册资本 100万」这类并排字段串成一个值。
     */
    private static final List<String> LABEL_HINTS = List.of(
            "名称", "企业名称", "类型", "企业类型", "法定代表人", "注册资本", "成立日期",
            "住所", "经营场所", "经营范围", "营业期限", "登记机关", "统一社会信用代码", "核准日期",
            "姓名", "性别", "民族", "出生", "出生日期", "住址", "公民身份号码", "签发机关",
            "有效期限", "国籍", "证号", "档案编号", "准驾车型", "初次领证日期", "发证机关",
            "号牌号码", "车辆类型", "所有人", "使用性质", "品牌型号", "车辆识别代号",
            "发动机号码", "注册日期", "发证日期", "核定载人数", "总质量",
            "发票代码", "发票号码", "开票日期", "购买方名称", "销售方名称", "纳税人识别号",
            "合计", "税额", "价税合计", "校验码", "卡号", "银行卡号", "持卡人", "有效期"
    );

    private final List<DocLine> lines;
    private final int medianHeight;
    private final List<OcrWord> words;

    private DocLayout(List<DocLine> lines, List<OcrWord> words, int medianHeight) {
        this.lines = lines;
        this.words = words;
        this.medianHeight = medianHeight;
    }

    public static DocLayout of(List<OcrWord> input) {
        List<OcrWord> words = new ArrayList<>();
        if (input != null) {
            for (OcrWord word : input) {
                if (word == null || word.getText() == null || word.getText().trim().isEmpty()) {
                    continue;
                }
                if (word.getBox() == null) {
                    word.setBox(new BoundingBox());
                }
                words.add(word);
            }
        }
        if (words.isEmpty()) {
            return new DocLayout(new ArrayList<>(), words, 10);
        }

        int medianHeight = medianHeight(words);
        int tolerance = Math.max(6, (int) Math.round(medianHeight * 0.6));

        words.sort(Comparator.comparingInt((OcrWord w) -> w.getBox().centerY()));
        List<List<OcrWord>> groups = new ArrayList<>();
        List<OcrWord> current = new ArrayList<>();
        long currentSum = 0;
        for (OcrWord word : words) {
            if (current.isEmpty()) {
                current.add(word);
                currentSum = word.getBox().centerY();
                continue;
            }
            int averageY = (int) (currentSum / current.size());
            if (Math.abs(word.getBox().centerY() - averageY) <= tolerance) {
                current.add(word);
                currentSum += word.getBox().centerY();
            } else {
                groups.add(current);
                current = new ArrayList<>();
                current.add(word);
                currentSum = word.getBox().centerY();
            }
        }
        if (!current.isEmpty()) {
            groups.add(current);
        }

        List<DocLine> lines = new ArrayList<>();
        for (List<OcrWord> group : groups) {
            lines.add(new DocLine(group));
        }
        lines.sort(Comparator.comparingInt((DocLine line) -> line.getBox().getY1()));
        return new DocLayout(lines, words, medianHeight);
    }

    private static int medianHeight(List<OcrWord> words) {
        List<Integer> heights = new ArrayList<>();
        for (OcrWord word : words) {
            int height = word.getBox().height();
            if (height > 0) {
                heights.add(height);
            }
        }
        if (heights.isEmpty()) {
            return 10;
        }
        heights.sort(Integer::compareTo);
        return heights.get(heights.size() / 2);
    }

    public List<DocLine> getLines() {
        return lines;
    }

    public List<OcrWord> getWords() {
        return words;
    }

    public String text() {
        StringBuilder sb = new StringBuilder();
        for (DocLine line : lines) {
            if (sb.length() > 0) {
                sb.append('\n');
            }
            sb.append(line.text());
        }
        return sb.toString();
    }

    /** 去空白全文，用于跨行正则匹配。 */
    public String compactText() {
        return FieldUtils.norm(text());
    }

    public DocLine lineContaining(String... labels) {
        for (DocLine line : lines) {
            for (String label : labels) {
                if (line.contains(label)) {
                    return line;
                }
            }
        }
        return null;
    }

    /**
     * 取标签右侧的值。支持三种版式：
     * <ol>
     *   <li>标签与值同框（{@code "法定代表人张三"}）；</li>
     *   <li>标签与值分框，取右侧紧邻文字；</li>
     *   <li>标签本身被 OCR 拆成两个框——营业执照「名&nbsp;&nbsp;&nbsp;&nbsp;称」这类
     *       大字距标签常被切成「名」+「称上海某某公司」或「类」+「型」，这里用
     *       「前半截 + 下一词开头」与「缺首字的尾字」两种合并规则还原。</li>
     * </ol>
     * 遇到明显跨列的空隙或下一个标签即停止，避免吞掉相邻字段。
     */
    public String valueAfterLabel(String... labels) {
        for (DocLine line : lines) {
            List<OcrWord> lineWords = line.getWords();
            for (int i = 0; i < lineWords.size(); i++) {
                String wordText = FieldUtils.norm(lineWords.get(i).getText());
                if (wordText.isEmpty()) {
                    continue;
                }
                for (String label : labels) {
                    String normLabel = FieldUtils.norm(label);
                    if (normLabel.isEmpty()) {
                        continue;
                    }
                    int index = wordText.indexOf(normLabel);
                    if (index >= 0) {
                        String remainder = FieldUtils.stripLeadingSeparators(
                                wordText.substring(index + normLabel.length()));
                        if (FieldUtils.meaningful(remainder)) {
                            return FieldUtils.clean(remainder);
                        }
                        String joined = collectRight(lineWords, i);
                        if (FieldUtils.meaningful(joined)) {
                            return FieldUtils.clean(joined);
                        }
                        continue;
                    }
                    // 本词是标签的前半截，后半截粘在下一个词开头：「名」+「称上海某某公司」
                    if (isLabelHead(wordText, normLabel) && i + 1 < lineWords.size()) {
                        String next = FieldUtils.norm(lineWords.get(i + 1).getText());
                        String tail = normLabel.substring(wordText.length());
                        if (next.startsWith(tail)) {
                            String remainder = FieldUtils.stripLeadingSeparators(next.substring(tail.length()));
                            if (FieldUtils.meaningful(remainder)) {
                                return FieldUtils.clean(remainder);
                            }
                            String joined = collectRight(lineWords, i + 1);
                            if (FieldUtils.meaningful(joined)) {
                                return FieldUtils.clean(joined);
                            }
                        }
                    }
                    // 本词是标签的尾字，首字被漏检：「型」对「类型」、「所」对「住所」
                    if (isLabelTail(wordText, normLabel)) {
                        String joined = collectRight(lineWords, i);
                        if (FieldUtils.meaningful(joined)) {
                            return FieldUtils.clean(joined);
                        }
                    }
                }
            }
        }
        return null;
    }

    /** 本词是标签的前半截，且只差一个字（「名」对「名称」）。 */
    private static boolean isLabelHead(String wordText, String normLabel) {
        return normLabel.length() == wordText.length() + 1 && normLabel.startsWith(wordText);
    }

    /** 本词是标签的后半截，且只差一个字（「型」对「类型」）。 */
    private static boolean isLabelTail(String wordText, String normLabel) {
        return normLabel.length() == wordText.length() + 1 && normLabel.endsWith(wordText);
    }

    /**
     * 收集标签右侧同一栏内的文字。
     * <p>间距阈值按字高的倍数算（不用行高——行高会被印章残字这类异常高瘦框撑大），
     * 同时跳过异常高瘦框本身，避免把红色印章切出来的碎片当成字段值。
     */
    private String collectRight(List<OcrWord> lineWords, int labelIndex) {
        List<String> parts = new ArrayList<>();
        int lastX2 = lineWords.get(labelIndex).getBox().getX2();
        int maxGap = maxInlineGap();
        for (int j = labelIndex + 1; j < lineWords.size(); j++) {
            OcrWord word = lineWords.get(j);
            if (isOutlierWord(word)) {
                continue;
            }
            String text = FieldUtils.norm(word.getText());
            if (isLikelyLabel(text)) {
                break;
            }
            int gap = word.getBox().getX1() - lastX2;
            if (gap > maxGap) {
                break;
            }
            parts.add(word.getText());
            lastX2 = word.getBox().getX2();
        }
        return FieldUtils.smartJoin(parts);
    }

    private int maxInlineGap() {
        return Math.max(60, medianHeight * 3);
    }

    /**
     * 异常高瘦框：正常文字框高度接近字高，印章弧线、竖排残字会被 OCR 切成
     * 远高于字高的窄框。这类框直接参与取值只会污染结果。
     */
    private boolean isOutlierWord(OcrWord word) {
        int height = word.getBox().height();
        return height > Math.max(medianHeight * 18 / 10, medianHeight + 12);
    }

    private boolean isLikelyLabel(String text) {
        if (text.endsWith(":") || text.endsWith("：")) {
            return true;
        }
        for (String hint : LABEL_HINTS) {
            if (text.equals(hint)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 取标签下方若干行的值（地址、经营范围等跨行字段）。
     * <p>只收集与标签处于同一栏的文字：营业执照这类左右并排版式里，
     * 「经营范围」占左栏七行，右栏同时并列着「住所」，整行拼接会把两栏串成一段乱序文本。
     */
    public String valueBelow(String label, int maxLines, String... stopLabels) {
        DocLine anchor = lineContaining(label);
        if (anchor == null) {
            return null;
        }
        int index = lines.indexOf(anchor);
        int rightLimit = columnRightOf(anchor, label) + maxInlineGap();
        List<String> parts = new ArrayList<>();
        int lastBottom = anchor.getBox().getY2();
        int maxGap = Math.max(20, medianHeight * 3);
        for (int i = index + 1; i < lines.size() && parts.size() < maxLines; i++) {
            DocLine line = lines.get(i);
            if (line.getBox().getY1() - lastBottom > maxGap) {
                break;
            }
            String inColumn = textInColumn(line, rightLimit);
            if (isStopLine(FieldUtils.norm(inColumn), stopLabels)) {
                break;
            }
            if (!FieldUtils.meaningful(inColumn)) {
                continue;
            }
            parts.add(inColumn);
            lastBottom = line.getBox().getY2();
        }
        return parts.isEmpty() ? null : FieldUtils.clean(FieldUtils.smartJoin(parts));
    }

    /** 只保留右边界之内的文字，并剔除印章残字。 */
    private String textInColumn(DocLine line, int rightLimit) {
        List<String> parts = new ArrayList<>();
        for (OcrWord word : line.getWords()) {
            if (isOutlierWord(word)) {
                continue;
            }
            if (word.getBox().getX1() > rightLimit) {
                continue;
            }
            parts.add(word.getText());
        }
        return FieldUtils.smartJoin(parts);
    }

    /**
     * 标签所在行的同一栏右边界：从标签向右按间距连续收词，遇到跨栏空隙即停。
     * 用于把多行字段限制在自己那一栏内。
     * <p>如果标签右侧本来就没有同栏文字（标签与值分处上下两行），边界无从判断，
     * 返回「不限制」，让 {@link #valueBelow} 退回到整行取值——单栏版式必须保持原行为。
     */
    private int columnRightOf(DocLine anchor, String label) {
        List<OcrWord> words = anchor.getWords();
        String normLabel = FieldUtils.norm(label);
        int labelIndex = -1;
        for (int i = 0; i < words.size(); i++) {
            if (FieldUtils.norm(words.get(i).getText()).contains(normLabel)) {
                labelIndex = i;
                break;
            }
        }
        if (labelIndex < 0) {
            return Integer.MAX_VALUE / 4;
        }
        int lastX2 = words.get(labelIndex).getBox().getX2();
        boolean extended = false;
        int maxGap = maxInlineGap();
        for (int j = labelIndex + 1; j < words.size(); j++) {
            OcrWord word = words.get(j);
            if (isOutlierWord(word)) {
                continue;
            }
            if (isLikelyLabel(FieldUtils.norm(word.getText()))) {
                break;
            }
            if (word.getBox().getX1() - lastX2 > maxGap) {
                break;
            }
            lastX2 = word.getBox().getX2();
            extended = true;
        }
        return extended ? lastX2 : Integer.MAX_VALUE / 4;
    }

    /**
     * 标签右侧值 + 下方续行（用于地址、经营范围这类可能折行的字段）。
     */
    public String valueWithContinuation(String label, int extraLines, String... stopLabels) {
        String first = valueAfterLabel(label);
        String below = valueBelow(label, extraLines, stopLabels);
        if (first == null) {
            return below;
        }
        if (below == null) {
            return first;
        }
        // 同一段文字既出现在标签右侧又出现在下一行时，避免重复拼接
        if (first.contains(below) || below.contains(first)) {
            return first;
        }
        return FieldUtils.clean(first + below);
    }

    private boolean isStopLine(String compact, String... stopLabels) {
        for (String stop : stopLabels) {
            if (compact.startsWith(stop) || compact.contains(stop + ":")) {
                return true;
            }
        }
        return false;
    }

    /** 全文首个命中正则的片段。 */
    public String firstRegex(String regex) {
        return FieldUtils.extractFirst(compactText(), regex);
    }

    public List<String> allRegex(String regex) {
        return FieldUtils.extractAll(compactText(), regex);
    }

    public int lineCount() {
        return lines.size();
    }

    public int medianHeight() {
        return medianHeight;
    }
}
