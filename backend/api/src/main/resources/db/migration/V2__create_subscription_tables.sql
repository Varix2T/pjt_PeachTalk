-- 구독·결제·사용량 (SUB-1·2, PAY-1~3)

-- 플랜 (가격은 설정값, 코드에 고정하지 않음. 화면에는 가격 오름차순으로 표시)
CREATE TABLE plans (
                       code           VARCHAR(20) PRIMARY KEY,                  -- FREE, PRO, MAX
                       name           VARCHAR(50) NOT NULL,
                       monthly_price  INT         NOT NULL,
                       active         BOOLEAN     NOT NULL DEFAULT true,

                       CONSTRAINT ck_plans_price CHECK (monthly_price >= 0)
);


-- 플랜별 한도 (행이 없으면 해당 기능 미제공으로 본다)
CREATE TABLE plan_limits (
                             plan_code    VARCHAR(20) NOT NULL REFERENCES plans (code),
                             limit_type   VARCHAR(30) NOT NULL,
                             limit_value  INT         NOT NULL,

                             PRIMARY KEY (plan_code, limit_type),
                             CONSTRAINT ck_plan_limits_type  CHECK (limit_type IN ('CHAT_DAILY', 'TTS_DAILY', 'PROACTIVE_DAILY')),
                             CONSTRAINT ck_plan_limits_value CHECK (limit_value >= 0)
);


-- 결제 (PAY-1 주문 생성 → PAY-2 승인 확인)
CREATE TABLE payments (
                          id                    BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
                          member_id             BIGINT       NOT NULL REFERENCES members (id),
                          order_id              VARCHAR(64)  NOT NULL,             -- 서버가 만든 주문번호, PG 멱등 키로도 사용
                          provider              VARCHAR(20)  NOT NULL,             -- TOSS 등 결제 채널
                          provider_payment_key  VARCHAR(200),                      -- PG 거래 키, 승인 후 채움
                          plan_code             VARCHAR(20)  NOT NULL REFERENCES plans (code),
                          amount                INT          NOT NULL,             -- 주문 시점 가격 (승인 시 금액 검증 기준)
                          status                VARCHAR(20)  NOT NULL DEFAULT 'READY',
                          failure_code          VARCHAR(100),
                          failure_message       VARCHAR(500),
                          created_at            TIMESTAMPTZ  NOT NULL DEFAULT now(),  -- 주문 생성 시각
                          approved_at           TIMESTAMPTZ,                          -- 실제 결제 시각

                          CONSTRAINT ux_payments_order_id     UNIQUE (order_id),
                          CONSTRAINT ux_payments_provider_key UNIQUE (provider, provider_payment_key),
                          CONSTRAINT ck_payments_status       CHECK (status IN ('READY', 'APPROVED', 'FAILED', 'CANCELED')),
                          CONSTRAINT ck_payments_amount       CHECK (amount > 0),
                          CONSTRAINT ck_payments_approved     CHECK (
                              status <> 'APPROVED' OR (provider_payment_key IS NOT NULL AND approved_at IS NOT NULL)
                              )
);
CREATE INDEX ix_payments_member_created ON payments (member_id, created_at DESC);


-- 구독 (한 행 = 한 이용 기간, 이력이 남는다)
CREATE TABLE subscriptions (
                               id          BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
                               member_id   BIGINT      NOT NULL REFERENCES members (id) ON DELETE CASCADE,
                               plan_code   VARCHAR(20) NOT NULL REFERENCES plans (code),
                               payment_id  BIGINT      REFERENCES payments (id),        -- Free는 NULL
                               started_at  TIMESTAMPTZ NOT NULL DEFAULT now(),          -- Free는 가입 시각
                               expires_at  TIMESTAMPTZ,                                 -- Free는 NULL (만료 없음)

                               CONSTRAINT ux_subscriptions_payment UNIQUE (payment_id),
                               CONSTRAINT ck_subscriptions_period  CHECK (expires_at IS NULL OR expires_at > started_at),
                               CONSTRAINT ck_subscriptions_kind    CHECK (
                                   (plan_code = 'FREE'  AND payment_id IS NULL     AND expires_at IS NULL) OR
                                   (plan_code <> 'FREE' AND payment_id IS NOT NULL AND expires_at IS NOT NULL)
                                   )
);

-- 회원당 Free 구독은 하나
CREATE UNIQUE INDEX ux_subscriptions_free_per_member
    ON subscriptions (member_id) WHERE plan_code = 'FREE';
-- 현재 유료 구독 조회용
CREATE INDEX ix_subscriptions_member_expires
    ON subscriptions (member_id, expires_at DESC) WHERE plan_code <> 'FREE';


-- 하루 사용량 (KST 날짜 기준, 날짜가 바뀌면 새 행)
CREATE TABLE daily_usages (
                              member_id   BIGINT      NOT NULL REFERENCES members (id) ON DELETE CASCADE,
                              usage_date  DATE        NOT NULL,
                              usage_type  VARCHAR(20) NOT NULL,
                              used_count  INT         NOT NULL DEFAULT 0,

                              PRIMARY KEY (member_id, usage_date, usage_type),
                              CONSTRAINT ck_daily_usages_type  CHECK (usage_type IN ('CHAT', 'TTS', 'PROACTIVE')),
                              CONSTRAINT ck_daily_usages_count CHECK (used_count >= 0)
);