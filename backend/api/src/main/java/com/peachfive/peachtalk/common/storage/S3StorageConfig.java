package com.peachfive.peachtalk.common.storage;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;

// peachtalk.storage.type=s3일 때만 S3 클라이언트를 만든다 (fake일 때는 AWS 설정이 없어도 앱이 뜬다)
// 인증은 AWS 기본 방식 순서대로 찾는다: 환경변수(AWS_ACCESS_KEY_ID 등) → ~/.aws 설정 → EC2 IAM 역할
// → 키를 설정 파일·코드에 적지 않는다. 서버에서는 EC2 IAM 역할을 권장한다 (S15P31C109-138)
@Configuration
@ConditionalOnProperty(name = "peachtalk.storage.type", havingValue = "s3")
public class S3StorageConfig {

    @Bean(destroyMethod = "close")
    public S3Client s3Client(@Value("${peachtalk.storage.s3.region}") String region) {
        return S3Client.builder()
                .region(Region.of(region))
                .credentialsProvider(DefaultCredentialsProvider.builder().build())
                .build();
    }

    @Bean
    public S3ImageStorage s3ImageStorage(S3Client s3Client,
                                         @Value("${peachtalk.storage.s3.bucket}") String bucket,
                                         @Value("${peachtalk.storage.base-url}") String baseUrl) {
        // 버킷 이름이 없으면 첫 업로드 때가 아니라 앱 시작 때 바로 실패하게 한다
        if (bucket.isBlank()) {
            throw new IllegalStateException("peachtalk.storage.type=s3이면 STORAGE_S3_BUCKET을 설정해야 합니다.");
        }
        return new S3ImageStorage(s3Client, bucket, baseUrl);
    }
}
