# 캐릭터 이벤트 메시지 설계 (에픽 S15P31C109-417. 418 백엔드 구현, 419 관리자 웹·앱. 2026-11-16)

관리자가 캐릭터별로 등록한 이벤트 메시지(음원·뮤직비디오 발매 공지 등)를 정한 시각에 그 캐릭터와 대화하는 회원들의 대화방에 캐릭터 메시지로 넣고 푸시를 보낸다.
명세서 "추가 구현 기능"의 "음원·뮤직비디오 발매와 연계한 이벤트 메시지 및 콘텐츠 노출" 중 **메시지** 부분이다. 콘텐츠 노출(배너 등)은 이번 범위가 아니다.

저장·푸시 경로는 선제발화(`proactive-message.md` 4절·10절)를 그대로 따른다. 다른 점은 **문구를 AI가 만들지 않는다**는 것 하나다.

## 1. 결정 요약

| 항목 | 결정 | 이유 |
| --- | --- | --- |
| 문구 | 관리자가 쓴 본문을 그대로 보낸다. `{닉네임}`만 회원 닉네임으로 바꾼다 | 발매 공지는 날짜·제목이 정확해야 한다. 회원 수만큼 LLM을 부르지 않고, 가드레일 차단으로 일부만 못 받는 일이 없다. FastAPI 계약은 바꾸지 않는다 |
| 받는 사람 | 발송 시각에 그 캐릭터와 **대화방이 있는** 활성(`ACTIVE`) 회원 | 대화한 적 없는 캐릭터가 갑자기 말을 거는 어색함을 피한다. 대화방을 새로 만들지 않는다 |
| 선제발화 수신 끔(`proactive_enabled=false`) | 그래도 보낸다 | 이벤트는 공지라 선제발화 설정과 따로 본다 |
| 푸시 끔(`push_enabled=false`) | 메시지는 저장하고 푸시만 생략 | 선제발화와 같은 규칙 |
| 숨긴 캐릭터(404) | 등록·수정 거절. 등록 뒤 숨겼으면 발송 때 이벤트를 취소 | 숨긴 캐릭터는 새 메시지를 만들지 않는다 |
| 야간(23~08시) | 미루지 않고 관리자가 정한 시각에 보낸다 | 발매 시각(예: 18:00, 00:00)에 맞춰야 한다. 시각은 관리자 책임 |
| 링크 | 선택. `https://` 주소와 버튼 문구. 앱은 메시지 아래 버튼으로 연다 | MV·음원 링크용 |
| 선제발화와의 관계 | 하루 1건 제한에 세지 않는다. 보낼 때 그 대화방의 PLANNED **IDLE** 계획은 취소(SCHEDULE은 유지) | 이벤트 직후 IDLE 선제발화가 연달아 가지 않게. 다음 스캔이 이벤트 메시지 시각을 기준으로 다시 계획한다 |
| 장기기억 | 넣지 않는다 | 기억 추출은 `/chat` 사용자 메시지에서만 등록된다. 이벤트 메시지는 `messages`에 ASSISTANT로 남아 다음 `/chat`의 최근 이력에는 들어간다(캐릭터가 이어서 말할 수 있다) |

## 2. 흐름

```
관리자 웹: 캐릭터 수정 → "이벤트 메시지" 서랍 → 등록(제목·본문·링크·보낼 시각)
   ↓ 메인 API  public.character_events  (SCHEDULED)
배치 서버 (매분, 선제발화 발송 폴링과 같은 방식)
 ├ 1. 시각 된 SCHEDULED 이벤트가 있나? (exists 1행) ─ 없으면 끝
 ├ 2. 펼치기: 이벤트를 SENDING으로 바꾸며 대상 회원을 deliveries에 PENDING으로 한 번에 INSERT
 │          (캐릭터가 숨겨졌으면 이벤트 CANCELED, 대상 0명이면 바로 DONE)
 ├ 3. PENDING 1건씩: chat:lock:{conversationId}를 값 event:{deliveryId}로 잡음
 │      ├ 못 잡음(사용자 대화 중) → PENDING 그대로, attempts+1 → 다음 분에 다시
 │      └ 잡음 → 닉네임 치환 → ASSISTANT 메시지 INSERT(character_event_id 연결)
 │               → delivery SENT·message_id 기록 → 그 대화방 PLANNED IDLE 계획 CANCELED
 │               → 커밋 뒤 잠금 해제·FCM 푸시
 └ 4. 그 이벤트에 PENDING이 없으면 DONE
앱: 대화 목록에 안 읽은 메시지, 푸시 탭 → 대화방 (기존 동작). 링크가 있으면 버튼
```

- 대상은 **펼치는 순간의 스냅숏**이다. 그 뒤에 대화방을 만든 회원은 받지 않는다.
- 잠금 재시도는 `attempts`가 상한(설정값, 기본 10 = 약 10분)을 넘으면 FAILED. 잠금 TTL이 60초라 정상이면 몇 분 안에 잡힌다.
- 배치가 중간에 죽어도 다시 뜨면 SENDING 이벤트의 남은 PENDING부터 이어서 보낸다. 같은 회원에게 두 번 가지 않는 것은 `UNIQUE(event_id, member_id)`와 delivery 상태 전이(PENDING → SENT를 메시지 INSERT와 한 트랜잭션)로 보장한다.
- 메인 API는 잠금 값이 `event:`로 시작하면 사용자 메시지를 선제발화와 같은 409 `CHAT_PROACTIVE_IN_PROGRESS`로 거절한다(앱은 이미 이 코드에 자동 재전송이 있어 앱 수정이 없다). 배치의 `BatchReplyLock`도 `event:`를 배치 잠금으로 본다.
- 펼친 뒤 보내기 전에 회원이 탈퇴·이용 제한되었거나 캐릭터가 숨겨졌으면 그 건은 보내지 않고 FAILED로 둔다.
- 같은 실행 안에서 잠금을 못 잡은 건을 다시 집지 않도록, 잡은 이번 실행에서 마지막으로 본 발송 ID를 스텝 실행 정보(`lastDeliveryId`)에 두고 그 뒤의 PENDING만 집는다.
- 구현: batch `event` 패키지(`CharacterEventSendScheduler` → `characterEventSendJob` → `eventSendStep` Tasklet → `CharacterEventSendService`). 엔티티·저장소는 common `event` 패키지.

## 3. 테이블 (V24, `public`)

`character_events`

| 컬럼 | 설명 |
| --- | --- |
| id | PK |
| character_id | FK characters |
| title | 관리용 제목(앱에 보이지 않음), ≤100자 |
| body | 보낼 본문, ≤1000자. `{닉네임}` 치환 |
| link_url, link_label | 선택. 둘 다 있거나 둘 다 NULL(CHECK). url은 `https://`로 시작, label ≤20자 |
| send_at | 보낼 시각(TIMESTAMPTZ). 관리자 웹은 한국 시간으로 입력 |
| status | SCHEDULED · SENDING · DONE · CANCELED |
| created_at, updated_at | |

인덱스: 발송 폴링용 `(status, send_at)`.

`character_event_deliveries`

| 컬럼 | 설명 |
| --- | --- |
| id | PK |
| event_id | FK character_events |
| member_id, conversation_id | 펼칠 때 정한 대상 |
| status | PENDING · SENT · FAILED |
| attempts | 잠금 실패 횟수 |
| message_id | SENT일 때 저장한 메시지 (FK messages, `(status = 'SENT') = (message_id IS NOT NULL)` CHECK) |
| created_at, sent_at | |

제약: `UNIQUE (event_id, member_id)`. 처리용 `(event_id, status)` 인덱스.

`messages`: `character_event_id BIGINT NULL` 칸 추가(FK character_events). 앱·관리자 대화 조회가 메시지마다 링크·이벤트 표시를 붙이려면 메시지에서 이벤트로 바로 가는 칸이 있는 게 가장 단순하다(deliveries를 메시지마다 조인하지 않는다).

> 서버 배포 게이트(400): 이번 V24는 테이블 생성과 FK가 있어 "단일 nullable 컬럼 추가" 자동 범위를 넘는다. 배포 전에 인프라(김채원) 승인이 필요하다.

엔티티 `CharacterEvent`·`CharacterEventDelivery`는 api(관리자 API)와 batch(발송)가 같이 쓰므로 `ProactivePlan`처럼 common에 둔다.

## 4. 관리자 API (`/api/admin/**`, 329 권한 그대로)

| API | 설명 |
| --- | --- |
| `GET /api/admin/characters/{id}/events` | 캐릭터의 이벤트 목록(보낼 시각 최신순). 이벤트마다 상태와 발송 결과 `{ total, sent, pending, failed }` |
| `POST /api/admin/characters/{id}/events` | 등록 `{ title, body, linkUrl?, linkLabel?, sendAt }`. `sendAt`은 지금 이후. 숨긴 캐릭터면 409 |
| `PATCH /api/admin/events/{id}` | 보낸 값만 수정. SCHEDULED일 때만(아니면 409) |
| `POST /api/admin/events/{id}/cancel` | SCHEDULED → CANCELED. 보내기 시작한 뒤에는 멈출 수 없다(409) |

삭제 API는 두지 않는다(보낸 메시지가 이벤트를 참조한다). 오류 코드 이름은 구현 때 정한다.

## 5. 앱

- 메시지 응답(이력·검색·context·대화 목록·대화방 열기)에 `event: { link: { url, label } | null } | null`을 추가한다. 이벤트 공지면 `event`가 있고(링크가 없으면 `link: null`), 일반 메시지는 `event: null`.
- 공지와 캐릭터 대화를 구분해 보여 준다 (2026-11-17 결정): `event`가 있으면 `MessageBubble`이 말풍선 위에 공지 표시를 붙이고, 음성 듣기 버튼을 숨긴다. `link`가 있으면 말풍선 아래에 버튼을 그리고 `Linking.openURL`로 연다.
- 서버도 공지 메시지의 음성 요청을 400 `VOICE_NOT_SUPPORTED`로 거절한다(플랜·한도 확인 전, 차감 없음).
- 대화 목록 미리보기·안 읽은 수·푸시 이동은 기존 동작 그대로(바꿀 것 없음).

## 6. 함께 고칠 곳 (구현 단계에서)

- 관리자 대화 조회(341): 이벤트 메시지 표시(선제발화 표시와 나란히).
- 대시보드(343): 이번 범위에서는 넣지 않는다.
- 아키텍처 문서: 흐름·테이블 주체 표·배치 역할에 이벤트 메시지 추가(v19, 승인 뒤).
- `docs/api/API_CONTRACT.md`(앱)·Notion API 명세서: 메시지 `event`, 공지 음성 요청 400, 관리자 API.

## 7. 만들지 않는 것

- AI가 캐릭터 말투로 문구 생성(필요해지면 `/proactive`에 `trigger: EVENT` 추가를 AI 담당과 합의)
- 콘텐츠 노출(배너·MV 카드), 이미지 첨부
- 대화방이 없는 회원에게 대화방을 만들어 보내기, 회원 조건(플랜 등)으로 대상 고르기
- 보내는 도중 멈추기, 보낸 메시지 회수·수정
