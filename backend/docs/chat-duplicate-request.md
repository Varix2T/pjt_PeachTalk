# 메시지 전송 중복 요청 차단 설계 (S15P31C109-119 설계. 구현은 215 잠금·216 재시도)

`POST /api/chats/{characterId}/messages`에서 두 가지를 막는다.

| 상황 | 예 | 막는 방법 |
| --- | --- | --- |
| A. 답변 생성 중 새 메시지 | AI가 답하는 동안 사용자가 다른 메시지를 또 보냄 | Redis 잠금 |
| B. 같은 메시지 재시도 | 네트워크가 끊겨 앱이 같은 `clientMessageId`로 다시 보냄 | `messages.client_message_id` 고유 제약 |

채팅 흐름 그림(`docs/architecture/chat-flow_latest.png`)의 3단계 "답변 생성 중인지 체크"가 A, 4단계 "사용자 메시지 저장" 직전 확인이 B다.

## 1. 답변 생성 중 잠금 (Redis)

| 항목 | 값 |
| --- | --- |
| 키 | `chat:lock:{conversationId}` |
| 값 | 요청의 `clientMessageId` |
| 만료(TTL) | FastAPI 호출 타임아웃 + 30초 (타임아웃 30초 기준 60초) |
| 잡기 | `SET 키 값 NX EX 60` (키가 없을 때만 저장) |
| 풀기 | 처리 끝(정상·차단·오류 모두)에 `finally`에서 삭제. 값이 내 `clientMessageId`일 때만 지운다 |

- 잡기에 실패하면 FastAPI를 부르지 않고 바로 `409 CHAT_REPLY_IN_PROGRESS`로 응답한다.
- 풀 때 값을 확인하는 이유: 내 요청이 TTL보다 오래 걸려 잠금이 먼저 만료되고 다른 요청이 새로 잡았을 때, 남의 잠금을 지우지 않기 위해서다.

**DB 상태 컬럼 대신 Redis를 쓰는 이유**

- 만료 시간이 있어 FastAPI가 응답하지 않거나 서버가 재시작돼도 잠금이 저절로 풀린다. DB 컬럼이면 남은 잠금을 지우는 정리 작업이 따로 필요하다.
- Redis는 이미 compose와 `application-local.properties`에 들어 있어 새로 붙일 것이 없다.
- Redis가 재시작돼 잠금이 사라져도 B의 고유 제약이 같은 메시지 이중 저장은 막는다.

## 2. 같은 메시지 재시도 (DB)

`messages` 테이블에 컬럼 하나와 고유 인덱스를 추가한다 (Flyway **V8 이상**. V6은 결제 테이블, V7은 메시지 감정이 이미 사용했다).

```sql
ALTER TABLE messages ADD COLUMN client_message_id VARCHAR(100);  -- 앱이 보낸 ID. USER 메시지만 채운다
CREATE UNIQUE INDEX ux_messages_conversation_client_message
    ON messages (conversation_id, client_message_id);
```

- ASSISTANT 메시지와 선제발화 메시지는 `NULL`이다. PostgreSQL 고유 인덱스는 `NULL`끼리 겹쳐도 허용한다.
- 대화방 단위로 고유하므로 다른 사용자가 같은 값을 보내도 충돌하지 않는다.

같은 `clientMessageId`로 다시 온 요청은 잠금을 잡은 뒤 아래처럼 처리한다.

| 저장된 상태 | 처리 |
| --- | --- |
| 사용자 메시지 없음 | 처음 온 요청과 같이 처리 |
| 사용자 메시지 + 바로 뒤 AI 답변 있음 | FastAPI를 다시 부르지 않고 저장된 두 메시지로 `200` 응답 |
| 사용자 메시지가 `BLOCKED` | 저장된 차단 결과로 응답 (다시 검사하지 않음) |
| 사용자 메시지만 있고 AI 답변 없음 (지난번 타임아웃) | 사용자 메시지는 다시 저장하지 않고 FastAPI만 다시 호출 |

앱 문서의 "타임아웃 뒤 서버에서 이미 처리가 끝났을 가능성"은 둘째 줄로 처리된다.

## 3. 앱에 돌려줄 응답

| 상황 | HTTP | `code` | `message` |
| --- | --- | --- | --- |
| 같은 대화에서 답변 생성 중 (다른 메시지든 같은 메시지 재시도든) | 409 | `CHAT_REPLY_IN_PROGRESS` | 이전 메시지에 답하는 중이에요. 잠시 후 다시 보내 주세요. |
| 재시도인데 이미 처리 끝남 | 200 | - | 처음 성공했을 때와 같은 본문 |

본문 형식은 팀 공통 `{"code", "message"}`를 따른다. `ErrorCode`에 `CHAT_REPLY_IN_PROGRESS` 하나를 추가한다.

## 4. 구현 시점

- 이 문서는 설계만 정한다. 메시지 전송 API(S15P31C109-127)는 완성됐고, 잠금(A)은 215번, 재시도(B)는 216번에서 구현한다.
  - 잠금(A)은 구현됨 (2026-11-03, 215): `chat/service/ChatReplyLock`이 잡기·풀기를 맡고, `ChatService.sendMessage`가 사용자 메시지 저장 전에 잡고 `finally`에서 푼다. TTL은 `peachtalk.ai.read-timeout` + 30초로 코드에서 계산하므로 설정을 바꾸면 따라간다.
  - 재시도(B)도 구현됨 (2026-11-03, 216): Flyway **V9**가 `client_message_id` 컬럼과 고유 인덱스를 만들고, `ChatService.reply`가 같은 `clientMessageId`를 찾으면 위 표대로 처리한다. "바로 뒤 AI 답변"은 사용자 메시지 다음 ID의 메시지가 ASSISTANT인지로 판단한다.
  - 남은 틈: Redis 잠금이 사라진 사이 같은 메시지가 동시에 저장을 시도하면 고유 인덱스가 막지만, 그 요청은 409가 아닌 500으로 응답한다. 실제로 겪으면 그때 409로 바꾼다.
- FastAPI 호출 타임아웃은 30초로 확정됐다 (`peachtalk.ai.read-timeout`). 바뀌면 위 TTL도 함께 맞춘다.
- 장기기억 쪽 영향: FastAPI는 `(userId, characterId, message.id)` 기준으로 기억 작업을 하나만 만든다. 재시도 때 사용자 메시지를 다시 저장하지 않고 **같은 메시지 ID로** FastAPI를 다시 불러야(위 표 넷째 줄) 같은 말이 두 번 추출되지 않는다. 답변이 시간 초과로 실패한 메시지도 FastAPI가 10분 뒤 기억에 반영하므로, 재시도가 새 ID를 쓰면 중복이 생긴다.
- 사용량 차감(구독 기능)이 붙으면 "재시도인데 이미 처리 끝남"에서는 다시 차감하지 않는다.
