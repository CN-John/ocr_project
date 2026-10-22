package com.john3.ocr.preprocess;

import com.john3.ocr.common.ErrorCode;
import com.john3.ocr.common.OcrException;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;

/**
 * 图像基础操作：解码、缩放、灰度、二值化、纠偏。
 * 仅依赖 JDK AWT/ImageIO，不引入 OpenCV 原生依赖，保证私有化部署零额外安装。
 */
public final class ImageOps {

    private ImageOps() {
    }

    public static BufferedImage read(byte[] data) {
        try (ByteArrayInputStream in = new ByteArrayInputStream(data)) {
            BufferedImage image = ImageIO.read(in);
            if (image == null) {
                throw new OcrException(ErrorCode.UNSUPPORTED_MEDIA_TYPE,
                        "无法解析图片内容，请确认格式为 JPG/PNG/BMP/TIFF/WEBP 之一");
            }
            return image;
        } catch (IOException ex) {
            throw new OcrException(ErrorCode.UNSUPPORTED_MEDIA_TYPE, "图片解码失败: " + ex.getMessage(), ex);
        }
    }

    public static BufferedImage resizeIfNeeded(BufferedImage src, int maxEdge) {
        int max = Math.max(src.getWidth(), src.getHeight());
        if (maxEdge <= 0 || max <= maxEdge) {
            return src;
        }
        double ratio = (double) maxEdge / max;
        int width = Math.max(1, (int) Math.round(src.getWidth() * ratio));
        int height = Math.max(1, (int) Math.round(src.getHeight() * ratio));
        BufferedImage dst = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = dst.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            g.drawImage(src, 0, 0, width, height, Color.WHITE, null);
        } finally {
            g.dispose();
        }
        return dst;
    }

    /**
     * 自动纠偏：用投影方差法在 [-3°, 3°] 内搜索最佳角度，幅度小于 0.3° 视为无需纠正。
     */
    public static BufferedImage deskew(BufferedImage src) {
        double angle = estimateSkewAngle(src);
        if (Math.abs(angle) < 0.3) {
            return src;
        }
        return rotate(src, angle);
    }

    static double estimateSkewAngle(BufferedImage src) {
        BufferedImage gray = toGray(downscale(src, 600));
        int width = gray.getWidth();
        int height = gray.getHeight();
        if (width < 40 || height < 40) {
            return 0;
        }
        int threshold = otsuThreshold(gray);
        int step = Math.max(1, Math.max(width, height) / 500);

        int[] xs = new int[width * height / (step * step) + 16];
        int[] ys = new int[xs.length];
        int count = 0;
        boolean overflow = false;
        for (int y = 0; y < height && !overflow; y += step) {
            for (int x = 0; x < width; x += step) {
                int rgb = gray.getRGB(x, y);
                int luma = rgb & 0xFF;
                if (luma < threshold) {
                    if (count == xs.length) {
                        overflow = true;
                        break;
                    }
                    xs[count] = x - width / 2;
                    ys[count] = y - height / 2;
                    count++;
                }
            }
        }
        if (count < (width * height / (step * step)) / 200) {
            return 0;
        }

        double bestAngle = 0;
        double bestScore = -1;
        int histSize = height * 3;
        int offset = height + height / 2;
        double[] hist = new double[histSize];
        for (double angle = -3.0; angle <= 3.0001; angle += 0.25) {
            double rad = Math.toRadians(angle);
            double sin = Math.sin(rad);
            double cos = Math.cos(rad);
            double sum = 0;
            double sumSq = 0;
            for (int i = 0; i < count; i++) {
                int projected = (int) Math.round(-xs[i] * sin + ys[i] * cos) + offset;
                if (projected < 0 || projected >= histSize) {
                    continue;
                }
                hist[projected] += 1;
            }
            for (int i = 0; i < histSize; i++) {
                if (hist[i] > 0) {
                    sum += hist[i];
                    sumSq += hist[i] * hist[i];
                    hist[i] = 0;
                }
            }
            double score = sum > 0 ? sumSq / (sum * sum) : 0;
            if (score > bestScore) {
                bestScore = score;
                bestAngle = angle;
            }
        }
        return bestAngle;
    }

    public static BufferedImage rotate(BufferedImage src, double degrees) {
        double rad = Math.toRadians(degrees);
        double sin = Math.abs(Math.sin(rad));
        double cos = Math.abs(Math.cos(rad));
        int width = src.getWidth();
        int height = src.getHeight();
        int newWidth = (int) Math.floor(width * cos + height * sin);
        int newHeight = (int) Math.floor(width * sin + height * cos);
        int type = src.getType() == BufferedImage.TYPE_CUSTOM ? BufferedImage.TYPE_INT_RGB : src.getType();
        BufferedImage dst = new BufferedImage(Math.max(1, newWidth), Math.max(1, newHeight), type);
        Graphics2D g = dst.createGraphics();
        try {
            g.setColor(Color.WHITE);
            g.fillRect(0, 0, dst.getWidth(), dst.getHeight());
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            AffineTransform transform = new AffineTransform();
            transform.translate(dst.getWidth() / 2.0, dst.getHeight() / 2.0);
            transform.rotate(rad);
            transform.translate(-width / 2.0, -height / 2.0);
            g.drawImage(src, transform, null);
        } finally {
            g.dispose();
        }
        return dst;
    }

    public static BufferedImage toGray(BufferedImage src) {
        if (src.getType() == BufferedImage.TYPE_BYTE_GRAY) {
            return src;
        }
        BufferedImage gray = new BufferedImage(src.getWidth(), src.getHeight(), BufferedImage.TYPE_BYTE_GRAY);
        Graphics2D g = gray.createGraphics();
        try {
            g.drawImage(src, 0, 0, null);
        } finally {
            g.dispose();
        }
        return gray;
    }

    public static BufferedImage binarize(BufferedImage src) {
        BufferedImage gray = toGray(src);
        int threshold = otsuThreshold(gray);
        BufferedImage dst = new BufferedImage(gray.getWidth(), gray.getHeight(), BufferedImage.TYPE_BYTE_GRAY);
        for (int y = 0; y < gray.getHeight(); y++) {
            for (int x = 0; x < gray.getWidth(); x++) {
                int luma = gray.getRGB(x, y) & 0xFF;
                int value = luma < threshold ? 0 : 255;
                dst.setRGB(x, y, (value << 16) | (value << 8) | value);
            }
        }
        return dst;
    }

    public static int otsuThreshold(BufferedImage gray) {
        int[] histogram = new int[256];
        int total = gray.getWidth() * gray.getHeight();
        for (int y = 0; y < gray.getHeight(); y++) {
            for (int x = 0; x < gray.getWidth(); x++) {
                histogram[gray.getRGB(x, y) & 0xFF]++;
            }
        }
        double sum = 0;
        for (int i = 0; i < 256; i++) {
            sum += i * (double) histogram[i];
        }
        double sumB = 0;
        int weightB = 0;
        double maxVariance = -1;
        int threshold = 128;
        for (int t = 0; t < 256; t++) {
            weightB += histogram[t];
            if (weightB == 0) {
                continue;
            }
            int weightF = total - weightB;
            if (weightF == 0) {
                break;
            }
            sumB += t * (double) histogram[t];
            double meanB = sumB / weightB;
            double meanF = (sum - sumB) / weightF;
            double variance = (double) weightB * weightF * (meanB - meanF) * (meanB - meanF);
            if (variance > maxVariance) {
                maxVariance = variance;
                threshold = t;
            }
        }
        return threshold;
    }

    private static BufferedImage downscale(BufferedImage src, int maxEdge) {
        int max = Math.max(src.getWidth(), src.getHeight());
        if (max <= maxEdge) {
            return src;
        }
        double ratio = (double) maxEdge / max;
        int width = Math.max(1, (int) Math.round(src.getWidth() * ratio));
        int height = Math.max(1, (int) Math.round(src.getHeight() * ratio));
        BufferedImage dst = new BufferedImage(width, height, BufferedImage.TYPE_BYTE_GRAY);
        Graphics2D g = dst.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.drawImage(src, 0, 0, width, height, null);
        } finally {
            g.dispose();
        }
        return dst;
    }

    public static byte[] toPng(BufferedImage image) {
        try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            ImageIO.write(image, "png", out);
            return out.toByteArray();
        } catch (IOException ex) {
            throw new OcrException(ErrorCode.INTERNAL_ERROR, "图片编码失败: " + ex.getMessage(), ex);
        }
    }
}
