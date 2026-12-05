package com.peachfive.peachtalk.common.storage;

import com.peachfive.peachtalk.common.exception.BusinessException;
import com.peachfive.peachtalk.common.exception.ErrorCode;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;

// 실제 S3 저장소. peachtalk.storage.type=s3일 때 S3StorageConfig가 등록한다
// 버킷은 비공개다. 앱에는 base-url(이미지 조회 API 주소) + 키로 내보내고, 조회 API가 권한을 확인한 뒤 read로 읽어 전달한다
// (S15P31C109-207. 버킷·권한 구성은 인프라 S15P31C109-185)
public class S3ImageStorage implements ImageStorage {

    private static final Logger log = LoggerFactory.getLogger(S3ImageStorage.class);

    // 키가 바뀔 때마다 새로 만들어지므로(MemberImageType) 같은 키의 내용은 바뀌지 않는다 → 오래 캐시해도 된다
    // 본인만 보는 이미지라 공유 캐시(프록시·CDN)에는 남기지 않는다 (private, S15P31C109-207)
    private static final String CACHE_CONTROL = "private, max-age=31536000, immutable";

    private final S3Client s3Client;
    private final String bucket;
    private final String baseUrl;

    public S3ImageStorage(S3Client s3Client, String bucket, String baseUrl) {
        this.s3Client = s3Client;
        this.bucket = bucket;
        this.baseUrl = baseUrl;
    }

    // S3에 닿지 않거나 거부되면 503. 가입·수정은 롤백되고 앱은 잠시 후 다시 시도한다
    @Override
    public void upload(String key, ImageFile image) {
        PutObjectRequest request = PutObjectRequest.builder()
                .bucket(bucket)
                .key(key)
                .contentType(image.contentType())
                .contentLength(image.size())
                .cacheControl(CACHE_CONTROL)
                .build();
        try {
            s3Client.putObject(request, RequestBody.fromBytes(image.content()));
        } catch (SdkException e) {
            log.warn("S3 업로드 실패 (bucket={}, key={}): {}", bucket, key, e.toString());
            throw new BusinessException(ErrorCode.SERVICE_UNAVAILABLE);
        }
    }

    // S3는 없는 키를 지워도 성공으로 응답한다. 실패하면 예외를 그대로 던지고, 호출하는 쪽이 로그만 남긴다
    @Override
    public void delete(String key) {
        s3Client.deleteObject(DeleteObjectRequest.builder().bucket(bucket).key(key).build());
    }

    // 없는 키(NoSuchKey)는 빈 값. 그 밖에 S3에 닿지 않거나 거부되면 503
    // 버킷 목록 권한(ListBucket)이 없으면 S3는 없는 키에도 404 대신 403을 준다 → 이 경우도 503으로 남는다.
    // 조회 API는 DB의 현재 키만 읽으므로 보통은 생기지 않고, 생기면 로그로 원인을 확인한다
    @Override
    public Optional<StoredImage> read(String key) {
        GetObjectRequest request = GetObjectRequest.builder().bucket(bucket).key(key).build();
        try {
            ResponseInputStream<GetObjectResponse> object = s3Client.getObject(request);
            GetObjectResponse response = object.response();
            String contentType = response.contentType() != null ? response.contentType() : StoredImage.DEFAULT_CONTENT_TYPE;
            long contentLength = response.contentLength() != null ? response.contentLength() : -1;
            return Optional.of(new StoredImage(object, contentType, contentLength));
        } catch (NoSuchKeyException e) {
            return Optional.empty();
        } catch (SdkException e) {
            log.warn("S3 조회 실패 (bucket={}, key={}): {}", bucket, key, e.toString());
            throw new BusinessException(ErrorCode.SERVICE_UNAVAILABLE);
        }
    }

    @Override
    public String toUrl(String key) {
        return StorageUrls.join(baseUrl, key);
    }
}
