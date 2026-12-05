-- TTS 음성: 플랜 한도·캐릭터 음성 ID·답변 음성 (S15P31C109-314)

-- 플랜별 하루 음성 합성 횟수. FREE는 행을 넣지 않는다 = 음성 미제공 (V2: 행이 없으면 해당 기능 미제공)
-- 새로 합성할 때만 1회 차감하고, 이미 만든 음성을 다시 듣는 것은 차감하지 않는다
INSERT INTO plan_limits (plan_code, limit_type, limit_value) VALUES
                                                                 ('PRO', 'TTS_DAILY', 80),
                                                                 ('MAX', 'TTS_DAILY', 240);


-- 캐릭터 음성 ID. FastAPI POST /tts에 그대로 넘기고, 참조 음성·후처리 설정은 FastAPI가 이 값으로 고른다
-- NULL이면 음성 미지원 캐릭터. 값은 코드에 두지 않고 DB·관리자 API로 관리한다 (외부 IP 확장 규칙)
ALTER TABLE characters
    ADD COLUMN voice_id VARCHAR(50),
    ADD CONSTRAINT ck_characters_voice_id CHECK (voice_id IS NULL OR voice_id <> '');

UPDATE characters SET voice_id = 'ayaa_voice' WHERE code = 'ayaa';
UPDATE characters SET voice_id = 'komi_voice' WHERE code = 'komi';
UPDATE characters SET voice_id = 'niah_voice' WHERE code = 'niah';


-- AI 답변 음성. 답변 하나에 음성 하나 (같은 답변은 한 번만 합성하고 다시 들을 때는 저장된 파일을 쓴다)
-- 실패 이유는 저장하지 않는다 (선제발화·기억 작업과 같이 로그로 확인)
CREATE TABLE message_voices (
                                message_id    BIGINT       PRIMARY KEY REFERENCES messages (id),
                                status        VARCHAR(20)  NOT NULL,             -- GENERATING(합성 중) / READY(재생 가능) / FAILED(실패, 다시 요청하면 재시도)
                                voice_id      VARCHAR(50)  NOT NULL,             -- 합성에 쓴 캐릭터 음성 ID. 캐릭터 설정이 나중에 바뀌어도 어떤 목소리로 만들었는지 남긴다
                                storage_key   VARCHAR(512),                      -- S3 키 chat-audio/{characterId}/{messageId}.wav. READY일 때만
                                requested_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),  -- 마지막 합성 요청 시각. 오래된 GENERATING을 실패로 보는 기준

                                CONSTRAINT ck_message_voices_status CHECK (status IN ('GENERATING', 'READY', 'FAILED')),
                                CONSTRAINT ck_message_voices_ready  CHECK ((status = 'READY') = (storage_key IS NOT NULL)),
                                CONSTRAINT ck_message_voices_key    CHECK (storage_key IS NULL OR storage_key LIKE 'chat-audio/%')
);
