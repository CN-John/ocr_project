package com.john3.ocr.preprocess;

import com.john3.ocr.common.ErrorCode;
import com.john3.ocr.common.OcrException;
import com.john3.ocr.config.OcrProperties;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

class FilePreprocessorTest {

    private final FilePreprocessor preprocessor = new FilePreprocessor(new OcrProperties());

    @Test
    void pngIsNormalizedToPng() throws Exception {
        BufferedImage image = new BufferedImage(60, 60, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, "png", out);

        PreprocessResult result = preprocessor.toImages(out.toByteArray(), "a.png", "image/png");

        assertEquals(1, result.getImages().size());
        assertEquals("image/png", result.getImages().get(0).getMimeType());
    }

    @Test
    void webpNamedJpgIsPassedThroughInsteadOfRejected() {
        // 线上报 415 的就是这类文件：扩展名 .jpg，内容其实是 WebP，JDK 解不了但 Pillow 能解
        byte[] webp = new byte[]{'R', 'I', 'F', 'F', 0x24, 0x00, 0x00, 0x00,
                'W', 'E', 'B', 'P', 'V', 'P', '8', ' ', 0x10, 0x00, 0x00, 0x00};

        PreprocessResult result = preprocessor.toImages(webp, "OIP-C (2).jpg", "image/jpeg");

        assertEquals(1, result.getImages().size());
        assertEquals("image/webp", result.getImages().get(0).getMimeType());
        assertArrayEquals(webp, result.getImages().get(0).getData());
        assertFalse(result.getWarnings().isEmpty());
    }

    @Test
    void unknownContentIsRejectedWith415() {
        byte[] html = "<html><body>404 Not Found</body></html>".getBytes(StandardCharsets.UTF_8);

        OcrException ex = assertThrows(OcrException.class,
                () -> preprocessor.toImages(html, "a.jpg", "image/jpeg"));

        assertEquals(ErrorCode.UNSUPPORTED_MEDIA_TYPE, ex.getErrorCode());
    }
}
