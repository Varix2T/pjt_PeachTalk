# Spring 경유 대화 재생 첫 실행 (S15P31C109-237, 2026-11-02, fake 경로)

- 스크립트: `eval/replay_chat.py` (시나리오 yaml의 대화를 앱처럼 Spring `POST /chats/{characterId}/messages`로 보내고, 턴마다 메시지 ID·`ai.memory_jobs` 상태·활성 기억을 기록. 끝나면 `expected.memory_state`·`expected.context`를 facts 판정기로 자동 채점)
- 원본 기록: `replay-<시나리오>-<날짜>.json`. `.gitignore`(`eval/results/*.json`)로 저장소에는 올리지 않고 이 문서에 요약한다.
- 실행 조건: 로컬 Spring(`peachtalk.ai.client=fake`), 개발 DB 5433, `--filler-cap 2`(잡담 20~30턴을 2턴으로 줄임), `--job-timeout 10`.
- 돌린 시나리오 둘: **DEV-02**(101 등록 → 125 정정 → 회상 질문)와 **DEV-04**(101 등록 → 125 정정 → 130 취소 → 일정 질문). 티켓 완료 기준의 학습 예시 101→125→130은 DEV-04가 덮는다.
- **이 실행은 연동 증거가 아니다.** fake 클라이언트라 FastAPI가 불리지 않았고, 기억 작업이 등록될 수 없다. 티켓 완료 기준(fake 경로로 끝까지 돌아 기록 파일이 나온다)만 확인한 것이다. 실제 경로 실행은 -151 머지·Spring `fastapi` 전환 뒤 별도 티켓.

## 결과 1: DEV-02 (등록 → 정정 → 회상 질문)

| 턴 | 종류 | ref | Spring | 메시지 ID | 전송 지연 | 작업 상태 | 활성 기억 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| 1 | message | m101 | 200 | 2 | 88ms | not_registered | 0 |
| 2 | filler | | 200 | 4 | 37ms | not_registered | 0 |
| 3 | filler | | 200 | 6 | 32ms | not_registered | 0 |
| 4 | message | m125 | 200 | 8 | 76ms | not_registered | 0 |
| 5 | filler | | 200 | 10 | 38ms | not_registered | 0 |
| 6 | filler | | 200 | 12 | 102ms | not_registered | 0 |
| 7 | probe | | 200 | 14 | 55ms | not_registered | 0 |

- 전송 7/7 성공. ref → Spring 메시지 ID 연결 `m101→2`, `m125→8`.
- 작업 상태는 전부 `not_registered`(3초 안에 `memory_jobs` 행 없음). fake 경로의 기대 동작이며 실패로 치지 않는다.
- L1(memory_state) 실패, L2·L3(context) `empty`로 실패. 기억이 저장될 수 없는 경로라 기대된 결과. 판정기 자체는 단위 테스트(`tests/test_eval_replay_chat.py`, 14개)로 확인했다.
- probe 답변은 fake 클라이언트의 고정 문구(`[가짜 답변] ...`). 사람 채점 대상 아님.

## 결과 2: DEV-04 (등록 → 정정 → 취소 → 일정 질문)

| 턴 | 종류 | ref | Spring | 메시지 ID | 전송 지연 | 작업 상태 | 활성 기억 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| 1 | message | m101 | 200 | 16 | 42ms | not_registered | 0 |
| 2 | filler | | 200 | 18 | 44ms | not_registered | 0 |
| 3 | filler | | 200 | 20 | 36ms | not_registered | 0 |
| 4 | message | m125 | 200 | 22 | 116ms | not_registered | 0 |
| 5 | filler | | 200 | 24 | 122ms | not_registered | 0 |
| 6 | filler | | 200 | 26 | 46ms | not_registered | 0 |
| 7 | message | m130 | 200 | 28 | 33ms | not_registered | 0 |
| 8 | filler | | 200 | 30 | 29ms | not_registered | 0 |
| 9 | filler | | 200 | 32 | 32ms | not_registered | 0 |
| 10 | probe | | 200 | 34 | 65ms | not_registered | 0 |

- 전송 10/10 성공. ref 연결 `m101→16`, `m125→22`, `m130→28`. 같은 계정·캐릭터의 같은 대화방에 DEV-02 뒤로 이어 쌓였다(메시지 ID 16부터).
- 작업 상태 전부 `not_registered`, L1·L2·L3 실패. DEV-02와 같은 이유(fake 경로)로 기대된 결과.
- 실연동에서 볼 것: 턴 7 뒤 활성 기억에 면접이 `cancelled` 상태로 남고(`interview_cancelled`), `scheduled`는 없어야 하며(`interview_scheduled` not_active), 취향 2건(`spicy`·`rose`)은 그대로여야 한다.

## 실행 환경에서 발견한 것

| # | 발견 | 처리 |
| --- | --- | --- |
| 1 | `infra/compose.local.yaml`의 Redis가 호스트 포트를 열지 않아 Spring 회원가입이 503(`RedisConnectionFailureException`)으로 실패 | 임시 덮어쓰기 파일로 `127.0.0.1:6379`만 열어 진행. compose 파일은 인프라 담당이라 수정하지 않음. 인프라에 공개 여부 확인 요청 |
| 2 | PC에 PostgreSQL 17이 5432를 쓰고 있어 `backend/.env`의 `DB_PORT`를 5433으로 바꿔야 개발 DB에 붙는다 | `backend/.env`(gitignore)에만 반영. 로컬 실행 문서(`backend/docs/local-db-setup.md`)에는 5432 기본값만 있음 |
| 3 | 프로젝트가 Java 21·Maven(`mvnw`)이고 Gradle이 아님 | JDK 21 설치(`winget Microsoft.OpenJDK.21`). `mvnw.cmd`는 `JAVA_HOME`만 있으면 된다 |
| 4 | Git Bash(cp949)에서 한글 닉네임을 multipart JSON에 넣으면 400 `INVALID_REQUEST` | 가입 시 영문 닉네임 사용. 스크립트는 로그인만 하므로 영향 없음 |
| 5 | 회원가입은 multipart(`request` JSON 파트)이고 약관 2종(`TERMS_OF_SERVICE`·`PRIVACY_POLICY`) 동의가 필수 | 테스트 계정은 로컬 DB에만 있고 값은 `ai-service/.env`(gitignore)의 `REPLAY_EMAIL`·`REPLAY_PASSWORD`로만 넘긴다 |
| 6 | 같은 계정·캐릭터로 시나리오를 연달아 돌리면 한 대화방에 이어 쌓인다. 실연동에서는 앞 시나리오의 기억이 다음 시나리오 채점에 섞인다 | 실연동 티켓에서 시나리오마다 계정을 새로 만들거나, 시작 전 `ai` 스키마의 해당 사용자 기억을 지우는 옵션을 스크립트에 붙인다 |

## 단위 실험과 다른 점 (결과 파일 `limits`와 동일)

1. fake 클라이언트면 `memory_jobs` 행이 생기지 않아 작업 상태가 `not_registered`로 남는다.
2. yaml의 `at`(발화 시각)은 Spring이 받지 않는다. 메시지 시각은 서버 시간이고 상대 날짜 표현은 오늘 기준이다.
3. `default_reply` 고정 답변을 넣을 수 없다. 실제 경로에서는 AI가 답변을 만든다.

## 다음

- 실제 경로 확인(한 턴 → 학습 예시 5턴 → 앱 1건 추적)은 -151 머지와 Spring `fastapi` 전환 뒤 B 묶음 티켓으로.
- 지연 계측(-238)은 이 스크립트의 `spring.elapsed_ms`에 FastAPI 쪽 등록·조회 시간을 더해 기록한다.
