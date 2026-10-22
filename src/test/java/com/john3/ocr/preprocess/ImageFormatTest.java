package com.john3.ocr.preprocess;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ImageFormatTest {

    @Test
    void detectsCommonFormats() {
        assertEquals(ImageFormat.JPEG, ImageFormat.detect(bytes(0xFF, 0xD8, 0xFF, 0xE0, 0, 0, 0, 0, 0, 0, 0, 0)));
        assertEquals(ImageFormat.PNG, ImageFormat.detect(bytes(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 0)));
        assertEquals(ImageFormat.PDF, ImageFormat.detect(ascii("%PDF-1.7\n%....")));
        assertEquals(ImageFormat.GIF, ImageFormat.detect(ascii("GIF89a________")));
        assertEquals(ImageFormat.BMP, ImageFormat.detect(ascii("BM____________")));
    }

    @Test
    void detectsWebpByRiffHeader() {
        // 扩展名是 .jpg，实际内容是 WebP —— 线上就是这种文件报 415
        byte[] webp = bytes('R', 'I', 'F', 'F', 0x24, 0x00, 0x00, 0x00,
                'W', 'E', 'B', 'P', 'V', 'P', '8', ' ');
        assertEquals(ImageFormat.WEBP, ImageFormat.detect(webp));
    }

    @Test
    void detectsHeifFamily() {
        assertEquals(ImageFormat.AVIF, ImageFormat.detect(
                bytes(0x00, 0x00, 0x00, 0x18, 'f', 't', 'y', 'p', 'a', 'v', 'i', 'f')));
        assertEquals(ImageFormat.HEIC, ImageFormat.detect(
                bytes(0x00, 0x00, 0x00, 0x18, 'f', 't', 'y', 'p', 'h', 'e', 'i', 'c')));
    }

    @Test
    void unknownForHtmlErrorPage() {
        assertEquals(ImageFormat.UNKNOWN, ImageFormat.detect(ascii("<html><body>404</body></html>")));
        assertEquals(ImageFormat.UNKNOWN, ImageFormat.detect(new byte[0]));
        assertEquals(ImageFormat.UNKNOWN, ImageFormat.detect(null));
    }

    @Test
    void engineDecodabilityMatchesJdkGap() {
        assertTrue(ImageFormat.JPEG.isJdkDecodable());
        assertTrue(ImageFormat.JPEG.isEngineDecodable());
        assertFalse(ImageFormat.WEBP.isJdkDecodable());
        assertTrue(ImageFormat.WEBP.isEngineDecodable());
        assertFalse(ImageFormat.HEIC.isJdkDecodable());
        assertFalse(ImageFormat.HEIC.isEngineDecodable());
    }

    private static byte[] ascii(String text) {
        return text.getBytes(StandardCharsets.ISO_8859_1);
    }

    private static byte[] bytes(int... values) {
        byte[] data = new byte[values.length];
        for (int i = 0; i < values.length; i++) {
            data[i] = (byte) values[i];
        }
        return data;
    }
}
