-- 즉시 해지와 남은 기간 환불 (S15P31C109-385, SUB-7)
-- V6의 "환불은 2차"·"CANCELED는 쓰지 않는다" 주석은 그대로 두고(적용된 마이그레이션은 고치지 않는다), 바뀐 내용은 여기에 적는다
-- 환불은 토스 부분 취소로 한다. payments.status는 APPROVED 그대로 두고 환불은 이 테이블에만 남긴다
-- 처리: 계약 종료(TERMINATED)·이용 기간 끝 당기기·REQUESTED 저장을 한 트랜잭션에 → 토스 부분 취소 → DONE 또는 FAILED
--       응답을 모르면 REQUESTED로 남고 복구 스케줄러(S15P31C109-386)가 같은 멱등키로 다시 요청한다


-- 1. 계약 종료 방식에 즉시 해지(TERMINATED) 추가
ALTER TABLE auto_renewals DROP CONSTRAINT ck_auto_renewals_end_type;
ALTER TABLE auto_renewals
    ADD CONSTRAINT ck_auto_renewals_end_type CHECK (
        -- end_type IS NOT NULL을 따로 적는다: NULL IN (...)은 거짓이 아니라 NULL이라 CHECK를 통과해 버린다
        (status = 'ENDED' AND end_type IS NOT NULL
            AND end_type IN ('EXPIRED', 'PAYMENT_FAILED', 'WITHDRAWN', 'TERMINATED'))
        OR (status <> 'ENDED' AND end_type IS NULL)
    );


-- 2. 환불 (결제 하나에 한 번)
-- 금액 = 결제 금액 × 남은 일수 ÷ 기간 전체 일수 (원 미만 버림). 0원이면 행을 만들지 않는다
-- 이용 기간(subscriptions.expires_at)은 해지 시각으로 당겨지므로 원래 기간 끝은 period_end에 남긴다
CREATE TABLE payment_refunds (
    id                        BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    payment_id                BIGINT       NOT NULL REFERENCES payments (id),       -- 환불한 결제 (해지한 이용 기간의 결제)
    member_id                 BIGINT       NOT NULL REFERENCES members (id),
    auto_renewal_id           BIGINT       NOT NULL REFERENCES auto_renewals (id),  -- 즉시 해지한 계약
    amount                    INT          NOT NULL,             -- 환불 금액 (원)
    remaining_days            INT          NOT NULL,             -- 계산 근거: 남은 일수 (해지 다음 날부터, KST 날짜)
    total_days                INT          NOT NULL,             -- 계산 근거: 기간 전체 일수 (KST 날짜)
    period_end                TIMESTAMPTZ  NOT NULL,             -- 해지 전 원래 기간 끝
    status                    VARCHAR(20)  NOT NULL DEFAULT 'REQUESTED',
    idempotency_key           VARCHAR(64)  NOT NULL,             -- 토스 Idempotency-Key. 랜덤 값 (팀이 같은 테스트 키를 써서 ID 기반 값은 충돌)
    provider_transaction_key  VARCHAR(200),                      -- 토스 취소 거래 키 (DONE)
    failure_code              VARCHAR(100),                      -- 토스 거절 코드 (FAILED)
    failure_message           VARCHAR(500),
    requested_at              TIMESTAMPTZ  NOT NULL DEFAULT now(),
    completed_at              TIMESTAMPTZ,                       -- DONE 또는 FAILED가 된 시각

    CONSTRAINT ux_payment_refunds_payment  UNIQUE (payment_id),
    CONSTRAINT ux_payment_refunds_idem_key UNIQUE (idempotency_key),
    CONSTRAINT ck_payment_refunds_amount   CHECK (amount > 0),
    CONSTRAINT ck_payment_refunds_days     CHECK (total_days > 0 AND remaining_days BETWEEN 1 AND total_days),
    CONSTRAINT ck_payment_refunds_status   CHECK (status IN ('REQUESTED', 'DONE', 'FAILED')),
    CONSTRAINT ck_payment_refunds_done     CHECK (status <> 'DONE'   OR provider_transaction_key IS NOT NULL),
    CONSTRAINT ck_payment_refunds_failed   CHECK (status <> 'FAILED' OR failure_code IS NOT NULL),
    CONSTRAINT ck_payment_refunds_complete CHECK ((status = 'REQUESTED') = (completed_at IS NULL))
);
CREATE INDEX ix_payment_refunds_member ON payment_refunds (member_id);
-- 복구 스케줄러: 오래된 REQUESTED 찾기
CREATE INDEX ix_payment_refunds_requested ON payment_refunds (requested_at) WHERE status = 'REQUESTED';
-- 관리자 대시보드: 이번 달 완료된 환불 합계
CREATE INDEX ix_payment_refunds_completed ON payment_refunds (completed_at) WHERE status = 'DONE';
