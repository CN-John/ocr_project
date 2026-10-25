package com.john3.ocr.preprocess;

/**
 * 文件真实格式识别：只看文件头魔数，不信扩展名与 Content-Type。
 * <p>
 * 现实里常见「OIP-xxx.jpg 其实是 WebP」「.png 其实是 HTML 错误页」，扩展名并不可靠；
 * 而 JDK 的 ImageIO 没有 WebP / AVIF / HEIC 解码器，遇到这类文件只能交给边车（Pillow）处理。
 */
public enum ImageFormat {

    PDF("PDF", "application/pdf", true, false),
    JPEG("JPG", "image/jpeg", true, false),
    PNG("PNG", "image/png", true, false),
    BMP("BMP", "image/bmp", true, false),
    TIFF("TIFF", "image/tiff", true, false),
    GIF("GIF", "image/gif", false, true),
    WEBP("WEBP", "image/webp", false, true),
    AVIF("AVIF", "image/avif", false, true),
    HEIC("HEIC", "image/heic", false, false),
    UNKNOWN("未知", "application/octet-stream", false, false);

    private final String label;
    private final String mimeType;
    private final boolean jdkDecodable;
    private final boolean passThrough;

    ImageFormat(String label, String mimeType, boolean jdkDecodable, boolean passThrough) {
        this.label = label;
        this.mimeType = mimeType;
        this.jdkDecodable = jdkDecodable;
        this.passThrough = passThrough;
    }

    /** 展示名，用于日志与错误信息。 */
    public String getLabel() {
        return label;
    }

    public String getMimeType() {
        return mimeType;
    }

    /** JDK 自带 ImageIO 能否解码（JPG/PNG/BMP/TIFF/GIF 可以，WebP/AVIF/HEIC 不行）。 */
    public boolean isJdkDecodable() {
        return jdkDecodable;
    }

    /**
     * 是否需要原样透传给边车：JDK 解不了、而边车（Pillow）能解。
     * 注意名字是「透传」不是「边车能不能解」——JPEG 边车当然能解，但它走的是
     * JDK 解码 + 纠偏/缩放，不该透传。
     */
    public boolean isPassThrough() {
        return passThrough;
    }

    public static ImageFormat detect(byte[] data) {
        if (data == null || data.length < 12) {
            return UNKNOWN;
        }
        if (startsWith(data, 0, "%PDF")) {
            return PDF;
        }
        if (byteAt(data, 0) == 0xFF && byteAt(data, 1) == 0xD8) {
            return JPEG;
        }
        if (byteAt(data, 0) == 0x89 && startsWith(data, 1, "PNG")) {
            return PNG;
        }
        if (startsWith(data, 0, "GIF8")) {
            return GIF;
        }
        if (startsWith(data, 0, "BM")) {
            return BMP;
        }
        if ((byteAt(data, 0) == 0x49 && byteAt(data, 1) == 0x49 && byteAt(data, 2) == 0x2A && byteAt(data, 3) == 0x00)
                || (byteAt(data, 0) == 0x4D && byteAt(data, 1) == 0x4D && byteAt(data, 2) == 0x00 && byteAt(data, 3) == 0x2A)) {
            return TIFF;
        }
        if (startsWith(data, 0, "RIFF") && startsWith(data, 8, "WEBP")) {
            return WEBP;
        }
        if (startsWith(data, 4, "ftyp")) {
            String brand = new String(data, 8, 4, java.nio.charset.StandardCharsets.US_ASCII);
            if ("avif".equals(brand) || "avis".equals(brand)) {
                return AVIF;
            }
            if ("heic".equals(brand) || "heix".equals(brand) || "hevc".equals(brand)
                    || "hevx".equals(brand) || "mif1".equals(brand) || "msf1".equals(brand)) {
                return HEIC;
            }
        }
        return UNKNOWN;
    }

    private static int byteAt(byte[] data, int index) {
        return index < data.length ? data[index] & 0xFF : -1;
    }

    private static boolean startsWith(byte[] data, int offset, String ascii) {
        if (data.length < offset + ascii.length()) {
            return false;
        }
        for (int i = 0; i < ascii.length(); i++) {
            if ((data[offset + i] & 0xFF) != ascii.charAt(i)) {
                return false;
            }
        }
        return true;
    }
}
