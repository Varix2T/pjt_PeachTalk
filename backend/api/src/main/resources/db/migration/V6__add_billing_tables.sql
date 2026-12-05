-- 정기결제·저장 카드 (S15P31C109-130). V2(단건 결제 기준)를 보완한다
-- 1차 범위: 토스페이먼츠 자동결제(빌링키)·해지·저장 카드. 환불은 2차
-- subscriptions(이용 기간)는 그대로 쓴다: 결제 1건 = 이용 기간 1개월, 현재 플랜은 조회 시점에 판단


-- 토스 구매자 키. 회원마다 하나, 바꾸지 않는다 (같은 회원의 모든 카드·갱신 결제에 같은 값)
CREATE TABLE payment_customers (
                                   member_id     BIGINT      PRIMARY KEY REFERENCES members (id),
                                   customer_key  VARCHAR(64) NOT NULL,             -- 추측 불가 값. 회원 ID를 그대로 쓰지 않음

                                   CONSTRAINT ux_payment_customers_key UNIQUE (customer_key)
);


-- 저장된 카드(빌링키). 회원당 여러 장. 원문은 저장하지 않고 암호화한 값만 (AES-GCM, 키는 환경변수)
-- 삭제: 토스 빌링키 삭제가 성공한 뒤 행을 지운다 (실패하면 남겨 두고 다시 시도)
-- 목록은 id 내림차순(최근 등록 순)
CREATE TABLE billing_keys (
                              id                     BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
                              member_id              BIGINT       NOT NULL REFERENCES members (id),
                              billing_key_encrypted  VARCHAR(512) NOT NULL,
                              card_company           VARCHAR(50),           -- 표시용 카드사 이름
                              card_masked_number     VARCHAR(30)            -- 토스가 준 가린 번호 그대로
);
CREATE INDEX ix_billing_keys_member ON billing_keys (member_id);


-- 자동 갱신 계약
-- ACTIVE: current_period_end에 자동 결제 / CANCEL_SCHEDULED: 해지함, 기간 끝에 종료 / ENDED: 끝남
-- 갱신 결제가 카드 거절이면 재시도 없이 ENDED(PAYMENT_FAILED). 통신 실패는 다음 실행 때 결제 조회로 확인
CREATE TABLE auto_renewals (
                               id                  BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
                               member_id           BIGINT      NOT NULL REFERENCES members (id),
                               plan_code           VARCHAR(20) NOT NULL REFERENCES plans (code),
                               billing_key_id      BIGINT      REFERENCES billing_keys (id) ON DELETE SET NULL,  -- 종료된 계약은 카드가 지워질 수 있음
                               status              VARCHAR(20) NOT NULL DEFAULT 'ACTIVE',
                               current_period_no   INT         NOT NULL DEFAULT 1,      -- 지금 몇 번째 기간인지
                               current_period_end  TIMESTAMPTZ NOT NULL,                -- 현재 기간 끝 = 다음 결제 시각
                               started_at          TIMESTAMPTZ NOT NULL DEFAULT now(),  -- 처음 구독한 시각
                               canceled_at         TIMESTAMPTZ,                         -- 해지 버튼 누른 시각
                               ended_at            TIMESTAMPTZ,                         -- 계약이 실제로 끝난 시각
                               end_type            VARCHAR(20),                         -- 끝난 방식 (기록용). 결제 실패의 구체적 이유는 payments.failure_*
                               version             BIGINT      NOT NULL DEFAULT 0,      -- 낙관적 잠금 (스케줄러·해지·탈퇴 동시 수정 방지)

                               CONSTRAINT ck_auto_renewals_status      CHECK (status IN ('ACTIVE', 'CANCEL_SCHEDULED', 'ENDED')),
                               CONSTRAINT ck_auto_renewals_plan        CHECK (plan_code <> 'FREE'),
                               CONSTRAINT ck_auto_renewals_period_no   CHECK (current_period_no >= 1),
                               CONSTRAINT ck_auto_renewals_billing_key CHECK (status = 'ENDED' OR billing_key_id IS NOT NULL),
                               CONSTRAINT ck_auto_renewals_canceled    CHECK (status <> 'CANCEL_SCHEDULED' OR canceled_at IS NOT NULL),
                               CONSTRAINT ck_auto_renewals_ended       CHECK ((status = 'ENDED') = (ended_at IS NOT NULL)),
                               -- end_type IS NOT NULL을 따로 적는다: NULL IN (...)은 거짓이 아니라 NULL이라 CHECK를 통과해 버린다
                               CONSTRAINT ck_auto_renewals_end_type    CHECK (
                                   (status = 'ENDED' AND end_type IS NOT NULL AND end_type IN ('EXPIRED', 'PAYMENT_FAILED', 'WITHDRAWN'))
                                       OR (status <> 'ENDED' AND end_type IS NULL)
                                   )
);
-- 회원당 살아 있는 계약은 하나 → 유료 이용 중 중복 구독 방지
CREATE UNIQUE INDEX ux_auto_renewals_live_member
    ON auto_renewals (member_id) WHERE status <> 'ENDED';
-- 스케줄러: 기간이 끝난 살아 있는 계약 찾기 (ACTIVE는 결제, CANCEL_SCHEDULED는 종료)
CREATE INDEX ix_auto_renewals_due
    ON auto_renewals (current_period_end) WHERE status <> 'ENDED';
-- 카드 삭제 전 "이 카드를 쓰는 살아 있는 계약이 있는지" 확인
CREATE INDEX ix_auto_renewals_billing_key
    ON auto_renewals (billing_key_id) WHERE status <> 'ENDED';


-- 결제: 계약·회차 연결, 결제 시점 카드 정보
-- period_no = 1 은 첫 결제(주문 때부터 1), 2 이상은 자동 갱신 결제
-- 갱신은 시도마다 주문번호가 다르다 (renew-{계약ID}-{회차}-{시도}). 같은 회차 중복 결제는 부분 UNIQUE로 막는다
-- status의 CANCELED는 V2부터 있던 값이며 1차(환불 없음)에서는 쓰지 않는다
ALTER TABLE payments
    ADD COLUMN auto_renewal_id     BIGINT      REFERENCES auto_renewals (id),  -- 첫 결제 주문(READY)·실패 단계에서는 NULL
    ADD COLUMN period_no           INT         NOT NULL DEFAULT 1,
    ADD COLUMN card_company        VARCHAR(50),        -- 결제에 쓴 카드. 카드 행을 지워도 내역에 남도록 복사
    ADD COLUMN card_masked_number  VARCHAR(30),
    ADD CONSTRAINT ck_payments_period_no CHECK (period_no >= 1),
    -- 갱신 결제는 항상 계약에 연결
    ADD CONSTRAINT ck_payments_renewal   CHECK (period_no = 1 OR auto_renewal_id IS NOT NULL),
    -- 승인된 결제는 항상 계약에 연결 (첫 결제도 승인되는 순간 계약이 생긴다)
    ADD CONSTRAINT ck_payments_linked    CHECK (status <> 'APPROVED' OR auto_renewal_id IS NOT NULL);
-- 같은 계약·같은 회차에 진행 중(READY)이거나 성공한(APPROVED) 결제는 하나만. 실패(FAILED)는 제외
CREATE UNIQUE INDEX ux_payments_renewal_period
    ON payments (auto_renewal_id, period_no) WHERE status IN ('READY', 'APPROVED');
CREATE INDEX ix_payments_auto_renewal ON payments (auto_renewal_id);
