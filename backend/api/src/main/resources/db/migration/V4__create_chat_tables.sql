-- 채팅 코어: 캐릭터·대화방·메시지 (S15P31C109-125)

-- 캐릭터. 이름·페르소나는 코드에 하드코딩하지 않고 이 테이블에서 관리한다 (외부 IP 확장 규칙)
CREATE TABLE characters (
                            id               BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
                            code             VARCHAR(50)  NOT NULL UNIQUE,       -- 사람이 읽는 식별자. ayaa, komi, niah
                            name             VARCHAR(100) NOT NULL,
                            persona_profile  TEXT         NOT NULL,              -- 페르소나 설정 전체. FastAPI 대화 요청에 담아 전달
                            persona_version  INTEGER      NOT NULL DEFAULT 1,    -- 관리자가 페르소나를 수정할 때마다 1 증가
                            created_at       TIMESTAMPTZ  NOT NULL DEFAULT now(),
                            updated_at       TIMESTAMPTZ  NOT NULL DEFAULT now()
);


-- 대화방. 회원 × 캐릭터 조합마다 하나
CREATE TABLE conversations (
                               id                    BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
                               member_id             BIGINT      NOT NULL REFERENCES members (id),
                               character_id          BIGINT      NOT NULL REFERENCES characters (id),
                               last_read_message_id  BIGINT,                      -- 읽음 처리. NULL이면 아직 읽은 메시지 없음
                               created_at            TIMESTAMPTZ NOT NULL DEFAULT now(),

                               CONSTRAINT ux_conversations_member_character UNIQUE (member_id, character_id)
);


-- 메시지. id는 장기기억(ai 스키마)이 source_message_id로 저장하므로 변경·재사용하지 않는다
CREATE TABLE messages (
                          id               BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
                          conversation_id  BIGINT      NOT NULL REFERENCES conversations (id),
                          role             VARCHAR(20) NOT NULL,                  -- USER(사용자) / ASSISTANT(AI)
                          text             TEXT        NOT NULL,
                          status           VARCHAR(20) NOT NULL DEFAULT 'NORMAL', -- NORMAL / BLOCKED(가드레일 차단)
                          created_at       TIMESTAMPTZ NOT NULL DEFAULT now(),

                          CONSTRAINT ck_messages_role   CHECK (role IN ('USER', 'ASSISTANT')),
                          CONSTRAINT ck_messages_status CHECK (status IN ('NORMAL', 'BLOCKED'))
);

-- 대화 이력 조회·커서 페이지네이션용
CREATE INDEX idx_messages_conversation_id ON messages (conversation_id, id);
