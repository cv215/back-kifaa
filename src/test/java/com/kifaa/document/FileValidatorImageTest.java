package com.kifaa.document;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.kifaa.shared.error.BusinessException;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class FileValidatorImageTest {

    @Test
    void acceptsJpegPngAndWebp() {
        assertThat(FileValidator.detectImageType(new byte[] {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 0x00}, 100))
                .isEqualTo("image/jpeg");
        assertThat(FileValidator.detectImageType(new byte[] {(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0}, 100))
                .isEqualTo("image/png");
        assertThat(FileValidator.detectImageType("RIFF\0\0\0\0WEBPVP8 ".getBytes(StandardCharsets.ISO_8859_1), 100))
                .isEqualTo("image/webp");
    }

    @Test
    void rejectsPdfAndOversizedFiles() {
        assertThatThrownBy(() -> FileValidator.detectImageType("%PDF-1.7".getBytes(StandardCharsets.US_ASCII), 100))
                .isInstanceOf(BusinessException.class).hasMessageContaining("JPEG, PNG and WebP");
        assertThatThrownBy(() -> FileValidator.detectImageType(new byte[] {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 0}, 2))
                .isInstanceOf(BusinessException.class).hasMessageContaining("too large");
    }
}
