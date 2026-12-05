# 재시도·잠금 뒤 기억 작업 중복 확인 (S15P31C109-263, 2026-11-05)

-215(Redis 잠금 409)·-216(같은 메시지 재시도)이 dev에 머지된 뒤, 기억 쪽 가정 **"(user, character, message) 기억 작업 한 행"** 이 실제 경로에서 지켜지는지 세 경우로 확인한 기록. 담당: 윤성용. 수정은 하지 않았다.

## 조건

- 코드: dev `3ba0379`(2026-11-04, -266 멀티모듈·-215·-216·-281 포함). 서비스 코드 수정 없음.
- Spring: `backend/api/.env`에 `AI_CLIENT=fastapi`, 읽기 타임아웃 30초, 갱신·복구 스케줄러 끔. jar(`./mvnw -q package -DskipTests`)를 `backend/api/`에서 실행. Flyway V7~V12 적용됨(V9 `client_message_id`).
- FastAPI: `.env`의 GMS 설정 그대로(페르소나·가드레일·게이트). 워커 꺼짐(`MEMORY_WORKER_ENABLED` 기본 false). `MEMORY_TIMING_FILE` 켜서 `register`의 `existing` 값을 봄. 2-fail 단계만 `GMS_TIMEOUT_SECONDS=0.001`로 띄워 답변 모델 호출을 일부러 실패시킴.
- 실행 도구: `eval/retry_check.py` (판정 함수 단위 테스트 `tests/test_eval_retry_check.py` 5개 통과). 테스트 계정 memberId=2, 캐릭터 3(니아), 대화방 2(이전 -241 재생의 이력이 남아 있는 방).
- GMS 호출: 약 10회 (답변 3 + 가드레일 입력 4·출력 3. 게이트·추출은 워커 꺼짐이라 0).

## 결과: 세 경우 모두 기대와 일치

| 경우 | 보낸 것 | 응답 | 메시지 | `ai.memory_jobs` | 판정 |
| --- | --- | --- | --- | --- | --- |
| 1 | 같은 `clientMessageId` 두 번 | 1차 200 (7,283ms) / 2차 200 (**21ms**) | 둘 다 user 47 · assistant 48 | 행 281 하나 (`registered`→`queued`). FastAPI `register` 기록 1건(`existing=false`), 2차는 FastAPI 호출 없음 | 통과 |
| 2-fail | FastAPI 답변 모델 1ms 타임아웃 상태에서 1회 | 504 `AI_TIMEOUT` (2,569ms) | user 49 `NORMAL` 저장, 답변 없음 | 행 282 `registered`(`existing=false`), 응답 전 commit돼 남음 | 통과 |
| 2-retry | FastAPI 정상 재시작 뒤 같은 `clientMessageId` | 200 (8,218ms) | **같은 user 49**, assistant 50 새로 저장 | **같은 행 282** `registered`→`queued`. FastAPI `register` 기록 `existing=true`(42ms) | 통과 |
| 3 | 답변 생성 중(0.5초 뒤) 같은 대화에 다른 `clientMessageId` | 1차 200 (9,298ms) / 2차 **409 `CHAT_REPLY_IN_PROGRESS`** (57ms) | 2차 메시지 저장 안 됨 | 행 1개만 증가(1차 것). 2차는 FastAPI에 닿지 않음 | 통과 |

원본 JSON: `eval/results/retry-check-2026-11-05.json` (git 제외).

판정 기준(코드 `judge_case*`):
- 1번: 두 응답의 user·assistant 메시지 ID가 같고 작업 행이 1개.
- 2-fail: 504, 사용자 메시지 저장, 바로 뒤 assistant 없음, 작업 행 1개 `registered`.
- 2-retry: 200, 처음과 같은 사용자 메시지 ID, 작업 행 ID 그대로, 상태가 `queued` 이상.
- 3번: 1차 200, 2차 409 `CHAT_REPLY_IN_PROGRESS`, 2차 메시지 없음, 작업 행 증가 1.

## 확인된 것 (계약 문서 10절의 가정 → 실측)

1. **재시도는 같은 메시지 ID로 온다.** -216 구현이 사용자 메시지를 다시 저장하지 않고 FastAPI에 같은 `message.id`를 보내므로, FastAPI `register_job`이 기존 행을 돌려준다(`existing=true`). 같은 말이 두 번 추출될 경로는 없다.
2. **답변이 이미 있으면 FastAPI를 부르지 않는다.** 1번 2차 응답 21ms, FastAPI 접근 로그 없음. 기억 쪽은 아무 일도 일어나지 않는다.
3. **실패한 턴의 작업 행은 `registered`로 남고, 재시도가 `queued`로 넘긴다.** 2-fail에서 commit된 행 282가 2-retry의 `mark_queued_later`로 `queued`가 됐다. 앱이 재시도하지 않으면 `recover_stale`(registered 600초)이 `queued`로 회수한다(전략 §5.4, 이번엔 안 기다림).
4. **잠금 중 다른 메시지는 Spring에서 끝난다.** 409는 사용자 메시지 저장 전에 나므로 메시지도 작업 행도 생기지 않는다.

양호 님에게 제안할 어긋남은 없다.

## 발견 사항 (수정 안 함, 전달용)

1. **2-fail의 2.5초는 가드레일 입력 검사 시간이다.** 답변 모델 호출은 1ms에 끊겼지만 그 앞의 입력 검사(GMS)가 먼저 돈다. 실패 경로에서도 GMS 1회는 쓴다.
2. **공용 테스트 계정의 대화방에 이력이 쌓인다.** 2-retry 답변이 "면접 날짜가 또 바뀌었구나"로 시작한 건 -241 재생(m101·m125)이 같은 방(conversation 2)에 남아 있어서다. -262처럼 답변 내용을 판정할 때는 새 계정이나 새 캐릭터 방을 써야 한다.
3. **`backend/api/.env`가 필요하다.** -266 멀티모듈 전환 뒤 Spring은 `backend/api/.env`를 읽는다. 예전 `backend/.env`는 읽지 않는다(README에 적혀 있음, 팀 공지용).
4. `./mvnw -pl api -am spring-boot:run`은 부모 모듈에서 run 플러그인이 돌아 `NoClassDefFoundError`로 실패했다. jar를 만들어 `api/`에서 `java -jar`로 띄우면 된다. 양호 님 README 보완 거리.

## 한계

- 각 경우 1회씩이다. 동작 사례지 통과율이 아니다.
- 3번의 0.5초 간격은 내 PC·GMS 상태 하나의 관측값이다. 답변이 0.5초 안에 끝나면(저장된 답변 재사용 등) 409가 아니라 200이 날 수 있는데, 그건 잠금의 정상 동작이다.
- 2-fail은 모델 타임아웃 하나만 흉내 냈다. 가드레일 실패·출력 차단(`BLOCKED`) 뒤 재시도는 안 봤다. 출력 차단은 코드상 `mark_queued_later`를 부르므로 재시도 시 `existing=true`·`queued` 그대로일 것으로 본다(미측정).
- Redis 잠금이 TTL로 먼저 풀린 뒤의 동시 저장(설계 문서의 "남은 틈", 500 응답)은 안 봤다.
- 워커 꺼짐이라 추출·저장은 범위 밖. 남은 행 281·282·283은 `queued`로 로컬 DB에 그대로 있다(-262에서 워커를 켜면 처리됨).

## 파일

- 실행 도구: `eval/retry_check.py`, 단위 테스트 `tests/test_eval_retry_check.py`
- 원본 결과: `eval/results/retry-check-2026-11-05.json` (git 제외, 로컬만). 타이밍 JSONL·서버 로그는 세션 임시 폴더에만 보관.
