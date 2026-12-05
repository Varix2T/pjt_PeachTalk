# Spring 대화 API 연결 — S15P31C109-151

기준: dev `aec568c` (2026-10-30), S15P31C109-118의 camelCase 계약,
`backend/src/main/java/com/peachfive/peachtalk/chat/dto/AiChatRequest.java`·`AiChatResponse.java`,
[기억 Context 계약 v2.2](memory-context-contract.md) 및 [기억 전략 v1.3](memory-strategy.md).

업로드 준비 기준: 최신 dev `14856e4`. 아래 최초 구현·검토 이력은 당시 기록으로 보존한다.
이 브랜치는 FastAPI 대화 API·기억 연결·감정 응답만 포함하며 프론트·시네마 변경은 별도 작업이다.

## 연결 범위

`POST /chat`은 Spring이 보내는 숫자 ID·프로필·최근 메시지를 받는다.
로컬 CLI 스키마·문자열 캐릭터 코드·하드코딩된 세 캐릭터 프로필을 운영 ID에 매핑하지 않는다.
FastAPI는 public DB를 읽거나 채팅 메시지를 저장하지 않는다.

1. 입력 가드레일 통과 후 `jobs.register_job(session, worker.extraction_input_from_chat(body), request_id=None)`.
2. `get_context`에 동일 사용자·캐릭터 ID 및 현재 메시지 원문을 전달한다. 임베더는 기존 `get_embedder` 의존성이다.
3. Spring 프로필 + 공통 규칙 + 서비스 시간대의 현재 시각/요일 + 기억 + 최근 이력 + 현재 메시지로 모델을 호출한다.
4. 생성 답변의 대사·감정을 분리하고 표현을 정리한 최종 대사에 출력 가드레일을 적용한다. 대사 JSON 해석 실패·정리 후 빈 답변이면 해당 생성 요청의 사용자 입력·이력·기억을 유지해 다시 생성한다. 실패한 모델 답변은 요청에 추가하지 않는다. 출력 검사에서 차단되면 최초 사용자 입력·이력·기억·캐릭터 설정·시각·출력 형식을 유지하고 재작성 지침과 최신 검사 사유를 참고 데이터로 붙여 같은 질문에 다시 답한다. 차단된 답변은 재작성 요청에 추가하지 않는다. 검사 사유가 없으면 공통 재작성 지침을 사용한다. 원문 요청을 기준으로 매번 구성하므로 이전 재작성 지침·사유는 누적되지 않는다. 횟수 상한 없이 기존 전체 요청 시간 제한(기본 25초) 안에서 반복한다. 통신·공급자 응답 오류와 검사 오류는 오류 응답으로 종료한다.
5. 검사에 통과한 정상·대체 답변은 응답 뒤 `jobs.mark_queued_later(job.id)`를 실행한다. INPUT 차단에는 등록·조회·생성·큐 전환이 없다.

현재 모듈 설정에 따라 기존 Responses/Chat Completions/Anthropic 어댑터를 선택한다.
Persona `POST /chat`의 OpenAI 어댑터는 필수 문자열 text와 필수 emotion(허용된 다섯 값), 추가 필드 금지를 JSON Schema로 지정하고 strict=true로 요청한다. Chat Completions는 response_format.json_schema, Responses는 text.format을 사용한다. Anthropic 어댑터는 기존 출력 지침을 사용한다. 스키마는 채팅용 생성기에서 지정한다. 일반 생성기를 사용하는 CLI·기억·선제발화 호출에는 기본적으로 스키마를 지정하지 않는다.
GMS 경로·모델의 구조화 출력 옵션 지원은 별도 확인이 필요하다. 지원하지 않아 HTTP 오류를 반환하면 기존 Persona 오류 응답으로 처리한다. 모의 요청 검증은 옵션 전송을 확인하며 실제 공급자의 스키마 준수율은 측정하지 않는다.
`GMS_*`와 `GUARDRAIL_*`는 별도 설정이며 대화 모델을 바꿔도 검사 모델을 바꾸지 않는다.
프로필·기억·검사기·워커 구현을 복제하지 않고 공개 인터페이스만 호출한다.

## 요청 예시

아래를 `chat-request.json`으로 저장한다. 실제 요청에서는 Spring이 발급한 안정 ID와 프로필을 사용한다.

```json
{
  "userId": 1,
  "characterId": 1,
  "message": {"id": 200, "role": "user", "text": "면접은 다음 주로 미뤘어.", "createdAt": "2026-10-30T14:00:00+09:00"},
  "history": [],
  "persona": {"name": "테스트 캐릭터", "profile": "차분하고 구체적인 말투로 팬과 대화한다.", "version": 1}
}
```

```powershell
curl.exe -X POST http://127.0.0.1:8000/chat -H "Content-Type: application/json" --data-binary "@chat-request.json"
```

요청의 `history`는 필수이며 최대 40개, 현재 메시지를 제외한 오래된 순서다.
메시지 ID는 양의 BIGINT이며 bool/문자열은 받지 않는다. 시각은 시간대 포함 ISO 8601을 받는다.
현재 메시지는 user만 허용하고, 중복·ID 역순 이력은 422다.
Spring 조회와 동일하게 발화 순서는 ID로 판단한다. 시간대 포함 생성 시각은 보존하되 서버 시계 차이에 따른 역전을 거절 조건으로 쓰지 않는다.
OUTPUT 차단 후 연속 user 또는 홀수 개 이력은 허용한다. CLI의 완결 대화 쌍 규칙을 적용하지 않는다.
메시지 4,000자 상한은 기존 기억 추출 입력의 기술적 상한과 맞췄다. 플랜별 길이·사용량 정책은 Spring 담당이다.

## 응답·오류

정상 200: `{"result":"ANSWER","answer":{"text":"다음 주로 바뀌었구나.","emotion":"neutral"}}`

차단 200: `{"result":"BLOCKED","blocked":{"stage":"INPUT","code":"CONTENT_BLOCKED","message":"부적절한 표현 또는 요청을 감지했습니다."}}`

출력 차단된 대사는 반환하지 않고 같은 대화 문맥의 답변 재작성으로 이어간다. 전체 시간 제한 소진 시 PERSONA_TIMEOUT(504)을 반환한다.
현재 binary 가드레일은 세부 분류를 반환하지 않으므로 `SEXUAL_CONTENT` 등을 추측하지 않는다.
`CONTENT_BLOCKED`의 최종 명칭과 서버 간 인증은 118/85/48/49 담당 확인이 남았다.
usage는 선택 필드라 생략한다. emotion은 시네마용 5개 값으로 반환하며, 감정 미제공 모델 출력은 neutral로 처리한다.
백엔드 저장·앱 전달 및 값 정의는 [감정 연동 인수 문서](chat-emotion-handoff.md)를 참고한다. 백엔드는 수정하지 않았다.

| 상황 | HTTP | code |
| --- | --- | --- |
| 요청 계약 불일치 | 422 | VALIDATION_ERROR |
| 모델 미설정 | 503 | PERSONA_NOT_CONFIGURED |
| 모델 시간 초과 | 504 | PERSONA_TIMEOUT |
| 모델 HTTP/JSON/완료 상태/빈 답변 오류 | 502 | PERSONA_UPSTREAM_ERROR |
| 검사 미설정/실패 | 담당 모듈의 503/502/504 | GUARDRAIL_* 그대로 |
| 기억 작업 DB 등록 실패 | 503 | MEMORY_JOB_UNAVAILABLE |

오류는 기존 `{code, message}` 형식이다. 공급자 응답 본문·URL·키는 반환하지 않는다.
검사기 실패를 통과로 처리하거나 가짜 답변을 정상 반환하지 않는다.

## 기억의 의미와 실패 처리

프롬프트에 `status`, `truncated`, fact의 `kind/content/event_date/event_time/event_state/pending_review`를 넣는다.
추적 ID·버전·DB 오류 상세는 모델에 넣지 않는다.
서비스 시간대/요일을 전달하며 최근 대화의 정정을 기억보다 우선한다.

- empty: 이번 조회의 결과 없음. 과거에 말한 적 없다고 단정하지 않는다.
- unavailable: 조회 실패로 유무를 모름. 최근 대화로 답한다.
- pending_review: 사실을 확정하거나 농담의 전제로 쓰지 않는다.
- truncated: 빠진 기억이 있으므로 목록 부재를 과거 발언 부재로 해석하지 않는다.
- cancelled/done/scheduled를 구분하고, 지난 scheduled를 실제 완료로 단정하지 않는다.
- event_time이 없으면 날짜만 말한다. 시각을 임의로 채우지 않는다.

작업 등록 실패는 조회 unavailable과 다르다. 입력 유실을 숨기지 않도록 503을 반환한다.
등록 성공 뒤 조회만 unavailable이면 답변을 계속할 수 있다.
등록은 응답 전에 commit된다. 모델·출력 검사 오류로 HTTP 오류가 나면 BackgroundTasks는 실행되지 않지만
기존 워커의 registered timeout 회수가 처리한다. 재작성 답변이 출력 검사에 통과해 반환되는 경우 큐 전환을 예약한다.
응답 뒤 큐 전환 실패도 기존 워커가 registered 행을 회수한다.
같은 사용자·캐릭터·메시지 ID의 중복 등록 처리는 기존 jobs.register_job에 위임한다.

## 실행·검증

DB는 기존 개발 절차로 준비하고, 해당 개발 DB에서 한 번 실행한다.

```powershell
.venv/Scripts/python.exe -m alembic upgrade head
```

`0005_memory_jobs`가 필요하다. `.env`에 `MEMORY_WORKER_ENABLED=true`를 넣어 FastAPI와 함께 실행하거나,
별도 터미널에서 `.venv/Scripts/python.exe -m app.memory.jobs`를 실행한다.
큐 방식이 기본이며 run_after_reply로 조용히 전환하지 않는다.
게이트 모델은 기존 `.env.example`의 MEMORY_GATE_*를 따른다.

```powershell
.venv/Scripts/python.exe -m uvicorn main:app --host 127.0.0.1 --port 8000
```

자동 검증:

```powershell
.venv/Scripts/python.exe -m pytest tests/test_chat_api.py -q
```

API 테스트는 가짜 검사기·기억 호출과 httpx.MockTransport를 쓴다. 실제 모델 품질·기억 추출 성능·공격 방어 성공을 증명하지 않는다.
실제 DB 검증은 기존 기억 테스트와 마이그레이션이 된 테스트 DB에서 별도로 실행한다.
그 뒤 실제 Spring 호출 → 기억 작업 등록 → 응답 뒤 워커 반영 → 다음 턴 context 조회를 확인해야 한다.

2026-10-30 로컬 확인: 새 /chat 테스트 35개 통과. 전체 회귀 419 passed / 149 skipped.
전용 가상환경에 dev의 requirements-dev.txt를 설치해 실행했다. Docker 데몬이 꺼져 있어
실제 PostgreSQL 마이그레이션·저장·워커 및 실제 Spring/GMS를 묶은 통합 검증은 수행하지 않았다.
위 테스트 수를 실제 대화 평가 시나리오 수나 실서비스 통합 성공으로 해석하지 않는다.

## 남은 협의

- 서버 간 인증·네트워크 접근 제한: 85/백엔드·인프라 담당. 현재 /chat에 새 인증 방식을 임의로 추가하지 않았다. 외부 공개 전 합의가 필요하다.
- 세부 차단 코드: 가드레일 담당과 확정. 기존 Yes/No 계약을 확장하지 않았다.
- Spring의 안정 메시지 ID·순서, 동일 ID 재시도, 등록 DB 장애 때 재시도 정책: 85/119와 교차 검증.
- 기억 계약 7절은 위와 같이 프롬프트에 반영했지만 실제 대화에서의 준수율은 평가가 필요하다. 계약 자체를 확정·수정한 것은 아니다.

## 2026-10-30 계약 재검토

최신 원격 dev `aec568c` 및 사용자가 제공한 Notion 앱 메시지 전송 명세와 대조했다.
이름 누락과 생성 시각 정렬 과검증을 재현하고 수정했다. 이전 35개 검사와 전체 419개 결과는 위의 최초 구현 기록이다.
추가 대조·수정과 현재 검증 범위는 [chat-contract-review.md](chat-contract-review.md)에 기록했다.

이후 캐릭터 답변 감정과 시네마 표정 연결을 추가했다. 최신 검사 결과는 [chat-emotion-handoff.md](chat-emotion-handoff.md)에 별도로 남겼다.

## 선제발화 생성 정책 · 305번

팀 합의에 따라 FastAPI POST /proactive는 장기기억이나 대화 이력이 없어도 캐릭터에 맞는 일상 질문을 생성한다.
할 말이 없다는 이유로 SKIP을 반환하지 않는다. 모델이 SKIP을 생성하면 MESSAGE를 한 번 더 요청하고,
다시 SKIP이면 기존 502 PERSONA_UPSTREAM_ERROR 계약으로 처리한다.

기억이 처리 중이거나 조회할 수 없으면 기억과 이력을 비워 일상 대화를 만든다.
SCHEDULE의 대상 일정이 취소되었거나 확인되지 않으면 일정 언급 없이 일상 대화를 만든다.
사용자의 과거 사실과 근황은 추측하지 않는다. 출력 검사에서 차단되면 기존 BLOCKED 응답을 반환한다.
생성한 선제발화를 memory_jobs에 등록하지 않는다.

기존 기억 모듈 계약과 배치 문서에 남아 있는 SKIP 처리 설명은 이 생성 정책과 차이가 있다.
기억 모듈의 조회 결과 형식과 배치의 기존 SKIP 수신 호환성은 그대로 사용한다.


## 재생성 오류 로그

`app.persona.error_logging`의 `persona_chat_failure` 로그는 모델 호출(`model_generation`), 대사 해석(`parse_chat_answer`), 표현 정리(`clean_persona_text`), 전체 시간 제한(`chat_deadline`) 단계를 기록한다. `action=regenerate`는 현재 요청 문맥을 유지하며 다시 생성하는 처리다. `action=terminate`는 요청 종료이며, 생성 시도 번호는 `attempt`에 기록한다. 재생성 로그의 `error_code`는 해당 실패의 분류이며 최종 API 오류 반환을 의미하지 않는다. 모델 원문·헤더·URL·예외 메시지는 기록하지 않는다. 종료된 API 오류에는 공통 진단의 예외 연결 정보와 `X-AI-Error-ID`가 제공된다.
