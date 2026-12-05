-- 회원·인증

CREATE TABLE members (
                         id                    BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
                         email                 VARCHAR(100) NOT NULL,
                         password_hash         VARCHAR(100) NOT NULL,             -- BCrypt
                         nickname              VARCHAR(12)  NOT NULL,             -- 2~12자, 문자 규칙은 앱 검증
                         birthday              DATE         NOT NULL,             -- 필수, 과거 날짜는 앱 검증
                         status_message        VARCHAR(60),                       -- 빈 문자열은 NULL로 저장
                         profile_image_key     VARCHAR(512),                      -- S3 키, NULL이면 기본 이미지
                         background_image_key  VARCHAR(512),
                         role                  VARCHAR(20)  NOT NULL DEFAULT 'MEMBER',
                         status                VARCHAR(20)  NOT NULL DEFAULT 'ACTIVE',
                         withdrawn_at          TIMESTAMPTZ,                       -- 탈퇴 시각, 파기 예정일 계산 기준
                         withdrawal_reason     VARCHAR(200),                      -- 탈퇴 사유 (선택)
                         created_at            TIMESTAMPTZ  NOT NULL DEFAULT now(),
                         updated_at            TIMESTAMPTZ  NOT NULL DEFAULT now(),

                         CONSTRAINT ck_members_role              CHECK (role IN ('MEMBER', 'ADMIN')),
                         CONSTRAINT ck_members_status            CHECK (status IN ('ACTIVE', 'SUSPENDED', 'WITHDRAWN')),
                         CONSTRAINT ck_members_nickname_length   CHECK (char_length(nickname) BETWEEN 2 AND 12),
                         CONSTRAINT ck_members_status_message    CHECK (status_message IS NULL OR btrim(status_message) <> ''),
                         CONSTRAINT ck_members_birthday          CHECK (birthday >= DATE '1900-01-01'),
                         CONSTRAINT ck_members_withdrawn         CHECK ((status = 'WITHDRAWN') = (withdrawn_at IS NOT NULL)),
                         CONSTRAINT ck_members_withdrawal_reason CHECK (withdrawal_reason IS NULL OR status = 'WITHDRAWN')
);

-- 탈퇴하지 않은 회원끼리만 중복 금지 → 탈퇴 후 같은 이메일·닉네임으로 재가입 가능
CREATE UNIQUE INDEX ux_members_email_active
    ON members (lower(email)) WHERE status <> 'WITHDRAWN';
CREATE UNIQUE INDEX ux_members_nickname_active
    ON members (nickname) WHERE status <> 'WITHDRAWN';


-- 약관 동의 이력 (약관 본문은 앱에서 표시, 현재 버전은 서버 설정값)
CREATE TABLE member_consents (
                                 id             BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
                                 member_id      BIGINT      NOT NULL REFERENCES members (id) ON DELETE CASCADE,
                                 terms_type     VARCHAR(30) NOT NULL,
                                 terms_version  VARCHAR(20) NOT NULL,
                                 agreed_at      TIMESTAMPTZ NOT NULL DEFAULT now(),

                                 CONSTRAINT ck_member_consents_type CHECK (terms_type IN ('TERMS_OF_SERVICE', 'PRIVACY_POLICY')),
                                 CONSTRAINT ux_member_consents      UNIQUE (member_id, terms_type, terms_version)
);