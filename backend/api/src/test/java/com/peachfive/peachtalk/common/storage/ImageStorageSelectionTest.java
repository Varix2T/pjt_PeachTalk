package com.peachfive.peachtalk.common.storage;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

// peachtalk.storage.type 값에 따라 저장소 구현체가 하나만 등록되는지 확인한다 (앱 전체는 띄우지 않음)
class ImageStorageSelectionTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(FakeImageStorage.class, S3StorageConfig.class)
            .withPropertyValues(
                    "peachtalk.storage.base-url=https://cdn.example.com",
                    "peachtalk.storage.s3.region=ap-northeast-2");

    @Test
    void withoutType_usesFakeStorage() {
        runner.run(context -> {
            assertThat(context).hasSingleBean(ImageStorage.class);
            assertThat(context).getBean(ImageStorage.class).isInstanceOf(FakeImageStorage.class);
        });
    }

    @Test
    void typeFake_usesFakeStorage() {
        runner.withPropertyValues("peachtalk.storage.type=fake").run(context ->
                assertThat(context).getBean(ImageStorage.class).isInstanceOf(FakeImageStorage.class));
    }

    @Test
    void typeS3_usesS3Storage() {
        runner.withPropertyValues("peachtalk.storage.type=s3", "peachtalk.storage.s3.bucket=peachtalk-images")
                .run(context -> {
                    assertThat(context).hasSingleBean(ImageStorage.class);
                    assertThat(context).getBean(ImageStorage.class).isInstanceOf(S3ImageStorage.class);
                });
    }

    @Test
    void typeS3_withoutBucket_failsAtStartup() {
        runner.withPropertyValues("peachtalk.storage.type=s3", "peachtalk.storage.s3.bucket=")
                .run(context -> assertThat(context).hasFailed()
                        .getFailure().rootCause().hasMessageContaining("STORAGE_S3_BUCKET"));
    }
}
