# 대화 API 계약 대조 — S15P31C109-151

## 2026-11-03 후속 수정: 전체 시간 제한·emotion 포장 노출

이 절은 아래 최초 대조 기록의 타임아웃·프론트 미포함 설명보다 우선하는 현재 변경 사항이다.

- `POST /chat`의 입력 검사 → 기억 작업 등록·조회 → 생성 → 출력 검사를 하나의 `CHAT_TIMEOUT_SECONDS` 예산으로 제한한다. 기본·최대 25초이며 Spring의 30초 설정은 변경하지 않는다. `GMS_TIMEOUT_SECONDS`는 별도의 모델 HTTP 구간 제한이다.
- 전체 예산 초과 시 진행 중인 비동기 모델 HTTP 요청을 취소하고 HTTP 504 `PERSONA_TIMEOUT`을 반환한다. 이후 생성·검사·정상 답변 반환을 계속하지 않는다. Spring은 기존 244번 처리로 이를 `AI_TIMEOUT` 504로 전달한다.
- 동기 가드레일·DB 호출 자체를 Python에서 강제 종료하지는 않는다. 작업 스레드가 끝날 때까지 세션 생성·사용·종료를 그 스레드가 소유하므로 HTTP 종료와 DB 세션 close가 경쟁하지 않는다. 타임아웃 때 이미 등록된 기억 작업은 기존 registered stale 회수 정책을 따른다. 기억·가드레일 모듈 구현은 변경하지 않는다.
- 모델이 `대사 + 같은 대사의 JSON`을 출력한 경우 실제 대사를 분리한 뒤 기존 출력 검사를 수행한다. 서로 다른 대사·깨진 포장·중첩 포장은 502로 처리한다. `ANSWER`/`BLOCKED` 계약과 표정용 emotion은 유지한다.
- 앱 메시지 수신부도 기존 DB에 저장된 JSON 포장을 표시용 대사에서 분리한다. 사용자 메시지는 정리 대상이 아니며 서버 emotion 필드를 그대로 유지한다. DB 내용은 변경하지 않는다.
- 이번 후속 수정에는 FastAPI와 앱 수신부·관련 테스트만 포함한다. Spring·DB·캐릭터 말투·선제 발화·TTS는 포함하지 않는다. 실제 앱 배포 및 서버 왕복 지연은 별도 확인 대상이다.
- 검증: AI 전체 회귀 694 passed / 152 skipped, 그중 대화 API 89 passed. 앱 테스트 43 passed 및 TypeScript 검사 통과. 모의 HTTP·단축된 시간 예산으로 계약과 취소를 검증했으며 운영 DB·실제 앱 왕복 및 모델 품질 검증은 아니다.

작성일: 2026-10-30. 최신 원격 dev `aec568c` + 별도 chat-151 폴더의 미커밋 구현 기준.

업로드 준비는 최신 dev `14856e4`에서 수행했다. 아래는 최초 대조 기록이며, 이 브랜치에는 AI API만 포함한다.

## 확인한 자료

- 사용자 제공 [Notion 앱 메시지 전송 명세](https://app.notion.com/p/API-3ffd74333aee807abd62dca090c0c87b?p=138d74333aee82a0aa018175e71b2fe3&pm=s). 붙여 준 본문을 검토했으며 Notion 페이지 전체를 직접 조회한 것은 아니다.
- Jira [118](https://ssafy.atlassian.net/browse/S15P31C109-118), [151](https://ssafy.atlassian.net/browse/S15P31C109-151). 151은 조회 시 해야 할 일이다. 상태를 변경하지 않았다.
- 과거 커밋 `625ccb5`의 `docs/api/spring-fastapi-chat-contract.md`. 현재 dev에는 이 문서가 없으며 과거 계약 정리본으로만 참고했다.
- Spring: `SendMessageRequest`, `SendMessageResponse`, `ChatMessageResponse`, `AiChatRequest`, `AiChatResponse`, `ChatController`, `ChatService`, `FastApiAiClient`, `ConversationService`, `MessageRepository`, `application.properties`.
- 기억: [Context 계약 v2.2](memory-context-contract.md), `worker.extraction_input_from_chat`, `jobs.register_job`, `jobs.mark_queued_later`.
- 프론트: `frontend/docs/api/`, `frontend/src/services/chatService.ts`, `apiConfig.ts`. 현재 dev 스냅샷의 서비스는 mock 구현이며 실제 앱 통합을 검증한 것은 아니다.

## API 두 경계의 매핑

앱 → Spring은 `POST /api/chats/{characterId}/messages`, Spring → FastAPI는 `POST /chat`이다.
앱 요청을 그대로 /chat에 보내면 안 된다. Spring이 로그인 사용자·DB 캐릭터·저장 메시지·최근 이력·DB 프로필을 채운다.

| 항목 | 앱 ↔ Spring 명세 | Spring ↔ FastAPI 구현 | 판단 |
| --- | --- | --- | --- |
| 사용자 식별 | 로그인 토큰 | Spring이 userId 숫자로 전달 | 일치. FastAPI가 앱 토큰을 대신 검증하는 계약이 아님 |
| 캐릭터 | 경로 characterId, 앱 응답은 문자열 | characterId 양의 BIGINT 숫자 | 의도된 경계 변환 |
| 메시지 ID | 앱 응답 id는 문자열 | 저장한 message.id 숫자 | 기억 근거 ID와 동일 |
| 임시 말풍선 ID | clientMessageId 요청·응답 그대로 | /chat에는 없음 | Spring 담당. 임시 ID를 기억 근거 ID로 쓰지 않음 |
| 발화자 | sender=user/ai | role=user/assistant | Spring DTO 변환과 일치 |
| 본문 | text 최대 500자·비공백 | message.text, 기술 상한 4,000자 | 앱 정책은 Spring. 이력의 AI 답변에도 쓰는 내부 스키마를 500자로 낮추지 않음 |
| 생성 시각 | 앱 명세는 UTC Z | OffsetDateTime → 시간대 포함 ISO 8601 | FastAPI는 Z·+09:00 모두 수용. Java 소수점 9자리도 수용하되 Python 정밀도는 마이크로초 |
| 이력 | Spring이 최근 20턴 조회 | 40개 이하·ID 오름차순, 현재 메시지 제외 | 일치. 최초 인사 assistant 단독·OUTPUT 차단 후 연속 user도 허용 |
| 페르소나 | 앱이 전송하지 않음 | Spring의 그룹 context + persona_profile, name/version | 설정 ID·코드를 하드코딩하지 않음. 이름을 프롬프트에도 전달하도록 보완 |
| 정상 답변 | userMessage·aiMessage·clientMessageId | ANSWER + answer.text | Spring이 저장하고 앱 응답으로 변환 |
| 음성·상태 | sent / none | emotion·usage 생략 | TTS 미연결 범위와 일치 |
| 입력 차단 | 400 MESSAGE_BLOCKED, 사용자 메시지 차단 저장 | 200 BLOCKED / INPUT | Spring이 상태 변경·400 변환. 기억 등록 안 함 |
| 출력 차단 | 502 AI_REPLY_BLOCKED, 사용자 메시지 정상 유지 | 200 BLOCKED / OUTPUT | Spring 변환과 일치. 기억 등록·큐 전환 유지 |
| 입력 오류 | Spring 400 VALIDATION_FAILED | 내부 계약 오류 422 VALIDATION_ERROR | 서로 다른 경계의 오류. 동일 코드로 바꾸지 않음 |

## 재현 후 보완한 문제

1. **캐릭터 이름 누락:** name이 profile에 없으면 모델에 이름이 전달되지 않았다. 이름과 전체 프로필을 각각 전달하도록 수정했다. 숫자 ID로 CLI 캐릭터를 매핑하지 않는다.
2. **생성 시각 과검증:** Spring은 `id < 현재ID`를 ID 내림차순으로 조회한 후 뒤집는다. 기존 FastAPI는 createdAt 순서까지 검사해 시계 역전이나 현재 시각보다 수 마이크로초 뒤인 과거 ID를 422로 거절했다. ID 순서·중복 검사는 유지하고 시간대 포함 시각 형식만 검증하도록 맞췄다.

회귀 사례에서 수정 전 3개 실패를 확인했고 수정 후 통과했다. 가드레일·기억·백엔드·프론트 구현은 변경하지 않았다.

## 기억 연동 대조

| 시점·데이터 | 현재 구현 |
| --- | --- |
| 입력 검사 직후 | 공개 worker 매핑 함수로 추출 입력 생성 후 register_job, request_id=None |
| 모델 호출 전 | 같은 userId·characterId와 현재 message.text 원문으로 get_context |
| 프롬프트 | status·truncated·kind/content/event_date/event_time/event_state/pending_review 및 서비스 시간대·현재 시각·요일 |
| 최신 정정 | 현재 메시지·최근 대화 우선, 비동기 워커 반영 지연 고려 |
| 빈 결과·장애 | empty는 발언 부재가 아님, unavailable은 유무 불명. DB 상세를 모델에 넣지 않음 |
| 일정 | cancelled/done/scheduled 구분, 시각 없는 일정은 날짜만 |
| 응답 | 정상·OUTPUT 차단 모두 mark_queued_later 등록. INPUT 차단은 미등록 |
| 생성·검사 오류 | 응답 후 BackgroundTasks가 실행되지 않는 오류 경로는 registered timeout 회수에 의존. 즉시 큐 전환이 아님 |

## 통합 전에 담당자와 확인할 항목

- **타임아웃 예산:** Spring read-timeout=30s. AI는 입력 검사(기본 15s) → 기억 처리 → 생성(기본 25s) → 출력 검사(기본 15s) 순서다. 설정별 제한이므로 단순 합이 실제 최악 시간을 보장하지 않으며, 충분히 느린 정상 처리도 30초를 넘길 수 있다. 어느 한쪽 값을 임의 변경하지 않았다. 전체 요청 예산과 Spring 대기·119 잠금 TTL을 함께 합의해야 한다.
- **HTTP 504 변환:** FastAPI가 PERSONA_TIMEOUT/GUARDRAIL_TIMEOUT 504를 빨리 반환해도 Spring은 현재 HTTP 상태 오류를 AI_SERVICE_ERROR 502로 바꾼다. Spring 소켓 시간 초과일 때만 AI_TIMEOUT 504다. 프론트에 같은 시간 초과로 보여야 하는지는 백엔드와 합의가 필요하다.
- **재시도 중복:** 제공 명세와 dev 코드 모두 119의 중복 방지 미구현 상태다. 같은 clientMessageId 재시도에도 새 사용자 메시지 ID가 발급된다. 기억 작업은 같은 저장 message.id에 대해서만 멱등적이므로 앱 재시도의 중복을 FastAPI가 해결했다고 말할 수 없다.
- **앱 시각 UTC 표기:** ChatMessageResponse는 엔티티의 OffsetDateTime을 그대로 반환한다. 이 코드만으로 항상 Z를 보장하지 않는다. 배포 JVM·직렬화 설정과 실제 JSON을 백엔드에서 확인한다. FastAPI 내부 계약은 모든 유효 offset을 수용한다.
- **운영 프로필:** V5 시드에는 당시 말투 규칙이 포함되어 있다. 이후 CLI prompt.py 수정이 DB에 자동 전파되지 않는다. 운영 persona_profile/version의 관리·갱신은 백엔드와 확인한다.
- **입력·출력 검사 연결:** 검사 정책 자체는 담당자 범위다. 151은 현재 공개 인터페이스를 호출하며 최종 차단 코드 CONTENT_BLOCKED·서버 간 인증은 기존 협의 대상이다.
- **실제 앱:** 이 dev 스냅샷은 mock 서비스이며 API_CONFIG timeoutMs=8000이다. 실제 서비스로 바꿀 때 30초 초과 앱 타임아웃과 숫자 캐릭터 ID 매핑을 40번에서 확인한다. mock 화면 성공을 전체 연결 성공으로 해석하지 않는다.

## 검증의 범위

- 최초 기존 /chat 35개 통과를 재확인했다.
- 이름·ID/시간·BIGINT·잘못된 필드·기존 두 공급자 추가 경로를 보완한 /chat 52개 통과, 전체 436 passed / 149 skipped를 확인했다.
- 사용자가 제공한 앱 명세의 요청이 내부 /chat 계약이 아님과 Spring 최초 assistant 인사 이력을 추가 회귀 사례로 검증했다. 최종 /chat 사례는 54개이며, 이를 포함한 전체 결과는 **438 passed / 149 skipped (11.24초)**다. 테스트 수를 서로 합산하지 않는다.
- API 검사에는 가짜 검사·기억·모델 HTTP 응답을 사용한다. Spring JVM HTTP 직렬화·실제 GMS·DB·워커·실기기 전체 연결 검증은 아니다.
- Docker Linux 엔진 파이프가 없어 로컬 Docker 데몬이 실행되지 않은 상태를 확인했다. 실제 PostgreSQL 마이그레이션·워커 실행은 수행하지 않았다. DB가 필요한 검사는 skipped이며 통과로 바꾸지 않았다.
- 커밋·push·브랜치 이동·Jira 변경은 하지 않았다.

후속 로컬 작업에서 앱 캐릭터 DTO·ID/code 그림 매핑·실제 채팅 분기·메시지 ID 교체를 보완했다.
이 프론트 작업은 본 151번 API 브랜치에 포함하지 않았다. 위 mock 서비스 설명은 최초 대조 시점 기록이다.
