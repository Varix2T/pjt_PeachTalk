package com.peachfive.peachtalk.common.storage;

import java.io.ByteArrayInputStream;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

// S3 없이 개발·테스트할 때 쓰는 가짜 저장소. peachtalk.storage.type=fake 이거나 값이 없으면 등록된다
// 파일은 서버 메모리에만 두므로 재시작하면 사라진다. toUrl 주소(이미지 조회 API)로 부르면 read로 실제 이미지를 받을 수 있다
@Component
@ConditionalOnProperty(name = "peachtalk.storage.type", havingValue = "fake", matchIfMissing = true)
public class FakeImageStorage implements ImageStorage {

    private final Map<String, ImageFile> files = new ConcurrentHashMap<>();
    private final String baseUrl;

    public FakeImageStorage(@Value("${peachtalk.storage.base-url}") String baseUrl) {
        this.baseUrl = baseUrl;
    }

    @Override
    public void upload(String key, ImageFile image) {
        files.put(key, image);
    }

    @Override
    public void delete(String key) {
        files.remove(key);
    }

    @Override
    public Optional<StoredImage> read(String key) {
        return Optional.ofNullable(files.get(key))
                .map(file -> new StoredImage(new ByteArrayInputStream(file.content()), file.contentType(), file.size()));
    }

    @Override
    public String toUrl(String key) {
        return StorageUrls.join(baseUrl, key);
    }

    // 테스트에서 실제로 올라갔는지·지워졌는지 확인할 때 쓴다
    public boolean contains(String key) {
        return files.containsKey(key);
    }
}
