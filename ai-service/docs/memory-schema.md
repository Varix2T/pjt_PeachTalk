# 장기기억 데이터 구조 설계

- 관련 Jira: [S15P31C109-31](https://ssafy.atlassian.net/browse/S15P31C109-31) (이 문서), [S15P31C109-144](https://ssafy.atlassian.net/browse/S15P31C109-144) (전략 문서에 맞춘 갱신)
- 담당: 윤성용
- 상태: v3 (2026-10-28). **설계 기준은 `memory-strategy.md`(v1.1)이며, 이 문서와 어긋나면 그쪽을 따른다.** "미확정" 항목은 담당자 확인 후 갱신한다.
- 마이그레이션: `alembic/versions/0003_memory_version_state_and_event_date.py`(-145)가 이 문서의 2·4절 구조를 만든다. 0002는 팀원 로컬에 이미 적용됐을 수 있어 **고치지 않고** 0003으로 바꿨다. 임베딩 열은 `0004_memory_embedding_columns.py`(-82), 작업 테이블은 작업·워커 티켓(신규 예정)에서 만든다.
- 코드: `app/memory/models.py`(테이블), `schemas.py`(입출력), `service.py`(저장·조회). -146에서 이 문서의 열 이름에 맞췄다. 정정·취소·완료는 -78, 삭제는 -147, 조회 깔때기는 -80에서 구현한다.
- 연습: `docs/memory_walkthrough.sql` (면접 예시를 SQL로 재현. v2 열 이름 기준이라 갱신 전)

## 1. 개념

| 용어 | 뜻 | 예 |
| --- | --- | --- |
| 사건(event) | 기억의 대상이 되는 하나의 일·사실. 확정 식별자는 `memory_events.id` | 피치회사 면접, 매운 음식 취향 |
| 버전(version) | 그 사건에 대해 사용자가 말한 내용의 n번째 상태 | 19일 → 21일 → 취소 |
| 근거 메시지 | 그 버전을 만든 사용자 메시지 | 메시지 101, 125 |
| event_key | 후보 사건을 찾기 위한 힌트 문자열. **사건을 확정하는 근거가 아니다** | `interview:피치회사` |
| 작업(job) | 응답 뒤 워커가 처리할 "아직 추출하지 않은 메시지 1개" | 메시지 125 추출 작업 |

저장 단위는 대화 원문이 아니라 **사실**이다. 요약 층은 두지 않는다(요약은 손실 압축이라 한 번 빠진 사실은 다음 요약에서 영영 사라진다. 사실은 독립 행이라 하나가 틀려도 나머지는 멀쩡하다).

기억이 바뀌면 **행을 고치지 않고 새 버전을 추가**한다. 이전 버전은 남겨 둔다. 이유:

- 선제발화가 옛 버전으로 예약돼 있으면, 옛 버전이 `superseded`가 된 것을 보고 취소할 수 있다.
- 늦게 끝난 옛 추출 작업이 새 값을 덮어쓰는 것을 메시지 순서 비교로 막을 수 있다.
- "원래 19일 아니었어?" 같은 질문에 답할 수 있다.
- 취소·완료도 **상태가 바뀐 새 버전**이다. 취소돼도 최신 버전(`current`)이 남아 "취소했었나?"에 답할 수 있다.

### 종류(kind)

| kind | 뜻 | 예 |
| --- | --- | --- |
| `schedule` | 날짜가 있는 일정. `event_date`·`event_state`를 쓴다 | 피치회사 면접 |
| `preference` | 취향·제약. 제약과 예외는 **한 사건**에 담는다 | 매운 음식은 못 먹지만 순한 로제 떡볶이는 좋아함 |
| `fact` | 사용자에 대한 사실 | 판교 근무 |
| `episode` | 사연. 회상해야 하는 맥락. 사용자가 확정한 사연만 저장(범위는 팀 확인) | 캐릭터를 "전자레인지"라고 부르게 된 이야기 |

## 2. 테이블

셋 다 `ai` 스키마에 둔다. `public` 스키마(사용자·메시지 등)는 Spring 쪽이 관리하고 **FastAPI는 읽지 않는다**(아키텍처 v3). 워커가 쓸 원문은 작업 등록 때 `memory_jobs.payload`에 복사해 둔다.

### ai.memory_events — 사건 1개 = 행 1개

| 열 | 타입 | 뜻 |
| --- | --- | --- |
| id | BIGINT PK | 사건 번호. **사건의 확정 식별자** |
| user_id | BIGINT | 누구의 기억인가 (public 사용자 ID) |
| character_id | BIGINT | 어느 캐릭터와의 대화에서 나왔나 (public 캐릭터 ID) |
| kind | TEXT | `schedule` / `preference` / `fact` / `episode` |
| event_key | TEXT | 후보 검색용 힌트. 유일하지 않다 |
| deleted_at | TIMESTAMPTZ, NULL 가능 | 사용자가 잊어 달라고 한 시각. 값이 있으면 삭제된 사건. 행은 **뼈대**로 남긴다(3.3절) |
| pending_review | BOOLEAN | 이 사건을 대상으로 한 정정·취소·삭제 후보가 **보류 중**이면 true. 조회 때 "확인 중"으로 전달 |
| last_source_message_id | BIGINT | 이 사건에 마지막으로 반영한 메시지. 정정·취소·완료·삭제 모두 갱신 |
| created_at | TIMESTAMPTZ | 생성 시각 |

### ai.memory_versions — 사건의 변화 1번 = 행 1개

| 열 | 타입 | 뜻 |
| --- | --- | --- |
| id | BIGINT PK | 버전 행 번호 |
| event_id | BIGINT FK → memory_events.id | 어느 사건의 버전인가. 사건이 지워지면 함께 지워짐(CASCADE) |
| version | INTEGER | 같은 사건 안에서 1, 2, 3 … |
| content | TEXT | 자연어 사실. 3인칭 한 문장, **지금 상태만**(이력 문장 금지). 답변 생성에 그대로 쓴다. 삭제되면 비운다 |
| event_date | DATE, NULL 가능 | 일정의 날짜. `schedule`이면 필수, 그 외 NULL |
| event_time | TIME, NULL 가능 | 일정의 시각. 사용자가 시각을 말했을 때만. **날짜만 아는 일정은 NULL** |
| version_status | TEXT | `current` / `superseded`. "이 사건의 최신 기록인가" |
| event_state | TEXT, NULL 가능 | `scheduled` / `cancelled` / `done`. "그 일이 어떻게 됐나". **`schedule`에만 값이 있고 그 외 NULL** |
| source_message_id | BIGINT | 근거가 된 사용자 메시지 ID (public 메시지 ID). 항상 **사용자** 메시지 |
| evidence | JSONB, NULL 가능 | content의 각 부분을 뒷받침하는 발화 목록. 항목은 `{"role": "user" \| "assistant", "quote": "인용"}`. 원문을 다시 못 읽으니 유일한 근거. 사연은 캐릭터 발화도 들어간다. 삭제되면 비운다(NULL). TEXT 대신 JSONB로 둔 이유: 역할별로 꺼내 쓰기 쉽고 다시 쪼갤 필요가 없다 |
| embedding | vector(1536), NULL 가능 | content 임베딩(GMS `text-embedding-3-small`, 코사인 거리로 비교). 의미 검색용. 못 만들었으면 NULL로 두고 검색에서 건너뛴다. 삭제되면 비운다 |
| embedding_model | TEXT, NULL 가능 | 임베딩을 만든 모델 이름. 모델을 바꾸면 옛 값을 구분하기 위해. `embedding`과 함께 있거나 함께 빈다(CHECK) |
| created_at | TIMESTAMPTZ | 생성 시각 |

`event_date`·`event_time`은 **시간대 없는 DATE·TIME**이고, 서비스 시간대(설정 `APP_TIMEZONE`, 기본 `Asia/Seoul`)의 **벽시계 값**이다. 시간대 변환 없이 그대로 저장하고 그대로 내보낸다. (v2의 `event_at` TIMESTAMPTZ와 "+09:00 표기" 결정을 대체한다. 이유: 날짜만 아는 일정을 임의 시각이나 별도 정밀도 열 없이 `event_time=NULL`로 표현할 수 있고, "시간은 그대로" 승계가 열 하나 복사로 끝난다. 비교한 대안 `event_at`+`time_precision`은 두 열이 어긋날 수 있다.)

### ai.memory_jobs — 처리할 작업 1개 = 행 1개

응답 뒤 비동기 추출이라 "아직 처리 안 한 입력"을 DB에 남겨야 서버가 죽어도 잃지 않는다. 후보 테이블(`memory_candidates`)은 만들지 않고 `result`에 적는다.

| 열 | 타입 | 뜻 |
| --- | --- | --- |
| id | BIGINT PK | 작업 번호 |
| request_id | TEXT | 요청 식별자. -119의 `clientMessageId`를 그대로 쓰는 안을 제안(-85 미확정) |
| user_id, character_id | BIGINT | 범위. 같은 사용자×캐릭터 작업은 메시지 순서대로 하나씩 처리 |
| source_message_id | BIGINT | 현재 사용자 메시지 ID. **(user_id, character_id, source_message_id)당 작업 하나** |
| payload | JSONB, NULL 가능 | 원문 임시 사본: 현재 메시지 원문·직전 1~2턴 원문·시각. **`done`이 되면 NULL**, `retry`·`failed`는 유지 |
| result | JSONB, NULL 가능 | 게이트 판정, 적용한 사건·버전, 거부·보류 내용. 보류 내용은 다음 조회·추출이 읽는다 |
| status | TEXT | `registered` / `queued` / `running` / `retry` / `done` / `failed` (3.4절) |
| attempts | INTEGER | 시도 횟수 |
| lease_until | TIMESTAMPTZ, NULL 가능 | 워커가 잡고 있는 기한. 지나면 다른 워커가 회수 |
| next_retry_at | TIMESTAMPTZ, NULL 가능 | 이 시각 뒤에 재시도. 없으면 같은 작업을 즉시 연달아 실패시켜 `failed`로 만든다 |
| created_at | TIMESTAMPTZ | 등록 시각. `registered`에 멈춘 작업을 회수할 때 기준 |

- 작업과 사건 사이에 외래키는 없다. 작업 하나가 사건 여럿을 만들거나 하나도 안 만들 수 있고, 무엇을 적용했는지는 `result`에 적는다.
- 원문의 영구 보관처는 `public.messages` 하나다. `payload`는 워커가 읽을 때까지의 임시 사본이다. `failed` 행의 보관 기간은 미확정.
- 0005(-229)에서 위 열 그대로 만들었고 `updated_at`(TIMESTAMPTZ)을 더했다. 인덱스: `ix_memory_jobs_claim`(status, created_at) 집기용, `ix_memory_jobs_scope`(user_id, character_id, source_message_id) 앞선 미완료 작업 확인용. 처리 규칙은 `app/memory/jobs.py`.

## 3. 상태

### 3.1 버전 상태는 두 축

v2의 `status` 하나(active / superseded / cancelled)를 두 축으로 나눈다. "최신 기록인가"와 "그 일이 어떻게 됐나"는 다른 질문이기 때문이다. 하나로 합치면 취소된 면접의 최신 버전이 사라져 "취소됐잖아"를 회상하지 못한다.

| 축 | 값 | 뜻 |
| --- | --- | --- |
| `version_status` | `current` | 이 사건의 최신 기록. 사건당 **최대 하나**(DB), **반드시 하나**(코드) |
| | `superseded` | 더 새로운 버전이 있음. 이력에서만 보인다 |
| `event_state` (schedule만) | `scheduled` | 예정. 날짜가 지났어도 "진행 여부 미확인"이지 완료가 아니다 |
| | `cancelled` | 취소됨 |
| | `done` | 끝남 ("면접 봤어") |
| | NULL | `schedule`이 아닌 사건 |

`unknown` 같은 값은 두지 않는다. "지난 scheduled"는 `event_date`로 계산할 수 있다. 날짜만 아는 일정(`event_time IS NULL`)은 `event_date`가 오늘보다 **이전**일 때만 지난 것으로 본다.

### 3.2 상태별로 어느 조회에 나오나

| 상태 | 시간 창(할 일·선제발화) | 의미 검색(회상) | 이력 조회 |
| --- | --- | --- | --- |
| current · scheduled | 예 | 예 | 예 |
| current · cancelled / done | 아니오 | 예, 상태 표시 포함 | 예 |
| superseded | 아니오 | 아니오 | 예 |
| `deleted_at` 있음 | 아니오 | 아니오 | 아니오 |

"활성 기억"이라는 말은 이 문서에서 **`version_status='current'`이고 `deleted_at IS NULL`**인 버전을 뜻한다. 취소·완료된 일정도 활성 기억이다(상태가 cancelled/done일 뿐). 예정된 일정만 필요하면 `event_state='scheduled'`를 함께 건다.

### 3.3 삭제: `deleted_at` + 내용 비움

"잊어줘"는 **사건 단위**다. `cancelled`는 세상의 사실("면접이 취소됐다")이고 삭제는 사용자 요청("이 기억 지워 줘")이다. 둘은 다르다.

- `memory_events.deleted_at`에 시각을 적고, 그 사건 **모든 버전**의 `content`·`evidence`·`embedding`을 비운다. `last_source_message_id`도 갱신한다.
- 뼈대(id, event_key, deleted_at, last_source_message_id, 버전 행)는 남긴다. 같은 메시지를 다시 처리해도 사건이 되살아나지 않게 하는 근거다.
- 부분 삭제는 없다. "매운 음식 얘기는 잊어줘"(메시지 140)는 제약과 예외를 한 사건에 담았으므로 로제 떡볶이도 같이 지운다.
- 사용자가 **나중에 새 메시지로** 같은 사실을 다시 말하면 새 사건이다(새 동의).
- 대상이 애매하면 삭제하지 않고 보류한다. 삭제는 되돌릴 수 없으니 정정보다 보수적으로.

아직 보장이 아닌 것(후속 티켓): `memory_jobs.payload`·`result`에 남은 내용, `event_key`에 든 회사명·음식명, 최근 20턴에 남은 원문의 재추출, 같은 사실을 다른 키로 새 사건으로 만드는 재처리, 회원 탈퇴 시 일괄 정리.

### 3.4 작업 상태

```
registered ─(응답 반환)─▶ queued ─(워커 집음)─▶ running ─┬─▶ done
      │                                           │
      │ 응답 전 서버 사망: 일정 시간 뒤 queued로 회수  ├─(오류)─▶ retry ─(next_retry_at 뒤)─▶ running
      ▼                                           │
   queued                                         └─(횟수 초과)─▶ failed  → 같은 사용자×캐릭터의 뒤 작업은 대기
```

- 작업은 FastAPI가 **입력 안전성 검사 직후** `registered`로 등록한다. 입력 차단이면 만들지 않는다. 출력 차단은 사용자 메시지가 정상이므로 작업을 유지한다.
- "저장할 것 없음"도 `done`이다. 검증에서 거부·보류된 것도 `done`이고 `result`에 적는다.
- `queued` 전환을 FastAPI가 반환 직후 스스로 하는지, Spring 신호를 받는지는 -85 미확정.
- `failed` 뒤 같은 사용자×캐릭터의 작업을 멈추는 이유: 125(날짜 변경)가 실패한 채 126(시각 변경)이 먼저 적용되면 옛 날짜를 승계해 19일 15시가 되고, 나중에 125를 다시 해도 순서 검사에 걸려 거부된다. 멈춤이 길어질 때의 정책은 미확정.

## 4. DB가 보장하는 것 (제약조건)

아래는 0003(-145)·0004(-82)·0005(-229)에서 만든 제약이다.

| 이름 | 규칙 |
| --- | --- |
| `memory_versions_event_id_fkey` | 없는 사건을 가리키는 버전은 만들 수 없다 |
| `ck_memory_events_kind` | kind는 `schedule` / `preference` / `fact` / `episode` 중 하나 |
| `ck_memory_versions_version_status` | `current` / `superseded` 중 하나 |
| `ck_memory_versions_event_state` | NULL 또는 `scheduled` / `cancelled` / `done` |
| `ck_memory_versions_event_time_needs_date` | `event_time IS NULL OR event_date IS NOT NULL`. 시각만 있고 날짜가 없는 일정은 없다 |
| `uq_memory_versions_event_version` | 같은 사건에 같은 버전 번호는 하나 |
| `uq_memory_versions_event_source` | 같은 사건에 같은 근거 메시지의 버전은 하나 → 같은 메시지 재처리는 중복 버전을 만들지 못한다 |
| `ux_memory_versions_current` | 한 사건에 `current` 버전은 최대 하나 (부분 유니크) |
| `ck_memory_versions_embedding_pair` | `(embedding IS NULL) = (embedding_model IS NULL)`. 벡터만 있고 모델 이름이 없는 행(또는 반대)은 없다 (0004) |
| `uq_memory_jobs_scope_message` | (user_id, character_id, source_message_id)당 작업 하나 → Spring이 같은 메시지를 다시 보내도(-119 타임아웃 재시도) 작업은 하나 |
| `ck_memory_jobs_status` | `registered` / `queued` / `running` / `retry` / `done` / `failed` 중 하나 (0005) |

DB 제약은 "틀린 상태가 저장되는 것"만 막는다. 다음은 코드가 지킨다:

- "`schedule`이면 `event_date` 필수"와 "비일정이면 `event_date`·`event_time`은 NULL". kind가 `memory_events`에 있어 한 테이블 제약으로 못 건다.
- "사건당 `current` **반드시 하나**". DB는 최대 하나만 막는다.
- 오래된 값을 승계하거나, 두 요청이 같은 버전 번호를 고르거나, 삭제된 기억이 재추출로 부활하는 문제는 5절 처리 규칙이 막는다.

## 5. 처리 코드가 지켜야 할 규칙

### 5.1 순서와 중복

- 메시지 ID는 대화 순서를 보장한다(**닫힘**. v3·-119: 답변 생성 중 새 메시지 거절). 별도 순번은 두지 않는다. Redis 잠금 TTL 만료로 겹칠 수 있는 드문 경우는 아래 순서 검사가 안전망이다.
- 같은 사건은 **메시지 순서대로** 반영한다. 새 변경의 `source_message_id`가 `memory_events.last_source_message_id`보다 작거나 같으면 "늦은 결과"로 기록하고 반영하지 않는다. 기준을 `current` 버전이 아니라 `last_source_message_id`로 두는 이유는, 삭제 뒤에는 내용이 없고 취소 뒤에는 cancelled 버전만 남기 때문이다.
- 같은 사건·같은 메시지의 재처리는 아무 변경 없이 성공으로 끝낸다. (`uq_memory_versions_event_source` 위반 시 "이미 반영됨")
- 같은 사용자×캐릭터의 작업은 워커가 메시지 순서대로 **하나씩** 처리한다. 순서 역전은 이 규칙과 `failed` 뒤 대기(3.4절)로 막는다.
- LLM·임베딩 호출은 **잠금 밖**에서 끝낸다. 새 버전의 임베딩도 잠금 전에 계산해 둔다. 추출(LLM) → 결과 검증 → 잠금 → 적용 순서다.

### 5.2 적용 트랜잭션

```
BEGIN
  작업 행 잠금 (FOR UPDATE)        → 이미 done이면 COMMIT 하고 끝 (다른 워커가 끝냄)
  사건 행 잠금 (FOR UPDATE)
  순서 검사: source_message_id > last_source_message_id 인가 → 아니면 "늦은 결과"로 기록, 적용 안 함
  기존 current → superseded  (UPDATE가 INSERT보다 먼저. 아니면 ux_memory_versions_current에 걸린다)
  새 버전 INSERT (current, 임베딩 포함)
  events.last_source_message_id 갱신, pending_review 해제
  jobs.result 기록, payload 비움, status done
COMMIT
```

- 잠금 순서는 항상 **작업 행 → 사건 행**이다. 순서를 통일해야 두 워커가 서로 기다리다 멈추는 교착이 없다.
- 어느 단계든 실패하면 전부 ROLLBACK되어 기존 `current`가 돌아온다. 작업은 `retry`로.
- "작업 완료 표시와 사건 변경을 같은 트랜잭션에서" 하는 것이 **새 사건 중복 생성**(501 대신 502를 또 만듦)을 막는다. 사건 제약으로는 못 막는다.
- 정정은 **변경된 항목만**(`changed_fields`) 바꾸고 나머지는 기존 `current`에서 승계한다. "시간은 그대로"면 `event_time`을 복사한다. content에 적힌 날짜·시각과 계산한 `event_date`·`event_time`이 다르면 보류.
- 취소·완료는 `event_state`만 바뀐 새 버전이다. content에는 회사·기존 시각을 보존한다.

### 5.3 삭제는 부활하지 않게

- `deleted_at`을 자동으로 NULL로 되돌리지 않는다.
- 재추출(같은 메시지를 다시 처리)할 때, 대상이 삭제된 사건이면 저장하지 않는다. `target_event_id`가 삭제된 사건이면 거부 + 설계 위반 로그. 같은 메시지에서 나온 **다른** 사건(면접)은 차단하지 않는다.
- 키만 달라져 동일 사건 여부가 모호하면 새 사건을 자동 생성하지 않고 보류한다.
- 최근 대화·선제발화 예약에서의 재사용 방지는 테이블로 해결되지 않는다. 조회(-80)와 예약 확인(-81)에서 `deleted_at`을 확인해야 한다.

### 5.4 사건 확정은 id로, event_key로 자동 병합하지 않는다

- 정정·취소·완료·삭제 대상은 추출 때 넘겨준 **후보 5건 안의 사건 ID**에서만 고른다. LLM이 ID를 고르더라도 서버가 소유 범위(user_id·character_id)와 `deleted_at`을 검증한다.
- `event_key`가 같다는 이유만으로 같은 사건으로 합치지 않는다. 1차·2차 면접은 키가 같아도 별개 사건이다.
- 대상이 둘 이상이거나 확신이 낮으면(`needs_review`) 적용하지 않고 관련 사건에 `pending_review`를 표시한다. 조회 때 "확인 중"으로 전달되고, 보류가 풀리면 해제된다.
- 이번 범위에서 자동 병합·별칭 테이블은 만들지 않는다.

## 6. 격리와 조회

- 조회는 항상 `user_id`와 `character_id`를 함께 조건으로 건다. SQL이 걸렀어도 코드에서 소유·`deleted_at`·`current`를 한 번 더 검사한다.
- 캐릭터 간 기억은 공유하지 않는다. 아야에게 말한 일정은 코미가 모른다. **(가정: 팀·기업 확인 전)**
- 남의 사건·삭제된 사건·없는 사건은 같은 404로 답한다. 존재 여부를 드러내지 않기 위해서다.

활성 기억 조회 기본형(현재·비삭제):

```sql
SELECT e.id, e.kind, e.event_key, e.pending_review,
       v.id AS version_id, v.version, v.content,
       v.event_date, v.event_time, v.event_state, v.source_message_id
FROM ai.memory_events e
JOIN ai.memory_versions v ON v.event_id = e.id
WHERE e.user_id = :user_id AND e.character_id = :character_id
  AND e.deleted_at IS NULL AND v.version_status = 'current';
```

예정된 일정만(시간 창·선제발화)은 여기에 `AND v.event_state = 'scheduled'`와 `event_date` 범위를 더한다. 답변 전 조회 깔때기(지름길 → 세 갈래 후보 → 유효성 → 통합 → 우선순위 → 예산)는 `memory-strategy.md` §6.1과 `memory-context-contract.md`를 따른다.

## 7. 테스트 조건 (구현 티켓에서 확인)

| 조건 | 티켓 |
| --- | --- |
| 101(19일 14:00) → 125(21일) 정정 → 101 추출이 늦게 완료돼도 21일 14:00 유지 | -78 |
| 130 취소 → 101·125 작업이 늦게 완료돼도 current는 cancelled 버전, 예정 일정 조회에 없음 | -78 |
| "면접 봤어" → current는 done 버전, 예정 일정 조회에 없음, 회상 조회에는 상태 표시와 함께 나옴 | -78 |
| 125(날짜 21일) → 126(시간 15:00): 둘 다 옛 버전을 읽었어도 결과는 21일 15:00 | -78 |
| 날짜만 말한 일정은 `event_time` NULL로 저장되고, 시각만 있고 날짜 없는 후보는 거부 | -78 |
| 125를 두 번 처리해도 버전은 한 번만 증가 | -148 |
| 중간 저장 실패 시 기존 `current` 복구 | -148 |
| 보류(needs_review) 반환 형식과 `pending_review` 표시·해제 | -148 |
| 140 삭제 → `deleted_at` 기록, 모든 버전 content·evidence·embedding 비움, 활성 조회에 없음, 같은 메시지 재추출로 부활하지 않음 | -147 |
| 삭제된 사건을 가리키는 `target_event_id`는 거부 | -147 |
| 피치회사 1차·2차 면접은 키가 같아도 자동으로 합치지 않음 | -79 |
| "그 면접"이 모호하면 둘 다 수정하지 않고 보류 | -79 |
| 후보 5건 밖·다른 사용자·캐릭터의 사건 ID가 반환되면 거부 | -79 |
| 같은 (user, character, message)로 작업을 두 번 등록해도 하나 | 작업·워커 티켓(신규) |
| `next_retry_at` 전에는 같은 작업을 다시 집지 않음, `failed` 뒤 같은 범위의 작업 대기 | 작업·워커 티켓(신규) |

## 8. 미확정 사항

v2에 있던 미확정 4개 중 셋은 전략 문서 §8에서 닫혔다: 메시지 ID 순서 보장(보장), FastAPI의 public 읽기(안 읽음), public 외래키(안 걺).

| 항목 | 현재 가정 | 확인 대상 |
| --- | --- | --- |
| `user_id`·`character_id` 타입 | BIGINT 가정 (`source_message_id`는 BIGINT 확인) | 오양호 (-85) |
| `request_id` 형식, `queued` 전환 주체 | -119의 `clientMessageId` 재사용 제안 | 오양호 (-85) |
| 캐릭터 간 기억 공유 | 공유 안 함 | 팀·기업 |
| `episode` 범위 | 사용자가 확정한 사연만. 캐릭터 발화만으로는 사건이 생기지 않음 | 팀 |
| 임베딩 모델 | **확정(-82, 2026-10-30)**: GMS `text-embedding-3-small`(1,536차원, 단위 벡터). 바꾸면 저장된 벡터를 전부 다시 만든다. 하한 제안은 전략 §6.1 | 닫힘 |
| `failed` 행 `payload` 보관 기간, `failed` 뒤 멈춤 정책, `registered` 회수 대기 시간 | 미정 (예: 회수 10분) | 윤성용, 평가 후 |
| 삭제 잔존물 정리, 회원 탈퇴 시 ai 스키마 정리 | 후속 티켓 | 윤성용·김은혜 |

## 9. 면접 예시로 본 상태 변화

사용자 1, 캐릭터 10. 101은 일정 1 + 취향 1(제약과 예외를 한 사건)로 저장된다.

| 메시지 | memory_events | memory_versions |
| --- | --- | --- |
| 101 | 501(schedule), 502(preference) 생성. last_source 101 | 9001 current/scheduled 10-19 14:00, 9002 current/NULL |
| 125 정정 | 501.last_source 125 | 9001 → superseded, **9003** current/scheduled **10-21 14:00**(시각 승계) |
| 130 취소 | 501.last_source 130 | 9003 → superseded, **9004** current/**cancelled** (content에 회사·기존 시각 보존) |
| 140 "매운 음식 얘기는 잊어줘" | 502.deleted_at 기록, last_source 140 | 9002의 content·evidence·embedding 비움. 새 버전 없음 |
| 활성 조회 결과 | — | 9004(취소된 면접, 회상 조회에만). 예정 일정 조회는 0건 |

## 변경 이력

| 버전 | 일자 | 내용 |
| --- | --- | --- |
| v1 | 2026-10-19 | 최초 초안 |
| v2 | 2026-10-19 | 외부 검토(Codex) 반영. 순서 검사 기준을 `last_source_message_id`로, 부분 유니크·재처리 규칙 추가 |
| v3.1 | 2026-10-30 | -82 반영. 임베딩 열 두 개를 0004에서 추가, CHECK `ck_memory_versions_embedding_pair`, 임베딩 모델 확정 |
| v3 | 2026-10-28 | `memory-strategy.md` v1.1에 맞춤(-144). `memory_jobs` 추가, 상태 두 축(`version_status`+`event_state`), `episode`, `event_at` → `event_date`+`event_time`, `is_deleted` → `deleted_at`+내용 비움, `evidence`·`embedding`·`embedding_model`, `pending_review`, 적용 트랜잭션에 작업 행 잠금, 미확정 3개 닫힘 |
