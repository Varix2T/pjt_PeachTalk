-- 일정 기반(SCHEDULE) 선제발화 계획 (S15P31C109-321, 설계: backend/docs/proactive-message.md 11절)
-- V14의 예비 칸을 실제로 쓴다: schedule_id = 기억 모듈 일정의 event_id, schedule_version = version_id

-- version_id는 ai.memory_versions.id(BIGINT)라서 INTEGER 칸을 넓힌다 (지금까지 값은 전부 NULL)
ALTER TABLE proactive_plans
    ALTER COLUMN schedule_version TYPE BIGINT;

-- SCHEDULE 계획은 일정 ID·버전이 반드시 있고, IDLE 계획은 없다
ALTER TABLE proactive_plans
    ADD CONSTRAINT ck_proactive_plans_schedule
        CHECK ((trigger_type = 'SCHEDULE') = (schedule_id IS NOT NULL AND schedule_version IS NOT NULL));

-- 같은 일정·버전으로 살아 있는(PLANNED) 또는 이미 보낸(SENT) 계획은 하나만.
-- SKIPPED·CANCELED는 걸리지 않아 다음 스캔이 다시 계획할 수 있다 (기억 처리 중 hold, 대화 중 취소 등의 재시도).
-- 스캔이 조회로 거르더라도 DB가 최종 보장한다 (V14의 대화방당 PLANNED 1개와 같은 방식)
CREATE UNIQUE INDEX ux_proactive_plans_schedule_active
    ON proactive_plans (schedule_id, schedule_version)
    WHERE trigger_type = 'SCHEDULE' AND status IN ('PLANNED', 'SENT');

-- 스캔이 "이 일정·버전으로 만든 계획"을 상태와 상관없이 조회한다 (중복·재시도 횟수 확인)
CREATE INDEX idx_proactive_plans_schedule
    ON proactive_plans (schedule_id, schedule_version)
    WHERE schedule_id IS NOT NULL;
