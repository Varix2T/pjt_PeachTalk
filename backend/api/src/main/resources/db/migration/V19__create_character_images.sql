-- 캐릭터 사진 (S15P31C109-359)
-- 비공개 S3에 둔 캐릭터 사진의 키를 저장한다. 앱은 이미지 조회 API(GET /api/images/{키})로 받는다 (S15P31C109-207)
--   GALLERY    : 캐릭터 상세 화면 갤러리. sort_order가 가장 앞인 사진이 대표(아바타) 사진 profileImageUrl이 된다
--   BACKGROUND : 캐릭터 프로필 화면 배경. 캐릭터당 1장
-- 사진 등록·삭제·순서 변경은 관리자 API가 한다. 포토카드 등 다른 종류는 image_type을 늘리거나 별도 테이블로 추가한다
-- characters.profile_image_url 칸은 이제 쓰지 않는다 (대표 사진은 갤러리 1순위)
CREATE TABLE character_images (
    id            BIGINT       GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    character_id  BIGINT       NOT NULL REFERENCES characters (id),
    image_type    VARCHAR(20)  NOT NULL,                -- GALLERY / BACKGROUND
    image_key     VARCHAR(500) NOT NULL,                -- S3 키. 예) characters/3/gallery/7f3a9c2e.png. 내용이 바뀌면 새 키
    sort_order    INTEGER      NOT NULL DEFAULT 0,      -- 갤러리 보여 줄 순서(0부터). 같으면 id 순. 배경은 0
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),

    CONSTRAINT ux_character_images_image_key UNIQUE (image_key),
    CONSTRAINT ck_character_images_image_type CHECK (image_type IN ('GALLERY', 'BACKGROUND')),
    CONSTRAINT ck_character_images_sort_order CHECK (sort_order >= 0)
);

-- 배경은 캐릭터당 1장. 관리자가 바꾸면 기존 행을 교체한다
CREATE UNIQUE INDEX ux_character_images_background
    ON character_images (character_id)
    WHERE image_type = 'BACKGROUND';

-- 캐릭터 목록·상세 조회: 캐릭터별 사진을 순서대로 읽는다
-- sort_order에는 고유 제약을 두지 않는다 (순서를 서로 바꿀 때 막히지 않게)
CREATE INDEX idx_character_images_character
    ON character_images (character_id, image_type, sort_order);
