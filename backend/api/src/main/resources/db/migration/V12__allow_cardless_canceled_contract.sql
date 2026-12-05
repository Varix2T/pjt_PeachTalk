-- 첫 결제 결과 복구 (S15P31C109-233)
-- dev의 V11(캐릭터 말투 2차 수정)과 번호가 겹쳐 V12로 옮겼다
-- 예전 번호(V11)로 이미 적용된 DB에서 다시 돌아도 오류가 나지 않도록 IF EXISTS / IF NOT EXISTS를 쓴다
-- (그런 DB는 flyway_schema_history의 version '11' 행을 지운 뒤 기동하면 V11·V12가 순서대로 적용된다)

-- 1. 카드 없는 해지 예약 계약 허용
-- 토스에서는 첫 결제가 승인됐는데 서버 저장이 실패하면(승인 직후 장애) 새로 등록한 카드 행도 롤백된다
-- 복구 작업은 이용 기간 1개월만 주고 자동 갱신 없이 끝나는 "해지 예약" 계약을 카드 없이 만든다
-- 해지 예약은 기간 끝에 결제 없이 종료되므로(자동 갱신 스케줄러) 카드가 필요 없다. 자동 결제하는 ACTIVE만 카드가 꼭 있어야 한다
ALTER TABLE auto_renewals DROP CONSTRAINT IF EXISTS ck_auto_renewals_billing_key;
ALTER TABLE auto_renewals
    ADD CONSTRAINT ck_auto_renewals_billing_key CHECK (status <> 'ACTIVE' OR billing_key_id IS NOT NULL);

-- 2. 복구 대상 찾기용 인덱스: 오래된 READY 첫 결제 (주문만 하고 결제하지 않은 주문도 여기에 쌓였다가 FAILED로 정리된다)
CREATE INDEX IF NOT EXISTS ix_payments_ready_first_created
    ON payments (created_at) WHERE status = 'READY' AND period_no = 1;
