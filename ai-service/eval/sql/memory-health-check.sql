-- 장기기억 운영 점검 (읽기 전용, ai 스키마만). 담당: 윤성용. S15P31C109-264
--
-- 서버: ssh로 EC2에 들어가 DB 컨테이너의 psql에 이 파일을 흘려 넣는다.
--   sudo docker exec -i peachtalk-prod-db-1 psql -X -U peachtalk_admin -d peachtalk < memory-health-check.sql
-- 로컬: DB_PORT=5433 docker compose -f ./infra/compose.local.yaml up -d db 뒤
--   docker exec -i peachtalk-local-db-1 psql -X -U peachtalk -d peachtalk < ai-service/eval/sql/memory-health-check.sql
--
-- 읽는 법: 1)·2)·10)에서 failed·retry·오래된 미완료가 0이면 워커는 정상이다. 7)이 0이 아니면 의미 검색에서 빠지는
-- 기억이 있다(백필 대상). 8)의 중앙값이 평소(약 8초)보다 크게 늘면 GMS나 워커 적체를 의심한다.
SET timezone = 'Asia/Seoul';
\pset format aligned
\pset border 1

\echo '=== 0) 마이그레이션 버전 ==='
SELECT version_num FROM ai.alembic_version;

\echo '=== 1) 최근 7일 기억 작업 상태별 개수 ==='
SELECT status, count(*) FROM ai.memory_jobs
WHERE created_at > now() - interval '7 days' GROUP BY status ORDER BY status;

\echo '=== 1b) 날짜별 작업 수 (최근 7일) ==='
SELECT (created_at AT TIME ZONE 'Asia/Seoul')::date AS day, count(*) AS jobs,
       count(*) FILTER (WHERE status = 'done') AS done,
       count(*) FILTER (WHERE status IN ('failed','retry')) AS failed_or_retry,
       count(*) FILTER (WHERE status IN ('registered','queued','running')) AS unfinished
FROM ai.memory_jobs WHERE created_at > now() - interval '7 days' GROUP BY 1 ORDER BY 1 DESC;

\echo '=== 2) 실패·재시도·미완료 작업 (최근 20건) ==='
SELECT id, user_id, character_id, status, attempts, created_at, updated_at, left(result::text, 160) AS result
FROM ai.memory_jobs WHERE status <> 'done' ORDER BY created_at DESC LIMIT 20;

\echo '=== 3) 사용자×캐릭터별 기억 수: 활성/삭제/보류 ==='
SELECT e.user_id, e.character_id,
       count(*) FILTER (WHERE e.deleted_at IS NULL)     AS active,
       count(*) FILTER (WHERE e.deleted_at IS NOT NULL) AS deleted,
       count(*) FILTER (WHERE e.pending_review)         AS pending
FROM ai.memory_events e GROUP BY 1,2 ORDER BY 1,2;

\echo '=== 4) 최근 저장된 활성 기억 40건 ==='
SELECT e.user_id AS u, e.character_id AS c, e.kind, v.version AS ver, left(v.content, 70) AS content,
       v.event_date, v.event_time, v.event_state, (v.embedding IS NOT NULL) AS emb, v.created_at
FROM ai.memory_events e JOIN ai.memory_versions v ON v.event_id = e.id AND v.version_status = 'current'
WHERE e.deleted_at IS NULL ORDER BY v.created_at DESC LIMIT 40;

\echo '=== 5) 정정·취소가 일어난 사건(버전 2 이상) 최근 10개의 전체 이력 ==='
SELECT e.id AS event_id, e.user_id AS u, e.character_id AS c, v.version AS ver, v.version_status AS vstatus,
       left(v.content, 70) AS content, v.event_date, v.event_time, v.event_state, v.source_message_id AS msg
FROM ai.memory_events e JOIN ai.memory_versions v ON v.event_id = e.id
WHERE e.id IN (SELECT event_id FROM ai.memory_versions GROUP BY event_id HAVING count(*) > 1 ORDER BY max(id) DESC LIMIT 10)
ORDER BY e.id DESC, v.version;

\echo '=== 6) 삭제된 사건 (잊어줘). content가 비워졌는지 ==='
SELECT e.id AS event_id, e.user_id AS u, e.character_id AS c, e.deleted_at, v.version AS ver, length(v.content) AS content_len,
       (v.embedding IS NULL) AS emb_cleared
FROM ai.memory_events e JOIN ai.memory_versions v ON v.event_id = e.id AND v.version_status = 'current'
WHERE e.deleted_at IS NOT NULL ORDER BY e.deleted_at DESC LIMIT 10;

\echo '=== 7) 임베딩 없는 활성 기억 수 (0이어야 의미 검색에 다 잡힘) ==='
SELECT count(*) AS active_without_embedding
FROM ai.memory_events e JOIN ai.memory_versions v ON v.event_id = e.id AND v.version_status = 'current'
WHERE e.deleted_at IS NULL AND v.embedding IS NULL;

\echo '=== 8) 작업 등록→완료 시간(초): 날짜별 건수·중앙값·p95·최대 ==='
SELECT (created_at AT TIME ZONE 'Asia/Seoul')::date AS day, count(*) AS done,
       round(percentile_cont(0.5) WITHIN GROUP (ORDER BY extract(epoch FROM updated_at - created_at))::numeric, 1) AS median_s,
       round(percentile_cont(0.95) WITHIN GROUP (ORDER BY extract(epoch FROM updated_at - created_at))::numeric, 1) AS p95_s,
       round(max(extract(epoch FROM updated_at - created_at))::numeric, 1) AS max_s
FROM ai.memory_jobs WHERE status = 'done' AND created_at > now() - interval '7 days' GROUP BY 1 ORDER BY 1 DESC;

\echo '=== 9) 게이트 판정 분포 (result JSON에 gate가 있으면) 최근 7일 ==='
SELECT coalesce(result->'gate'->>'decision', result->>'gate', '(없음)') AS gate, count(*)
FROM ai.memory_jobs WHERE status = 'done' AND created_at > now() - interval '7 days' GROUP BY 1 ORDER BY 2 DESC;

\echo '=== 10) 큐 상태: 미완료 작업 수와 가장 오래된 것의 나이(초). 워커가 멈췄는지 보는 지표 ==='
-- registered가 60초(-356에서 600 → 60), running이 lease(120초)를 넘겼으면 워커가 회수해야 한다(-264). 회수가 안 되고 쌓이면 워커가 죽은 것.
SELECT status, count(*) AS jobs,
       round(max(extract(epoch FROM now() - created_at))::numeric, 0) AS oldest_age_s,
       count(*) FILTER (WHERE status = 'retry' AND next_retry_at <= now()) AS retry_due,
       count(*) FILTER (WHERE status = 'running' AND lease_until < now()) AS lease_expired
FROM ai.memory_jobs WHERE status <> 'done' GROUP BY status ORDER BY status;

\echo '=== 11) failed 뒤에 막혀 있는 작업: 같은 사용자×캐릭터에 failed가 있어 집히지 않는 queued ==='
-- failed는 사람이 보고 처리해야 풀린다(전략 §5.4). 여기 행이 있으면 그 사용자의 새 기억이 멈춰 있다.
SELECT j.user_id, j.character_id, count(*) AS blocked_jobs, min(j.created_at) AS waiting_since,
       (SELECT min(f.id) FROM ai.memory_jobs f WHERE f.user_id = j.user_id AND f.character_id = j.character_id AND f.status = 'failed') AS failed_job_id
FROM ai.memory_jobs j
WHERE j.status IN ('queued','retry')
  AND EXISTS (SELECT 1 FROM ai.memory_jobs f WHERE f.user_id = j.user_id AND f.character_id = j.character_id
              AND f.status = 'failed' AND f.source_message_id < j.source_message_id)
GROUP BY 1,2 ORDER BY waiting_since;

\echo '=== 12) 큐 지표 한 줄 (S15P31C109-318): 밀린 작업 수, 가장 오래 기다린 작업의 나이(초), 경보 여부 ==='
-- 밀린 작업 = registered·queued·retry·running. failed는 사람이 풀 때까지 멈춰 있는 것이라 따로 센다(11번에서 본다).
-- 경보 기준(제안): 밀린 작업 50건 이상 또는 가장 오래된 것이 240초(4분) 이상.
-- 240초는 "대화 20턴이 지나가는 시간"이다(-353, eval/results/memory-delay-budget-2026-11-11.md). 답변은 최근 20턴을 보므로
-- 저장이 이보다 늦으면 그 말이 이력에서도 기억에서도 빠진 순간이 생긴다. -318의 처음 기준은 600초였다.
-- 50건은 워커 1개(시간당 약 1,200건)가 2.5분 걸려 비우는 양이다(eval/results/worker-throughput-2026-11-10.md).
-- 기준을 넘으면 워커가 멈췄거나, 들어오는 양이 처리량을 넘었거나, 답변 생성 실패로 registered에 멈춘 작업이 회수되지 않은 것(회수 60초, -356).
SELECT count(*) FILTER (WHERE status <> 'failed') AS backlog,
       count(*) FILTER (WHERE status = 'registered') AS registered,
       count(*) FILTER (WHERE status = 'queued') AS queued,
       count(*) FILTER (WHERE status = 'retry') AS retry,
       count(*) FILTER (WHERE status = 'running') AS running,
       count(*) FILTER (WHERE status = 'failed') AS failed,
       coalesce(round(max(extract(epoch FROM now() - created_at)) FILTER (WHERE status <> 'failed')), 0) AS oldest_wait_s,
       CASE WHEN count(*) FILTER (WHERE status <> 'failed') >= 50
              OR coalesce(max(extract(epoch FROM now() - created_at)) FILTER (WHERE status <> 'failed'), 0) >= 240
            THEN 'ALERT' ELSE 'ok' END AS alert
FROM ai.memory_jobs WHERE status <> 'done';

\echo '=== 12b) 최근 24시간 시간대별 들어온 작업 수와 그 작업들의 등록→완료 시간. 들어오는 양이 워커 처리량에 가까워지는지 ==='
-- 워커 1개의 처리량은 시간당 약 1,200건(12번 주석의 보고서). jobs가 1,000에 가까워지면 워커를 늘릴 때다.
SELECT date_trunc('hour', created_at) AS hour, count(*) AS jobs,
       count(*) FILTER (WHERE status <> 'done') AS not_done,
       round(percentile_cont(0.5) WITHIN GROUP (ORDER BY extract(epoch FROM updated_at - created_at))
             FILTER (WHERE status = 'done')::numeric, 1) AS median_s,
       round(max(extract(epoch FROM updated_at - created_at)) FILTER (WHERE status = 'done')::numeric, 1) AS max_s
FROM ai.memory_jobs WHERE created_at > now() - interval '24 hours' GROUP BY 1 ORDER BY 1 DESC;

\echo '=== 12c) 최근 7일 날짜별 저장 지연 (S15P31C109-353): 등록→완료가 한도 240초를 넘은 작업 수 ==='
-- over_240s가 0이 아니면 그 날 "20턴 안에 저장"을 못 지켰을 수 있다. max_s가 60 근처(-356 배포 전 날짜는 600 근처)면 답변 생성 실패로 registered에
-- 멈췄다가 회수된 것이다. 실제로 20턴이 먼저 지나갔는지는 eval/sql/turn-pace-check.sql E번으로 본다.
SELECT (created_at AT TIME ZONE 'Asia/Seoul')::date AS day, count(*) AS done_jobs,
       round(percentile_cont(0.5) WITHIN GROUP (ORDER BY extract(epoch FROM updated_at - created_at))::numeric, 1) AS median_s,
       round(max(extract(epoch FROM updated_at - created_at))::numeric, 1) AS max_s,
       count(*) FILTER (WHERE updated_at - created_at > interval '240 seconds') AS over_240s
FROM ai.memory_jobs WHERE status = 'done' AND created_at > now() - interval '7 days' GROUP BY 1 ORDER BY 1 DESC;
