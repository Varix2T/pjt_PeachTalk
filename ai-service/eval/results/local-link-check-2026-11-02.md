# -151 머지 전 로컬 실제 연결 확인 (S15P31C109-241, 2026-11-02)

Spring → FastAPI `POST /chat`(-151, 머지 전) → 기억 등록·조회 → 답변 → 작업 queued 전환까지, 내 PC에서 실제 경로로 5턴 돌린 기록. 담당: 윤성용.

## 조건

- 코드: dev(ccc10f8, -238 포함) + `origin/feat/S15P31C109-151-spring-chat-api`(8ca9138)를 로컬 브랜치에 합침. 충돌 0건. 코드 수정 없음, push 안 함.
- Spring: dev 코드 그대로, `AI_CLIENT=fastapi`, 읽기 타임아웃 30초. FastAPI: 위 합본, `MEMORY_TIMING_FILE` 켬, 워커 꺼짐(`MEMORY_WORKER_ENABLED=false`).
- 모델: 페르소나·가드레일·게이트 모두 `.env`의 GMS 설정 그대로. 임베딩은 설정은 있으나 기억 0건이라 지름길 경로로 돌아 호출되지 않음.
- 시나리오: DEV-02(`eval/scenarios/dev.yaml`), 캐릭터 c1=3(니아, 이력 없음), `--filler-cap 1`. 계획은 3턴이었으나 filler 묶음이 2개라 m101 → filler → m125 → filler → probe의 5턴이 나갔다. GMS 호출은 턴당 3회(페르소나 1 + 가드레일 입력·출력)로 약 15회.
- 테스트 계정 memberId=2. 자격 증명은 `.env`의 `REPLAY_*`(git 제외).

## 결과: 완료 기준 3개 모두 충족

| 턴 | ref | 사용자 메시지 ID | Spring 왕복 | 답변 저장(ID) | memory_jobs | registered→queued | register | context |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| 1 | m101 | 37 | 8,163ms | 38 | 181 queued | 6.0s 뒤 | 54ms | 4ms (shortcut, empty) |
| 2 | filler | 39 | 5,075ms | 40 | 182 queued | 3.7s 뒤 | 16ms | 3ms |
| 3 | m125 | 41 | 4,673ms | 42 | 183 queued | 3.3s 뒤 | 11ms | 1ms |
| 4 | filler | 43 | 6,220ms | 44 | 184 queued | 5.3s 뒤 | 7ms | 2ms |
| 5 | probe | 45 | 4,112ms | 46 | 185 queued | 3.1s 뒤 | 22ms | 2ms |

1. **Spring이 FastAPI 답변을 받아 저장**: 5/5 턴 `result=ANSWER`, HTTP 200, assistant 메시지 38·40·42·44·46이 `NORMAL`로 저장됨. 계약 불일치 없음.
2. **memory_jobs 행 생성과 queued 전환**: 5/5 행 `registered`로 생겨 응답 직후 `queued`로 바뀜(`mark_queued_later`). `attempts=0`, `request_id`는 비어 있음(-85 미정 항목 그대로). payload의 `recent`는 직전 4발화.
3. **타이밍 로그**: 턴마다 register·context 한 줄씩 10건. register 중앙값 16ms(최대 54ms, 첫 턴), context 중앙값 2ms. Spring 왕복 중 기억 구간 비율 0~1%.

집계(`eval/memory_timing_report.py`, 기록 10건):

| 단계 | 경로 | 건수 | 중앙값 | 관측 p95 | 관측 최댓값 | 실패 | 30s 초과 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| context | shortcut | 5 | 2ms | 4ms | 4ms | 0 | 0 |
| register | - | 5 | 16ms | 54ms | 54ms | 0 | 0 |

## 계약 비교 (코드 기준, 실행 전 확인)

- 요청: Spring `AiChatRequest`(userId, characterId, message{id, role, text, createdAt}, history, persona{name, profile, version})와 FastAPI `ChatRequest`(`extra="forbid"`)가 필드 이름·타입까지 일치. `createdAt`은 `OffsetDateTime` → 시간대 포함 ISO 문자열로 통과.
- 이력 상한: Spring `AI_HISTORY_LIMIT=40` = FastAPI `MAX_HISTORY_MESSAGES=40`.
- 응답: `result ANSWER|BLOCKED`, `answer{text, emotion}`, `blocked{stage, code, message}` 일치.
- 로컬 DB 캐릭터 3명 모두 `persona_profile` 비어 있지 않고 `persona_version=1`(FastAPI의 NonBlank·>0 검증 통과). 그룹 context + 캐릭터 프로필을 합쳐 보냄.
- 대화 시작 시 Spring이 넣는 캐릭터 첫인사(assistant, ID 36)가 history 맨 앞에 와도 FastAPI가 받음(완결 쌍 제약 없음).

## 발견 사항 (수정은 안 함, 전달용)

1. **시나리오 날짜와 실제 시계가 다르다.** 시나리오의 `at`(10월 12일)은 Spring이 쓰지 않고 메시지는 지금 시각(11월 2일)으로 저장된다. 그래서 1턴 답변이 "면접이 이미 지났네"가 됐다(10월 19일 < 오늘). -151 문제가 아니라 재생 방식의 한계. 실제 경로로 기억 판정(-83, 배치 B)을 할 때는 시나리오 날짜를 오늘 기준 상대 날짜로 바꾸거나, 프롬프트의 "지금" 기준을 맞춰야 한다.
2. **probe 정답은 기억이 아니라 이력에서 나왔다.** 5턴 "나 면접 언제 몇 시였지?"에 "21일 오후 2시!"로 맞게 답했지만, 기억은 0건이고 40발화 이력 안에 m101·m125가 그대로 있다. 이력이 상한을 넘기 전에는 기억 효과를 답변으로 가를 수 없다. 기억 판정은 filler 30턴(상한 밖)으로 돌려야 한다.
3. **워커가 꺼져 있으면 queued에서 멈춘다.** 예상대로이며, 재생 스크립트의 `done` 대기 20초는 전부 시간 초과. 워커 실행 형태는 -236.
4. **request_id는 비어 있다.** -85 질문 항목 그대로. 재시도 시 같은 메시지 ID면 `existing=true`로 한 행만 남는 건 -238 테스트에서 확인했고, 이번 5턴은 모두 새 행.

## 한계

- 5턴·기억 0건·지름길 경로만. 의미 검색(임베딩 왕복)·fallback·차단(BLOCKED) 경로는 이번에 안 돌았다.
- 워커 꺼짐이라 추출·저장·L1~L3 판정은 범위 밖(모두 False로 기록됨, 실패가 아니라 미실행).
- 왕복 4~8초는 내 PC·GMS 상태 하나의 관측값이다.

## 파일

- 재생 결과 JSON: `eval/results/replay-DEV-02-fastapi-2026-11-02.json` (git 제외, 로컬만)
- 타이밍 JSONL·집계: 세션 임시 폴더에만 보관. 집계 표는 위에 옮겨 적음.
