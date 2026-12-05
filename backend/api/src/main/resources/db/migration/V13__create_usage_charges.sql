-- 하루 사용량 차감 기록 (S15P31C109-222)
-- daily_usages는 "오늘 몇 번 썼는지"만 센다. 이 테이블은 요청 하나마다 "셌는지·돌려줬는지"를 남긴다
--  - 같은 요청(재시도)이 다시 와도 두 번 차감하지 않는다 (request_key UNIQUE)
--  - 같은 차감을 두 번 환불하지 않는다 (status가 CHARGED일 때만 환불)
--  - 환불은 차감한 날짜(usage_date)에서 뺀다 (자정을 넘겨 환불돼도 맞는 날짜에서 빠진다)
-- 차감과 기록은 한 트랜잭션에서 처리한다. 한도 초과(429)면 기록도 함께 취소된다
CREATE TABLE usage_charges (
                               id           BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
                               member_id    BIGINT       NOT NULL REFERENCES members (id) ON DELETE CASCADE,
                               usage_type   VARCHAR(20)  NOT NULL,              -- daily_usages.usage_type과 같은 값
                               request_key  VARCHAR(200) NOT NULL,              -- 요청 식별자. 채팅은 chat:{대화ID}:{clientMessageId}
                               usage_date   DATE         NOT NULL,              -- 횟수를 센 KST 날짜 (다시 차감되면 그날 날짜로 바뀐다)
                               status       VARCHAR(20)  NOT NULL,              -- CHARGED(셌음) / REFUNDED(돌려줌)
                               created_at   TIMESTAMPTZ  NOT NULL DEFAULT now(), -- 처음 차감한 시각
                               updated_at   TIMESTAMPTZ  NOT NULL DEFAULT now(), -- 마지막으로 상태가 바뀐 시각 (환불·다시 차감)

                               CONSTRAINT ux_usage_charges_request UNIQUE (member_id, usage_type, request_key),
                               CONSTRAINT ck_usage_charges_type    CHECK (usage_type IN ('CHAT', 'TTS', 'PROACTIVE')),
                               CONSTRAINT ck_usage_charges_status  CHECK (status IN ('CHARGED', 'REFUNDED'))
);
