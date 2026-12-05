package com.peachfive.peachtalk.character.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.OffsetDateTime;

/**
 * character_images 테이블 (V19__create_character_images.sql, S15P31C109-359).
 * 비공개 S3에 둔 캐릭터 사진의 키를 저장한다. 앱에는 ImageStorage.toUrl(키) 주소(이미지 조회 API)로 내보낸다.
 *
 * 배치 서버는 이 테이블을 쓰지 않아서 공유 모듈(common)이 아니라 api 모듈에 둔다. Character와 연관관계 매핑 없이 ID만 둔다.
 * 조회는 앱 캐릭터 API(359), 등록·배경 교체·순서 변경·삭제는 관리자 사진 API(360)가 한다.
 */
@Entity
@Table(name = "character_images")
public class CharacterImage {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "character_id", nullable = false)
    private Long characterId;

    @Enumerated(EnumType.STRING)
    @Column(name = "image_type", nullable = false, length = 20)
    private CharacterImageType imageType;

    @Column(name = "image_key", nullable = false, length = 500, unique = true)
    private String imageKey;   // S3 키. 예) characters/3/gallery/7f3a9c2e.png

    @Column(name = "sort_order", nullable = false)
    private Integer sortOrder;   // 갤러리 보여 줄 순서(0부터). 같으면 id 순. 배경은 0

    // DB 기본값 now()가 채운다
    @Column(name = "created_at", nullable = false, insertable = false, updatable = false)
    private OffsetDateTime createdAt;

    protected CharacterImage() {
        // JPA가 사용하는 기본 생성자
    }

    private CharacterImage(Long characterId, CharacterImageType imageType, String imageKey, int sortOrder) {
        this.characterId = characterId;
        this.imageType = imageType;
        this.imageKey = imageKey;
        this.sortOrder = sortOrder;
    }

    // 관리자 사진 올리기 (360). 갤러리는 맨 뒤 순서, 배경은 0을 넘긴다
    public static CharacterImage create(Long characterId, CharacterImageType imageType, String imageKey, int sortOrder) {
        return new CharacterImage(characterId, imageType, imageKey, sortOrder);
    }

    // 배경 교체 (360). 행(ID)은 그대로 두고 키만 바꾼다
    // 행을 지우고 새로 넣으면 저장 순서에 따라 배경 1장 고유 인덱스(ux_character_images_background)에 걸릴 수 있다
    public void changeImageKey(String imageKey) {
        this.imageKey = imageKey;
    }

    // 갤러리 정리 (360). 관리자가 보낸 순서대로 0부터 다시 매긴다
    public void changeSortOrder(int sortOrder) {
        this.sortOrder = sortOrder;
    }

    public boolean isGallery() {
        return imageType == CharacterImageType.GALLERY;
    }

    public boolean isBackground() {
        return imageType == CharacterImageType.BACKGROUND;
    }

    public Long getId() { return id; }
    public Long getCharacterId() { return characterId; }
    public CharacterImageType getImageType() { return imageType; }
    public String getImageKey() { return imageKey; }
    public Integer getSortOrder() { return sortOrder; }
    public OffsetDateTime getCreatedAt() { return createdAt; }
}
