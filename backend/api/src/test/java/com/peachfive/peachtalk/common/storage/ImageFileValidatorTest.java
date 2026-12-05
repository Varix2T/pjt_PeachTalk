package com.peachfive.peachtalk.common.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.peachfive.peachtalk.common.exception.BusinessException;
import com.peachfive.peachtalk.common.exception.ErrorCode;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;

// 업로드 이미지 검사 (jpg·png만, 5MB 이하). 형식은 파일 첫 바이트로 판단한다
class ImageFileValidatorTest {

    // 각 형식의 시그니처 + 아무 데이터
    static final byte[] JPEG = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 1, 2, 3};
    static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n', 1, 2, 3};
    static final byte[] GIF = {'G', 'I', 'F', '8', '9', 'a', 1, 2, 3};

    @Test
    void jpeg_isAccepted_asJpg() {
        ImageFile image = ImageFileValidator.validate(JPEG);

        assertThat(image.contentType()).isEqualTo("image/jpeg");
        assertThat(image.extension()).isEqualTo("jpg");
        assertThat(image.size()).isEqualTo(JPEG.length);
    }

    @Test
    void png_isAccepted_asPng() {
        ImageFile image = ImageFileValidator.validate(PNG);

        assertThat(image.contentType()).isEqualTo("image/png");
        assertThat(image.extension()).isEqualTo("png");
    }

    @Test
    void gif_isRejected_asInvalidFileType() {
        assertThatThrownBy(() -> ImageFileValidator.validate(GIF))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.INVALID_FILE_TYPE));
    }

    @Test
    void emptyFile_isRejected_asInvalidFileType() {
        assertThatThrownBy(() -> ImageFileValidator.validate(new byte[0]))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.INVALID_FILE_TYPE));
    }

    @Test
    void fileRenamedToPng_isRejected_byContent() {
        // 이름·Content-Type은 png지만 내용이 gif인 파일
        MockMultipartFile disguised = new MockMultipartFile("profileImage", "cat.png", MediaType.IMAGE_PNG_VALUE, GIF);

        assertThatThrownBy(() -> ImageFileValidator.validate(disguised))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.INVALID_FILE_TYPE));
    }

    @Test
    void wrongContentType_isIgnored_andRealFormatIsUsed() {
        // 앱이 jpg 파일에 image/png를 붙여 보내도 실제 형식(jpg)으로 저장한다
        MockMultipartFile mislabeled = new MockMultipartFile("profileImage", "photo.png", MediaType.IMAGE_PNG_VALUE, JPEG);

        ImageFile image = ImageFileValidator.validate(mislabeled);

        assertThat(image.contentType()).isEqualTo("image/jpeg");
        assertThat(image.extension()).isEqualTo("jpg");
    }

    @Test
    void over5MB_isRejected_asFileTooLarge() {
        byte[] large = new byte[(int) ImageFileValidator.MAX_SIZE_BYTES + 1];
        System.arraycopy(JPEG, 0, large, 0, JPEG.length);

        assertThatThrownBy(() -> ImageFileValidator.validate(large))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.FILE_TOO_LARGE));
    }

    @Test
    void exactly5MB_isAccepted() {
        byte[] limit = new byte[(int) ImageFileValidator.MAX_SIZE_BYTES];
        System.arraycopy(PNG, 0, limit, 0, PNG.length);

        assertThat(ImageFileValidator.validate(limit).extension()).isEqualTo("png");
    }
}
