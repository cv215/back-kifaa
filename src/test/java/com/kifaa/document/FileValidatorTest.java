package com.kifaa.document;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.kifaa.shared.error.BusinessException;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class FileValidatorTest {

    @Test
    void detectsByMagicBytesNotByName() {
        assertThat(FileValidator.detectAllowedType(new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 0x00}, 100)).isEqualTo("image/jpeg");
        assertThat(FileValidator.detectAllowedType("%PDF-1.7".getBytes(StandardCharsets.US_ASCII), 100)).isEqualTo("application/pdf");
    }

    @Test
    void rejectsHtmlDisguisedAsImage() {
        assertThatThrownBy(() -> FileValidator.detectAllowedType("<script>alert(1)</script>".getBytes(), 100))
                .isInstanceOf(BusinessException.class).extracting("code").isEqualTo("FILE_TYPE_NOT_ALLOWED");
    }

    @Test
    void rejectsTooLarge() {
        assertThatThrownBy(() -> FileValidator.detectAllowedType(new byte[200], 100)).extracting("code").isEqualTo("FILE_TOO_LARGE");
    }

    @Test
    void sanitizesFilenames() {
        assertThat(FileValidator.safeFilename("../../etc/passwd")).doesNotContain("/");
    }
}
