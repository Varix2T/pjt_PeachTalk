-- 장기기억 테이블 연습: 면접 예시를 손으로 재현한다.
-- 실행: docker exec -it peachtalk-db psql -U peachtalk -d peachtalk  (Git Bash는 앞에 winpty)
-- 아래를 단계별로 붙여 넣는다. 마지막 단계에서 연습 데이터를 지운다.
--
-- 사용자 A = user_id 1, 캐릭터 아야 = character_id 1 로 가정한다.

-- 0) 이 접속에서는 시각을 한국 시간으로 표시한다. (저장은 시간대 포함 값이라 바뀌지 않는다)
SET timezone = 'Asia/Seoul';

--    적용된 마이그레이션 버전 확인. 0002가 나와야 한다.
SELECT * FROM ai.alembic_version;


-- 1) 메시지 101 도착: 사건 3개 등록 (일정 1개, 취향 2개)
--    RETURNING: 방금 넣은 행의 값을 바로 보여 달라는 뜻
INSERT INTO ai.memory_events (user_id, character_id, kind, event_key)
VALUES (1, 1, 'schedule',   'interview:피치회사'),
       (1, 1, 'preference', 'food:매운음식'),
       (1, 1, 'preference', 'food:순한로제떡볶이')
RETURNING id, kind, event_key;


-- 2) 각 사건의 첫 버전. event_id는 1)에서 받은 id를 쓴다.
--    '+09'는 한국 시간대. NULL은 "값 없음"(취향에는 일정 시각이 없다).
INSERT INTO ai.memory_versions (event_id, version, content, event_at, status, source_message_id)
VALUES (1, 1, '10월 19일 오후 2시 피치회사 면접', '2026-10-19 14:00+09', 'active', 101),
       (2, 1, '매운 음식을 잘 못 먹음',            NULL,                  'active', 101),
       (3, 1, '순한 로제 떡볶이는 좋아함',          NULL,                  'active', 101);


-- 3) 현재 활성 기억 조회. 두 테이블을 JOIN해서 "사건 + 현재 버전"을 한 줄로 본다.
--    이 쿼리를 "활성 조회"라고 부르고 아래에서 계속 재사용한다.
SELECT e.id AS event_id, e.kind, e.event_key,
       v.version, v.content, v.event_at, v.source_message_id
FROM ai.memory_events e
JOIN ai.memory_versions v ON v.event_id = e.id
WHERE e.user_id = 1 AND e.character_id = 1
  AND NOT e.is_deleted
  AND v.status = 'active'
ORDER BY e.id;
-- 기대: 3행. 면접은 10/19 14:00.


-- 4) 다른 사용자(user_id 2)로 조회하면 아무것도 안 나와야 한다. (격리)
SELECT e.id, v.content
FROM ai.memory_events e
JOIN ai.memory_versions v ON v.event_id = e.id
WHERE e.user_id = 2 AND v.status = 'active';
-- 기대: 0행


-- 5) 메시지 125 도착: "그 면접 21일로 바뀌었어. 시간은 그대로야."
--    두 문장을 BEGIN~COMMIT으로 묶는다(트랜잭션). 중간에 실패하면 둘 다 취소된다.
BEGIN;
UPDATE ai.memory_versions
SET status = 'superseded'
WHERE event_id = 1 AND status = 'active';

INSERT INTO ai.memory_versions (event_id, version, content, event_at, status, source_message_id)
VALUES (1, 2, '면접이 10월 21일로 변경, 시간은 동일', '2026-10-21 14:00+09', 'active', 125);
COMMIT;


-- 6) 활성 조회(3번 쿼리)를 다시 실행한다.
--    기대: 면접은 version 2, 10/21 14:00, 근거 125. 취향 2개는 그대로.


-- 7) 면접 사건의 전체 이력. 19일 기록이 superseded로 남아 있다.
SELECT version, status, content, event_at, source_message_id
FROM ai.memory_versions
WHERE event_id = 1
ORDER BY version;


-- 8) DB가 규칙을 지키는지 실험 1: active가 두 개가 되게 넣어 본다. 오류가 나야 정상.
INSERT INTO ai.memory_versions (event_id, version, content, event_at, status, source_message_id)
VALUES (1, 3, '실수로 또 active', '2026-10-22 14:00+09', 'active', 130);
-- 기대: ERROR ... "ux_memory_versions_active"


-- 9) 실험 2: 없는 사건(99번)에 버전을 넣어 본다. 오류가 나야 정상.
INSERT INTO ai.memory_versions (event_id, version, content, status, source_message_id)
VALUES (99, 1, '주인 없는 버전', 'active', 131);
-- 기대: ERROR ... "memory_versions_event_id_fkey"


-- 10) 실험 3: 상태에 이상한 값을 넣어 본다. 오류가 나야 정상.
UPDATE ai.memory_versions SET status = 'deactive' WHERE id = 4;
-- 기대: ERROR ... "ck_memory_versions_status"


-- 11) 메시지 130 도착: "면접 취소됐어." 취소도 새 버전이다.
BEGIN;
UPDATE ai.memory_versions
SET status = 'superseded'
WHERE event_id = 1 AND status = 'active';

INSERT INTO ai.memory_versions (event_id, version, content, event_at, status, source_message_id)
VALUES (1, 3, '면접 취소됨', NULL, 'cancelled', 130);
COMMIT;


-- 12) 활성 조회(3번 쿼리)를 다시 실행한다.
--     기대: 면접이 사라지고 취향 2개만 남는다. (cancelled는 active가 아니므로)


-- 13) 사용자: "매운 음식 얘기는 잊어 줘." 사건 자체를 삭제 표시한다.
UPDATE ai.memory_events SET is_deleted = true WHERE id = 2;


-- 14) 활성 조회(3번 쿼리)를 다시 실행한다.
--     기대: 순한 로제 떡볶이 1행만 남는다.


-- 15) 하지만 이력은 남아 있다. (삭제 = 사용 안 함, 행 삭제 아님)
SELECT e.id, e.event_key, e.is_deleted, v.version, v.status, v.content
FROM ai.memory_events e
JOIN ai.memory_versions v ON v.event_id = e.id
ORDER BY e.id, v.version;


-- 16) 연습 데이터 정리. 사건을 지우면 FK의 ON DELETE CASCADE로 버전도 함께 지워진다.
DELETE FROM ai.memory_events;
SELECT count(*) AS events, (SELECT count(*) FROM ai.memory_versions) AS versions FROM ai.memory_events;
-- 기대: 0, 0
