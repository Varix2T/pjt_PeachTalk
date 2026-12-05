package com.peachfive.peachtalk.common.storage;

import com.peachfive.peachtalk.common.exception.BusinessException;
import com.peachfive.peachtalk.common.exception.ErrorCode;
import java.io.IOException;
import java.util.Arrays;
import org.springframework.web.multipart.MultipartFile;

// 업로드 이미지 검사: jpg·png만, 5MB 이하 (S15P31C109-93)
// 형식은 앱이 보낸 Content-Type·파일 이름이 아니라 파일 첫 바이트(시그니처)로 판단한다
// → 이름만 .png로 바꾼 다른 파일을 막고, 앱이 Content-Type을 잘못 붙여도 실제 형식으로 저장한다
public final class ImageFileValidator {

    // spring.servlet.multipart.max-file-size와 같은 값. 그 설정을 거치지 않는 경로(테스트 등)도 같은 기준으로 막는다
    public static final long MAX_SIZE_BYTES = 5L * 1024 * 1024;

    private static final byte[] JPEG_SIGNATURE = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF};
    private static final byte[] PNG_SIGNATURE = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n'};

    private ImageFileValidator() {
    }

    // 빈 파일·허용되지 않는 형식은 422 INVALID_FILE_TYPE, 5MB 초과는 413 FILE_TOO_LARGE
    public static ImageFile validate(MultipartFile file) {
        if (file.getSize() > MAX_SIZE_BYTES) {
            throw new BusinessException(ErrorCode.FILE_TOO_LARGE);
        }
        byte[] content;
        try {
            content = file.getBytes();
        } catch (IOException e) {
            throw new BusinessException(ErrorCode.INVALID_REQUEST);
        }
        return validate(content);
    }

    public static ImageFile validate(byte[] content) {
        if (content.length > MAX_SIZE_BYTES) {
            throw new BusinessException(ErrorCode.FILE_TOO_LARGE);
        }
        if (startsWith(content, JPEG_SIGNATURE)) {
            return new ImageFile(content, "image/jpeg", "jpg");
        }
        if (startsWith(content, PNG_SIGNATURE)) {
            return new ImageFile(content, "image/png", "png");
        }
        throw new BusinessException(ErrorCode.INVALID_FILE_TYPE);
    }

    private static boolean startsWith(byte[] content, byte[] signature) {
        return content.length >= signature.length
                && Arrays.equals(content, 0, signature.length, signature, 0, signature.length);
    }
}
