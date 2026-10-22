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
            BufferedImage image = ImageOps.tryRead(data);
            if (image != null) {
                images.add(finish(image, 1, fileName));
            } else {
                images.add(passThrough(data, fileName, warnings));
            }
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

    /**
     * Java 侧解不了的格式（WebP / AVIF / GIF）原样交给边车：Pillow 能解，只是跳过了纠偏与缩放。
     * 完全认不出的内容（HTML 错误页、损坏文件、HEIC）仍按 415 拒绝，并在信息里给出实际识别到的格式。
     */
    private OcrImage passThrough(byte[] data, String fileName, List<String> warnings) {
        ImageFormat format = ImageFormat.detect(data);
        if (format.isEngineDecodable()) {
            log.warn("Java 无法解码 {}，已原样透传给识别引擎（跳过纠偏/缩放）file={} size={}B",
                    format.getLabel(), fileName, data.length);
            warnings.add("图像实际格式为 " + format.getLabel() + "，已跳过纠偏与缩放，原样交给识别引擎");
            return new OcrImage(data, format.getMimeType(), 0, 0, 1, fileName);
        }
        String detail;
        if (format.isJdkDecodable()) {
            detail = "文件头是 " + format.getLabel() + "，但内容无法解码，文件可能已损坏或下载不完整";
        } else if (format == ImageFormat.UNKNOWN) {
            detail = "无法识别文件内容，可能是损坏的文件或非图片";
        } else {
            detail = "检测到实际格式为 " + format.getLabel() + "，Java 服务不支持，请先转为 JPG/PNG 后上传";
        }
        throw new OcrException(ErrorCode.UNSUPPORTED_MEDIA_TYPE,
                "无法解析图片内容：" + detail + "（支持 JPG/PNG/BMP/TIFF/WEBP/GIF）");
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
