package com.john3.ocr.preprocess;

import com.john3.ocr.model.OcrImage;

import java.util.ArrayList;
import java.util.List;

/**
 * 预处理产物：逐页图片 + 预处理阶段的告警（如页数截断）。
 */
public class PreprocessResult {

    private final List<OcrImage> images;
    private final List<String> warnings;
    private final boolean truncated;

    public PreprocessResult(List<OcrImage> images, List<String> warnings, boolean truncated) {
        this.images = images == null ? new ArrayList<>() : images;
        this.warnings = warnings == null ? new ArrayList<>() : warnings;
        this.truncated = truncated;
    }

    public List<OcrImage> getImages() {
        return images;
    }

    public List<String> getWarnings() {
        return warnings;
    }

    public boolean isTruncated() {
        return truncated;
    }

    public int pageCount() {
        return images.size();
    }
}
