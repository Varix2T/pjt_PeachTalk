package com.peachfive.peachtalk.common.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.peachfive.peachtalk.common.exception.BusinessException;
import com.peachfive.peachtalk.common.exception.ErrorCode;
import java.io.ByteArrayInputStream;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.http.AbortableInputStream;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;

// S3 저장소가 S3에 보내는 요청을 확인한다. 실제 S3에는 접속하지 않는다 (S3 클라이언트를 가짜로 바꿈)
// 실제 버킷 업로드·삭제는 S3 준비(S15P31C109-138) 뒤 서버에서 확인한다
class S3ImageStorageTest {

    private static final String BUCKET = "peachtalk-images";
    private static final String KEY = "members/1/profile-ab12cd34.png";

    private final S3Client s3Client = mock(S3Client.class);
    private final S3ImageStorage storage = new S3ImageStorage(s3Client, BUCKET, "https://cdn.example.com");
    private final ImageFile png = ImageFileValidator.validate(ImageFileValidatorTest.PNG);

    @Test
    void upload_putsObject_withBucketKeyAndRealContentType() {
        storage.upload(KEY, png);

        ArgumentCaptor<PutObjectRequest> request = ArgumentCaptor.forClass(PutObjectRequest.class);
        verify(s3Client).putObject(request.capture(), any(RequestBody.class));
        assertThat(request.getValue().bucket()).isEqualTo(BUCKET);
        assertThat(request.getValue().key()).isEqualTo(KEY);
        assertThat(request.getValue().contentType()).isEqualTo("image/png");
        assertThat(request.getValue().contentLength()).isEqualTo(png.size());
        // 본인만 보는 이미지라 공유 캐시에 남기지 않는다
        assertThat(request.getValue().cacheControl()).isEqualTo("private, max-age=31536000, immutable");
    }

    @Test
    void upload_whenS3Fails_throws_503() {
        when(s3Client.putObject(any(PutObjectRequest.class), any(RequestBody.class)))
                .thenThrow(SdkClientException.create("connection refused"));

        assertThatThrownBy(() -> storage.upload(KEY, png))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.SERVICE_UNAVAILABLE));
    }

    @Test
    void delete_deletesObject_withBucketAndKey() {
        storage.delete(KEY);

        ArgumentCaptor<DeleteObjectRequest> request = ArgumentCaptor.forClass(DeleteObjectRequest.class);
        verify(s3Client).deleteObject(request.capture());
        assertThat(request.getValue().bucket()).isEqualTo(BUCKET);
        assertThat(request.getValue().key()).isEqualTo(KEY);
    }

    @Test
    void read_getsObject_andReturnsContentWithStoredTypeAndLength() throws Exception {
        GetObjectResponse response = GetObjectResponse.builder()
                .contentType("image/png").contentLength(png.size()).build();
        when(s3Client.getObject(any(GetObjectRequest.class))).thenReturn(objectOf(response, png.content()));

        StoredImage image = storage.read(KEY).orElseThrow();

        ArgumentCaptor<GetObjectRequest> request = ArgumentCaptor.forClass(GetObjectRequest.class);
        verify(s3Client).getObject(request.capture());
        assertThat(request.getValue().bucket()).isEqualTo(BUCKET);
        assertThat(request.getValue().key()).isEqualTo(KEY);
        try (var content = image.content()) {
            assertThat(content.readAllBytes()).isEqualTo(png.content());
        }
        assertThat(image.contentType()).isEqualTo("image/png");
        assertThat(image.contentLength()).isEqualTo(png.size());
    }

    @Test
    void read_whenS3GivesNoTypeOrLength_usesDefaults() {
        when(s3Client.getObject(any(GetObjectRequest.class)))
                .thenReturn(objectOf(GetObjectResponse.builder().build(), png.content()));

        StoredImage image = storage.read(KEY).orElseThrow();

        assertThat(image.contentType()).isEqualTo("application/octet-stream");
        assertThat(image.contentLength()).isEqualTo(-1);
    }

    @Test
    void read_missingKey_isEmpty() {
        when(s3Client.getObject(any(GetObjectRequest.class)))
                .thenThrow(NoSuchKeyException.builder().message("The specified key does not exist.").build());

        assertThat(storage.read(KEY)).isEmpty();
    }

    @Test
    void read_whenS3Fails_throws_503() {
        when(s3Client.getObject(any(GetObjectRequest.class)))
                .thenThrow(SdkClientException.create("connection refused"));

        assertThatThrownBy(() -> storage.read(KEY))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.SERVICE_UNAVAILABLE));
    }

    @Test
    void toUrl_usesBaseUrl() {
        assertThat(storage.toUrl(KEY)).isEqualTo("https://cdn.example.com/members/1/profile-ab12cd34.png");
        assertThat(storage.toUrl(null)).isNull();
    }

    private static ResponseInputStream<GetObjectResponse> objectOf(GetObjectResponse response, byte[] content) {
        return new ResponseInputStream<>(response, AbortableInputStream.create(new ByteArrayInputStream(content)));
    }
}
