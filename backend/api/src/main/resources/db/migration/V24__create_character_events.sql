-- 캐릭터 이벤트 메시지 (S15P31C109-418, 설계: backend/docs/character-event-message.md)
-- 관리자가 등록한 메시지를 보낼 시각에 그 캐릭터와 대화방이 있는 활성 회원에게 캐릭터 메시지로 넣고 푸시한다
-- 문구는 관리자가 쓴 그대로 보낸다({닉네임}만 바꾼다). AI는 관여하지 않는다

-- 이벤트. 관리자 API가 만들고 고치며, 배치 발송 잡이 상태를 바꾼다
CREATE TABLE character_events (
    id            BIGINT        GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    character_id  BIGINT        NOT NULL REFERENCES characters (id),
    title         VARCHAR(100)  NOT NULL,                  -- 관리용 제목. 앱에는 보이지 않는다
    body          VARCHAR(1000) NOT NULL,                  -- 보낼 본문. {닉네임}은 보낼 때 회원 닉네임으로 바꾼다
    link_url      VARCHAR(500),                            -- 선택. 메시지 아래 버튼으로 연다
    link_label    VARCHAR(20),                             -- 버튼 문구
    send_at       TIMESTAMPTZ   NOT NULL,                  -- 보낼 시각. 야간이어도 미루지 않는다
    status        VARCHAR(20)   NOT NULL DEFAULT 'SCHEDULED',
    created_at    TIMESTAMPTZ   NOT NULL DEFAULT now(),
    updated_at    TIMESTAMPTZ   NOT NULL DEFAULT now(),

    -- SCHEDULED(보낼 예정) / SENDING(대상을 펼쳐 보내는 중) / DONE(끝) / CANCELED(관리자 취소 또는 캐릭터 숨김)
    CONSTRAINT ck_character_events_status CHECK (status IN ('SCHEDULED', 'SENDING', 'DONE', 'CANCELED')),
    -- 링크는 주소와 문구가 함께 있거나 함께 없다
    CONSTRAINT ck_character_events_link   CHECK ((link_url IS NULL) = (link_label IS NULL)),
    CONSTRAINT ck_character_events_link_https CHECK (link_url IS NULL OR link_url LIKE 'https://%')
);

-- 관리자 목록: 캐릭터의 이벤트를 보낼 시각 순으로
CREATE INDEX idx_character_events_character_send_at ON character_events (character_id, send_at);
-- 배치 폴링: status = 'SCHEDULED' AND send_at <= now(), 그리고 남은 SENDING
CREATE INDEX idx_character_events_status_send_at ON character_events (status, send_at);

-- 회원별 발송 기록. 이벤트를 펼칠 때 대상 회원마다 PENDING으로 한 번에 넣고 1건씩 보낸다
CREATE TABLE character_event_deliveries (
    id               BIGINT      GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    event_id         BIGINT      NOT NULL REFERENCES character_events (id),
    member_id        BIGINT      NOT NULL REFERENCES members (id),
    conversation_id  BIGINT      NOT NULL REFERENCES conversations (id),
    status           VARCHAR(20) NOT NULL DEFAULT 'PENDING',  -- PENDING / SENT / FAILED(잠금을 끝내 못 잡음)
    attempts         INTEGER     NOT NULL DEFAULT 0,          -- 잠금 실패 횟수. 상한을 넘으면 FAILED
    message_id       BIGINT      REFERENCES messages (id),    -- SENT일 때 저장한 ASSISTANT 메시지
    created_at       TIMESTAMPTZ NOT NULL DEFAULT now(),
    sent_at          TIMESTAMPTZ,

    CONSTRAINT ck_character_event_deliveries_status  CHECK (status IN ('PENDING', 'SENT', 'FAILED')),
    CONSTRAINT ck_character_event_deliveries_message CHECK ((status = 'SENT') = (message_id IS NOT NULL)),
    -- 같은 이벤트를 한 회원에게 두 번 보내지 않는다 (배치가 다시 돌아도)
    CONSTRAINT ux_character_event_deliveries_event_member UNIQUE (event_id, member_id)
);

-- 발송 처리(이벤트의 PENDING)와 관리자 목록의 상태별 수
CREATE INDEX idx_character_event_deliveries_event_status ON character_event_deliveries (event_id, status);

-- 이벤트로 보낸 메시지 표시. 앱 대화 이력의 링크 버튼과 관리자 대화 조회에 쓴다. 일반 메시지는 NULL
ALTER TABLE messages ADD COLUMN character_event_id BIGINT REFERENCES character_events (id);
