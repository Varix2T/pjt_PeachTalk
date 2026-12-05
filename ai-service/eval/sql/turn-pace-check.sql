-- 대화 20턴이 지나가는 데 걸리는 시간 (읽기 전용, ai 스키마만). 담당: 윤성용. S15P31C109-353
--
-- 왜 재나: 답변은 최근 20턴을 항상 보므로, 기억 저장이 늦어서 문제가 되는 때는 그 말이 20턴 밖으로 밀린 뒤다.
--   그래서 "저장이 얼마나 늦어도 되나"의 한도는 "20턴이 지나가는 시간"이다.
-- 무엇으로 재나: ai.memory_jobs는 사용자 메시지 1개(= 1턴)마다 한 행이고 created_at이 그 메시지가 들어온 시각이다.
--   같은 사용자·캐릭터 안에서 어떤 작업과 그 20번째 뒤 작업의 등록 시각 차이를 "20턴 소요 시간"으로 본다.
--   (정확히는 21번째 뒤 턴부터 그 말이 이력에서 빠지므로 20번째로 재면 한 턴만큼 엄격한 쪽이다.)
-- 못 재는 것: 입력 가드레일에 막힌 메시지는 작업이 없어 턴에서 빠진다. 선제발화도 작업이 없다.
--
-- 서버: sudo docker exec -i peachtalk-prod-db-1 psql -X -U peachtalk_admin -d peachtalk < turn-pace-check.sql
-- 로컬: docker exec -i peachtalk-local-db-1 psql -X -U peachtalk -d peachtalk < ai-service/eval/sql/turn-pace-check.sql
SET timezone = 'Asia/Seoul';
SET default_transaction_read_only = on;
\pset format aligned
\pset border 1

\echo '=== A) 자료 규모: 작업 수, 대화 범위(사용자x캐릭터) 수, 기간 ==='
SELECT count(*) AS jobs,
       count(DISTINCT (user_id, character_id)) AS scopes,
       count(DISTINCT user_id) AS users,
       min(created_at) AS first_job, max(created_at) AS last_job
FROM ai.memory_jobs;

\echo '=== B) 대화 범위별 누적 턴 수 분포: 21턴 이상이어야 20턴 창을 하나라도 만들 수 있다 ==='
WITH s AS (SELECT user_id, character_id, count(*) AS turns FROM ai.memory_jobs GROUP BY 1, 2)
SELECT count(*) AS scopes,
       count(*) FILTER (WHERE turns >= 21) AS scopes_21_plus,
       count(*) FILTER (WHERE turns >= 50) AS scopes_50_plus,
       count(*) FILTER (WHERE turns >= 100) AS scopes_100_plus,
       percentile_cont(0.5) WITHIN GROUP (ORDER BY turns) AS median_turns,
       max(turns) AS max_turns
FROM s;

\echo '=== C) 20턴 소요 시간 분포(분). 창은 한 턴씩 밀며 겹쳐 센다 ==='
WITH w AS (
    SELECT user_id, character_id,
           extract(epoch FROM lead(created_at, 20) OVER (PARTITION BY user_id, character_id ORDER BY source_message_id)
                              - created_at) / 60.0 AS minutes
    FROM ai.memory_jobs
)
SELECT count(*) AS windows,
       count(DISTINCT (user_id, character_id)) AS scopes,
       round(min(minutes)::numeric, 1) AS min_m,
       round(percentile_cont(0.01) WITHIN GROUP (ORDER BY minutes)::numeric, 1) AS p1_m,
       round(percentile_cont(0.05) WITHIN GROUP (ORDER BY minutes)::numeric, 1) AS p5_m,
       round(percentile_cont(0.10) WITHIN GROUP (ORDER BY minutes)::numeric, 1) AS p10_m,
       round(percentile_cont(0.25) WITHIN GROUP (ORDER BY minutes)::numeric, 1) AS p25_m,
       round(percentile_cont(0.50) WITHIN GROUP (ORDER BY minutes)::numeric, 1) AS median_m
FROM w WHERE minutes IS NOT NULL;

\echo '=== C2) 20턴 창 중 몇 분 안에 끝난 것의 개수와 비율 ==='
WITH w AS (
    SELECT extract(epoch FROM lead(created_at, 20) OVER (PARTITION BY user_id, character_id ORDER BY source_message_id)
                              - created_at) / 60.0 AS minutes
    FROM ai.memory_jobs
)
SELECT limit_m,
       count(*) FILTER (WHERE minutes <= limit_m) AS windows_within,
       round(100.0 * count(*) FILTER (WHERE minutes <= limit_m) / nullif(count(*), 0), 1) AS pct
FROM w CROSS JOIN (VALUES (2), (3), (5), (10), (20), (60)) AS t(limit_m)
WHERE minutes IS NOT NULL GROUP BY limit_m ORDER BY limit_m;

\echo '=== C3) 대화 범위마다 가장 빨랐던 20턴(분): 창이 겹쳐 한 사람이 분포를 끌고 가는지 본다 ==='
WITH w AS (
    SELECT user_id, character_id,
           extract(epoch FROM lead(created_at, 20) OVER (PARTITION BY user_id, character_id ORDER BY source_message_id)
                              - created_at) / 60.0 AS minutes
    FROM ai.memory_jobs
), f AS (SELECT user_id, character_id, min(minutes) AS fastest FROM w WHERE minutes IS NOT NULL GROUP BY 1, 2)
SELECT count(*) AS scopes,
       round(min(fastest)::numeric, 1) AS min_m,
       round(percentile_cont(0.10) WITHIN GROUP (ORDER BY fastest)::numeric, 1) AS p10_m,
       round(percentile_cont(0.25) WITHIN GROUP (ORDER BY fastest)::numeric, 1) AS p25_m,
       round(percentile_cont(0.50) WITHIN GROUP (ORDER BY fastest)::numeric, 1) AS median_m,
       round(percentile_cont(0.75) WITHIN GROUP (ORDER BY fastest)::numeric, 1) AS p75_m
FROM f;

\echo '=== C4) 가장 빨랐던 20턴 10개 (테스트 계정인지 눈으로 확인용) ==='
WITH w AS (
    SELECT user_id, character_id, created_at AS started,
           extract(epoch FROM lead(created_at, 20) OVER (PARTITION BY user_id, character_id ORDER BY source_message_id)
                              - created_at) / 60.0 AS minutes
    FROM ai.memory_jobs
)
SELECT user_id, character_id, started, round(minutes::numeric, 1) AS minutes
FROM w WHERE minutes IS NOT NULL ORDER BY minutes LIMIT 10;

\echo '=== D) 턴 사이 간격(초). 30분 넘게 쉰 것은 자리를 뜬 것으로 보고 뺀다. 간격 x 20 = 이어서 말할 때의 20턴 시간 ==='
WITH g AS (
    SELECT extract(epoch FROM created_at - lag(created_at) OVER (PARTITION BY user_id, character_id ORDER BY source_message_id)) AS gap_s
    FROM ai.memory_jobs
)
SELECT count(*) AS gaps_all,
       count(*) FILTER (WHERE gap_s <= 1800) AS gaps_within_30m,
       round((percentile_cont(0.05) WITHIN GROUP (ORDER BY gap_s) FILTER (WHERE gap_s <= 1800))::numeric, 1) AS p5_s,
       round((percentile_cont(0.10) WITHIN GROUP (ORDER BY gap_s) FILTER (WHERE gap_s <= 1800))::numeric, 1) AS p10_s,
       round((percentile_cont(0.25) WITHIN GROUP (ORDER BY gap_s) FILTER (WHERE gap_s <= 1800))::numeric, 1) AS p25_s,
       round((percentile_cont(0.50) WITHIN GROUP (ORDER BY gap_s) FILTER (WHERE gap_s <= 1800))::numeric, 1) AS median_s,
       round((percentile_cont(0.75) WITHIN GROUP (ORDER BY gap_s) FILTER (WHERE gap_s <= 1800))::numeric, 1) AS p75_s
FROM g WHERE gap_s IS NOT NULL;

\echo '=== E) 실제로 늦은 적이 있었나: 완료된 작업 중, 저장이 끝나기 전에 20턴이 먼저 지나간 것 ==='
-- updated_at은 done이 된 시각이다. 20번째 뒤 턴이 그보다 먼저 들어왔으면 그 말은 기억 없이 이력에서 빠진 순간이 있었다.
WITH w AS (
    SELECT status, created_at, updated_at,
           lead(created_at, 20) OVER (PARTITION BY user_id, character_id ORDER BY source_message_id) AS turn20_at
    FROM ai.memory_jobs
)
SELECT count(*) FILTER (WHERE status = 'done') AS done_jobs,
       count(*) FILTER (WHERE status = 'done' AND turn20_at IS NOT NULL) AS done_with_20_later_turns,
       count(*) FILTER (WHERE status = 'done' AND turn20_at < updated_at) AS stored_after_20_turns,
       round((percentile_cont(0.50) WITHIN GROUP (ORDER BY extract(epoch FROM updated_at - created_at))
              FILTER (WHERE status = 'done'))::numeric, 1) AS store_median_s,
       round((percentile_cont(0.95) WITHIN GROUP (ORDER BY extract(epoch FROM updated_at - created_at))
              FILTER (WHERE status = 'done'))::numeric, 1) AS store_p95_s,
       round((max(extract(epoch FROM updated_at - created_at)) FILTER (WHERE status = 'done'))::numeric, 1) AS store_max_s
FROM w;
