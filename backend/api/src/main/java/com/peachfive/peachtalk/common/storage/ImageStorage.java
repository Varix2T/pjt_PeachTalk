package com.peachfive.peachtalk.common.storage;

import java.util.Optional;

/**
 * 이미지 파일 저장소. DB에는 키(경로)만 저장하고, 앱에는 toUrl로 바꾼 주소를 내보낸다.
 * 구현체는 설정 peachtalk.storage.type 값으로 하나만 등록된다 (fake: FakeImageStorage, s3: S3ImageStorage·S3StorageConfig).
 * 회원 프로필·배경 이미지에 쓰고, 나중에 캐릭터 이미지처럼 다른 기능도 같은 저장소를 쓸 수 있다.
 * 저장소는 비공개라 toUrl 주소는 이미지 조회 API(GET /api/images/{key})를 가리킨다. 그 API가 ImageAccessPolicy로 권한을 확인한 뒤 read로 읽어 전달한다.
 */
public interface ImageStorage {

    // 같은 키가 이미 있으면 덮어쓴다
    void upload(String key, ImageFile image);

    // 없는 키를 지워도 오류가 아니다 (이미 지워진 상태와 같음)
    void delete(String key);

    // 없는 키면 빈 값. 저장소에 닿지 않으면 503
    Optional<StoredImage> read(String key);

    // 키가 null이면 null (이미지 없음 → 앱이 기본 이미지를 보여 준다)
    String toUrl(String key);
}
