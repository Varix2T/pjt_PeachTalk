-- 선제발화 계획 (S15P31C109-278, 설계: backend/docs/proactive-message.md 6절)
-- 배치 스캔 잡이 PLANNED로 만들고, 발송 잡(279)이 SENT·SKIPPED·CANCELED로 바꾼다
-- public에 두는 이유: 발송 잡·관리자 API가 messages·conversations와 같이 읽고 sent_message_id가 messages를 참조한다.
-- batch 스키마는 Spring Batch 메타 테이블 전용이다
CREATE TABLE proactive_plans (
    id                BIGINT      GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    conversation_id   BIGINT      NOT NULL REFERENCES conversations (id),
    send_at           TIMESTAMPTZ NOT NULL,                       -- 보낼 시각. 발송 잡이 1분마다 "지난 PLANNED"를 조회
    status            VARCHAR(20) NOT NULL DEFAULT 'PLANNED',     -- PLANNED / SENT / SKIPPED(FastAPI가 할 말 없음) / CANCELED(잠금 실패 등)
    trigger_type      VARCHAR(20) NOT NULL DEFAULT 'IDLE',        -- IDLE(마지막 대화 뒤 경과). SCHEDULE(일정 기반, 81번)은 예비
    schedule_id       BIGINT,                                     -- 일정 기반용 예비 칸. 지금은 NULL
    schedule_version  INTEGER,
    sent_message_id   BIGINT      REFERENCES messages (id),       -- SENT일 때 저장한 ASSISTANT 메시지
    replied           BOOLEAN     NOT NULL DEFAULT FALSE,         -- 사용자가 답했는지. 무응답 배수·효과 측정용
    created_at        TIMESTAMPTZ NOT NULL DEFAULT now(),

    CONSTRAINT ck_proactive_plans_status       CHECK (status IN ('PLANNED', 'SENT', 'SKIPPED', 'CANCELED')),
    CONSTRAINT ck_proactive_plans_trigger_type CHECK (trigger_type IN ('IDLE', 'SCHEDULE')),
    CONSTRAINT ck_proactive_plans_sent_message CHECK ((status = 'SENT') = (sent_message_id IS NOT NULL))
);

-- 같은 대화에 PLANNED는 하나만. 스캔 잡이 조회로 거르더라도 DB가 최종 보장한다 (부분 고유 인덱스)
CREATE UNIQUE INDEX ux_proactive_plans_conversation_planned
    ON proactive_plans (conversation_id)
    WHERE status = 'PLANNED';

-- 발송 잡 폴링: status = 'PLANNED' AND send_at <= now()
CREATE INDEX idx_proactive_plans_status_send_at ON proactive_plans (status, send_at);
