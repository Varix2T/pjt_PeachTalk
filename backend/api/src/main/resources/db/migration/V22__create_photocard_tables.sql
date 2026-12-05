-- 포토카드·사용자 사진첩 (S15P31C109-379, 에픽 378)
-- 회원이 한 캐릭터와 대화를 50번 할 때마다 그 캐릭터의 포토카드 1장을 얻는다
-- 뽑기: ① 캐릭터의 등급 확률로 등급을 정한다 → ② 그 등급의 카드 중 아직 없는 카드에서 하나를 고른다
-- 포토카드 등록·등급 지정·확률 설정은 관리자 API(381), 사진첩 조회는 380에서 만든다

-- 등급. 코드에 고정하지 않고 여기서 관리한다 (이름을 바꾸거나 등급을 늘릴 수 있다)
-- rank: 1이 가장 높은 등급. 뽑힌 등급의 카드를 다 모았을 때 아래 등급(rank가 큰 쪽)부터 찾는 순서에 쓴다
CREATE TABLE photocard_grades (
    code        VARCHAR(20)  PRIMARY KEY,               -- LEGENDARY / RARE / COMMON
    name        VARCHAR(30)  NOT NULL,                  -- 화면에 보여 줄 이름
    rank        INTEGER      NOT NULL,

    CONSTRAINT ux_photocard_grades_rank UNIQUE (rank),
    CONSTRAINT ck_photocard_grades_rank CHECK (rank >= 1)
);

INSERT INTO photocard_grades (code, name, rank) VALUES
    ('LEGENDARY', '전설', 1),
    ('RARE',      '희귀', 2),
    ('COMMON',    '일반', 3);

-- 포토카드. 이미지는 비공개 S3에 두고 키만 저장한다 (앱은 GET /api/images/{키}로 받는다, 207)
CREATE TABLE photocards (
    id            BIGINT       GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    character_id  BIGINT       NOT NULL REFERENCES characters (id),
    grade_code    VARCHAR(20)  NOT NULL REFERENCES photocard_grades (code),
    image_key     VARCHAR(500) NOT NULL,                -- S3 키. 예) photocards/3/7f3a9c2e.png
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),

    CONSTRAINT ux_photocards_image_key UNIQUE (image_key)
);

-- 뽑기: 캐릭터의 카드를 등급별로 읽는다
CREATE INDEX idx_photocards_character_grade
    ON photocards (character_id, grade_code);

-- 캐릭터별 등급 등장 확률(%). 캐릭터마다 따로 정한다
-- 행이 없는 캐릭터는 포토카드를 지급하지 않는다 (확률을 정하기 전에 뽑히는 것을 막는다)
-- 합이 100인지는 저장할 때 관리자 API(381)가 확인한다
CREATE TABLE photocard_grade_rates (
    character_id  BIGINT        NOT NULL REFERENCES characters (id),
    grade_code    VARCHAR(20)   NOT NULL REFERENCES photocard_grades (code),
    rate_percent  NUMERIC(5, 2) NOT NULL,               -- 0.00 ~ 100.00

    PRIMARY KEY (character_id, grade_code),
    CONSTRAINT ck_photocard_grade_rates_rate CHECK (rate_percent >= 0 AND rate_percent <= 100)
);

-- 회원이 얻은 포토카드 (사진첩). 같은 카드는 한 번만 얻는다
CREATE TABLE member_photocards (
    id            BIGINT       GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    member_id     BIGINT       NOT NULL REFERENCES members (id),
    photocard_id  BIGINT       NOT NULL REFERENCES photocards (id),
    acquired_at   TIMESTAMPTZ  NOT NULL DEFAULT now(),

    CONSTRAINT ux_member_photocards_member_card UNIQUE (member_id, photocard_id)
);

-- 회원·캐릭터별 대화 횟수. 정상 답변을 받은 메시지만 1회로 센다 (차단·실패는 세지 않는다)
-- 50의 배수가 되는 순간에 뽑기를 한다. 이 표를 만든 뒤의 대화부터 센다
CREATE TABLE photocard_progress (
    member_id      BIGINT   NOT NULL REFERENCES members (id),
    character_id   BIGINT   NOT NULL REFERENCES characters (id),
    message_count  INTEGER  NOT NULL DEFAULT 0,

    PRIMARY KEY (member_id, character_id),
    CONSTRAINT ck_photocard_progress_count CHECK (message_count >= 0)
);
