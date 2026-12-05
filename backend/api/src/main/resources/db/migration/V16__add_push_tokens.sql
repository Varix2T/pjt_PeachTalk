-- 푸시 알림 (S15P31C109-280, 설계: backend/docs/proactive-message.md 10절)

-- 회원의 "새 메시지 수신 알림" 여부. 끄면 선제발화 메시지는 저장되지만 푸시만 보내지 않는다
-- (proactive_enabled(V15)는 "선제 발화 알림": 끄면 스캔에서 빠져 메시지 자체를 만들지 않는다)
ALTER TABLE members
    ADD COLUMN push_enabled BOOLEAN NOT NULL DEFAULT TRUE;

-- 앱이 FCM에서 받은 기기 토큰. 회원당 여러 기기, 토큰은 하나의 회원에만 속한다
-- 같은 토큰으로 다른 회원이 로그인하면 그 회원으로 옮긴다 (기기 공유·재로그인). 탈퇴하면 그 회원의 토큰을 모두 지운다
CREATE TABLE push_tokens (
    id          BIGINT       GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    member_id   BIGINT       NOT NULL REFERENCES members (id) ON DELETE CASCADE,
    token       VARCHAR(512) NOT NULL,                  -- FCM 등록 토큰 (보통 160자 안팎)
    platform    VARCHAR(10)  NOT NULL,                  -- ANDROID / IOS
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),    -- 다시 등록(회원 이동 포함)할 때마다 갱신

    CONSTRAINT ux_push_tokens_token UNIQUE (token),
    CONSTRAINT ck_push_tokens_platform CHECK (platform IN ('ANDROID', 'IOS'))
);

-- 배치 발송 잡: 회원의 토큰 전부 조회 (멀티캐스트)
CREATE INDEX idx_push_tokens_member_id ON push_tokens (member_id);
