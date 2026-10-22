package com.john3.ocr.preprocess;

import com.john3.ocr.common.ErrorCode;
import com.john3.ocr.common.OcrException;
import com.john3.ocr.config.OcrProperties;
import com.john3.ocr.model.OcrImage;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException;
import org.apache.pdfbox.rendering.ImageType;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * 预处理层：格式归一（PDF→逐页图）、多页切片、纠偏、缩放、可选二值化。
 * 输出统一为 PNG 字节流，屏蔽上层对文件格式的差异。
 */
@Component
public class FilePreprocessor {

    private static final Logger log = LoggerFactory.getLogger(FilePreprocessor.class);

    private final OcrProperties properties;

    public FilePreprocessor(OcrProperties properties) {
        this.properties = properties;
    }

    public PreprocessResult toImages(byte[] data, String fileName, String contentType) {
        List<String> warnings = new ArrayList<>();
        List<OcrImage> images = new ArrayList<>();
        boolean truncated = false;

        if (isPdf(data, fileName, contentType)) {
            try (PDDocument document = PDDocument.load(data)) {
                int total = document.getNumberOfPages();
                int maxPages = Math.max(1, properties.getPreprocess().getMaxPages());
                int renderPages = Math.min(total, maxPages);
                truncated = total > maxPages;
                if (truncated) {
                    warnings.add("PDF 共 " + total + " 页，超过单次上限 " + maxPages + " 页，仅处理前 " + renderPages + " 页");
                }
                PDFRenderer renderer = new PDFRenderer(document);
                for (int i = 0; i < renderPages; i++) {
                    BufferedImage image = renderer.renderImageWithDPI(i, properties.getPreprocess().getDpi(),
                            ImageType.RGB);
                    images.add(finish(image, i + 1, fileName));
                }
            } catch (InvalidPasswordException ex) {
                throw new OcrException(ErrorCode.BAD_REQUEST, "PDF 已加密，请先解除密码后上传", ex);
            } catch (IOException ex) {
                throw new OcrException(ErrorCode.BAD_REQUEST, "PDF 解析失败: " + ex.getMessage(), ex);
            }
        } else {
            BufferedImage image = ImageOps.read(data);
            images.add(finish(image, 1, fileName));
        }

        if (images.isEmpty()) {
            throw new OcrException(ErrorCode.BAD_REQUEST, "文件中没有可识别的页面");
        }
        log.debug("预处理完成 file={} 原始页数={} 输出页数={}", fileName, images.size(), images.size());
        return new PreprocessResult(images, warnings, truncated);
    }

    private OcrImage finish(BufferedImage source, int pageNo, String fileName) {
        BufferedImage image = ImageOps.resizeIfNeeded(source, properties.getPreprocess().getMaxEdge());
        if (properties.getPreprocess().isDeskew()) {
            image = ImageOps.deskew(image);
        }
        if (properties.getPreprocess().isBinarize()) {
            image = ImageOps.binarize(image);
        }
        byte[] png = ImageOps.toPng(image);
        return new OcrImage(png, "image/png", image.getWidth(), image.getHeight(), pageNo, fileName);
    }

    private boolean isPdf(byte[] data, String fileName, String contentType) {
        if (contentType != null && contentType.toLowerCase().contains("pdf")) {
            return true;
        }
        String lower = fileName == null ? "" : fileName.toLowerCase();
        if (lower.endsWith(".pdf")) {
            return true;
        }
        return data.length > 4 && data[0] == '%' && data[1] == 'P' && data[2] == 'D' && data[3] == 'F';
    }
}
