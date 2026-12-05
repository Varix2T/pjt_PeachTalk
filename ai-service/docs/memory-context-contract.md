# 기억 모듈 ↔ 페르소나 모듈 계약

- 관련 Jira: [S15P31C109-32](https://ssafy.atlassian.net/browse/S15P31C109-32) (이 문서), [S15P31C109-144](https://ssafy.atlassian.net/browse/S15P31C109-144) (전략 문서에 맞춘 갱신)
- 제공: 윤성용(기억) / 사용: 김신정(페르소나·답변 생성)
- 상태: v2.7 (2026-11-09). **설계 기준은 `memory-strategy.md`(v1.4)이며, 이 문서와 어긋나면 그쪽을 따른다.** v2에서 바뀐 필드는 7절에 모아 두었고 페르소나 담당 확인 전이다. Spring ↔ FastAPI 연동에서 확인된 항목은 10절, 회원 탈퇴 이벤트 초안은 11절(담당자 확인 전), 선제발화용 확인은 12절(-81, 배치·페르소나 담당 확인 전).
- 코드: `app/memory/schemas.py` (`ContextRequest`, `MemoryContext`, `MemoryFact`), 조회 함수는 `app/memory/context.py`의 `get_context` (-149 기본 경로, -80에서 의미 검색·거리 하한 연결). -146에서 이 문서의 필드(`event_date`·`event_time`·`event_state`)에 맞췄다. JSON에서 `event_time`은 `"14:00"`(시:분)으로 나간다.

## 1. 호출 방식

같은 FastAPI 프로세스 안이므로 **Python 함수 호출**이 기본이다. HTTP 주소(`GET /memory/context?user_id=&character_id=&query=&max_items=&max_chars=`)는 디버깅·외부 확인용으로 함께 둔다. (-149에서 기본 경로 구현, -80에서 의미 검색 연결)

```python
from app.memory.context import get_context
from app.memory.embedding import get_embedder
from app.memory.schemas import ContextRequest, MemoryContext

context: MemoryContext = get_context(session, ContextRequest(
    user_id=1, character_id=1, query="면접 끝나고 뭘 먹을까?",
), embedder=get_embedder())
```

`session`은 FastAPI 의존성 `get_session`으로 받은 DB 세션, `embedder`는 `get_embedder()`(GMS 키가 없으면 None)다. 기준 시각은 `now`(시간대 포함)로 줄 수 있고, 없으면 서비스 시간대의 지금이다(시간 창 판정에만 쓴다).

비용: 활성 기억이 10건을 넘고 `query`가 있을 때만 질문 임베딩 1회가 든다. 10건 이하(지름길)와 `query=None`(선제발화)은 임베딩을 부르지 않는다.

**의미 검색이 안 될 때** (`embedder=None`, 키 없음, 호출 실패): `unavailable`이 아니라 정상 응답을 돌려주되, 10건을 넘는 경우 시간 창·보류 밖의 기억을 **최근 언급순**으로 채운다(-149의 임시 정책). 관련도순이 아니므로 그때 `facts`에 없다고 해서 관련 기억이 없다는 뜻은 아니다(`empty`의 뜻, 3.1절). 벡터가 없는 기억(임베딩 실패·백필 전)은 의미 검색에 안 잡히고 시간 창·보류·지름길로만 나온다. 호출 실패에는 시간 상한(`EMBEDDING_TIMEOUT_SECONDS`, 기본 5초)과 차단기(연속 `EMBEDDING_BREAKER_FAILURES`회(기본 3) 실패 시 `EMBEDDING_BREAKER_OPEN_SECONDS`초(기본 60) 동안 임베딩을 건너뜀)가 걸려 있어, GMS 장애 중에도 한 채팅이 임베딩에 쓰는 시간은 최대 5초이고 차단기가 열린 동안은 0에 가깝다(-306). 페르소나 쪽 계약(필드·status)은 바뀌지 않는다.

한 턴에서의 위치: 입력 안전성 검사 → 작업 등록 → **기억 조회(이 함수)** → 프롬프트 조립 → 답변 LLM → 출력 검사 → 응답. 기억 추출·저장은 응답 뒤 워커가 비동기로 하므로, 이 호출은 **직전 메시지까지 반영이 끝난 상태**를 돌려준다(5절).

## 2. 요청: ContextRequest

| 필드 | 타입 | 기본값 | 뜻 |
| --- | --- | --- | --- |
| user_id | int | 필수 | 사용자 |
| character_id | int | 필수 | 캐릭터. 캐릭터 간 기억은 공유하지 않는다 (가정, 팀·기업 확인 전) |
| query | str \| None | None | 현재 사용자 메시지. 관련 기억 선별에 쓴다. **None이면 선제발화용 조회**로, 시간 창의 예정 일정만 가까운 순으로 돌려준다 (-81, 배치 연동 계약은 미확정) |
| max_items | int | 10 | `facts` 최대 개수 (1~50) |
| max_chars | int | 1500 | `facts`의 **`content` 글자 수 합계** 상한 (100~8000). `event_date` 등 다른 필드는 세지 않는다 |

기본값 10건·1,500자는 **"채울 목표"가 아니라 "넘지 말 상한"**이다. 무관한 기억으로 채우지 않는다. 글자 수와 토큰은 다르므로 토큰은 평가에서 따로 잰다.

기억 모듈이 후보를 고르는 순서(전략 §6.1 요약, -149·-80 구현): 이 사용자×캐릭터의 활성 기억이 10건 이하면 전부를 후보로(지름길) → 그 밖에는 의미 검색 30건(거리 하한 `MEMORY_SEARCH_MAX_DISTANCE`, 기본 0.70. 단, 가장 가까운 `MEMORY_SEARCH_GUARANTEE`건(기본 3, -369)은 하한 밖이어도 넣는다. 지름길에는 적용하지 않음) + 시간 창(예정 일정, 지난 1일~앞으로 7일, 날짜만 비교) + 보류 중인 사건 → 소유·삭제·current 재검사 → 보류 전부 → 시간 창 일정 가까운 순 2건까지 → 나머지 거리순(같으면 최근 언급순) → 예산. 다음 사실을 넣으면 상한을 넘칠 때 그 사실을 **통째로** 뺀다. 문장 중간을 자르지 않는다.

## 3. 응답: MemoryContext

| 필드 | 타입 | 뜻 |
| --- | --- | --- |
| status | `ok` / `empty` / `unavailable` | 아래 표 |
| user_id, character_id | int | 요청 값 그대로 |
| facts | MemoryFact[] | 현재 유효한(current·비삭제) 기억. `ok`일 때만 비어 있지 않다 |
| truncated | bool | 예산 때문에 **관련 기억이 통째로 빠진 것이 하나라도 있으면** true. 문장을 중간에 자른 것이 아니다 |
| message | str \| None | `unavailable`일 때 원인 |

### 3.1 status 세 가지를 반드시 구분한다

| status | 뜻 | 페르소나 쪽 처리 |
| --- | --- | --- |
| `ok` | 관련 기억이 있다 | facts를 프롬프트에 넣는다. **억지로 다 언급하지 않는다** |
| `empty` | **이번 조회에서 돌려줄 기억이 없다.** "그런 말 한 적 없다"는 뜻이 아니다 | 보통 질문은 최근 대화로 자연스럽게 답한다. 과거 사실을 콕 집어 물었는데 근거가 없을 때만 모른다고 한다 |
| `unavailable` | DB 장애 등으로 기억이 **있는지 없는지 모른다** | 최근 대화만으로 답하되 기억에 대해 단정하지 않는다. 필요하면 "지금 확인이 어렵다"는 취지로 |

`empty`와 `unavailable`을 같은 "빈 결과"로 취급하면, 장애 상황에서 캐릭터가 "너 면접 있다고 한 적 없는데?"라고 잘못 말할 수 있다.

`empty`의 뜻이 v1("기억이 없다")보다 좁아진 이유: 조회는 관련도로 좁혀 돌려주므로, 돌려준 것이 없다고 해서 사용자가 말한 적이 없다는 보장이 없다. 최근 20턴 안의 사실은 프롬프트에 원문으로 들어가므로 기억이 없어도 모델이 안다.

### 3.2 언제 어떤 상태가 되나

| 상황 | status | facts |
| --- | --- | --- |
| 조회 성공, 예산 안에 담은 기억이 1개 이상 | `ok` | 있음 |
| 조회 성공, 담을 기억이 0개 (처음 대화, 전부 삭제됨, 관련 기억 없음) | `empty` | 없음 |
| DB 연결 실패, 시간 초과, DATABASE_URL 미설정 등 **조회 자체가 안 됨** | `unavailable` | 없음 + `message`에 원인 |

### 3.3 truncated

`truncated = true`는 관련 기억이 예산 때문에 빠졌다는 뜻이다. 페르소나 쪽 처리 **(제안, 김신정 확인 대상)**: 이 상태에서 "그런 말 한 적 없다"고 단정하지 않는다. 그 밖에는 `ok`와 같게 다룬다. 어떤 기억이 빠졌는지는 알려 주지 않는다.

### 3.4 MemoryFact

| 필드 | 타입 | 뜻 |
| --- | --- | --- |
| event_id | int | 사건 ID |
| version_id | int | 이 버전의 ID. 선제발화 예약 등 나중에 "아직 유효한가" 재확인에 쓴다 |
| version | int | 몇 번째 버전인지 |
| kind | `schedule` / `preference` / `fact` / `episode` | 종류. `episode`는 사연(회상해야 하는 맥락) |
| content | str | 자연어 사실. 3인칭 한 문장, 지금 상태만. 프롬프트에 그대로 넣어도 되는 문장 |
| event_date | date \| None | 일정의 날짜. `schedule`이면 항상 있다. 그 외 None |
| event_time | time \| None | 일정의 시각. 사용자가 시각을 말했을 때만. **None이면 날짜만 말한다**(시각을 지어내지 않는다) |
| event_state | `scheduled` / `cancelled` / `done` \| None | 일정이 어떻게 됐나. `schedule`에만 값이 있고 그 외 None. 아래 표 |
| source_message_id | int | 근거 메시지. "네가 ~라고 했잖아" 같은 출처 언급에 쓸 수 있다 |
| pending_review | bool | 아래 설명 |

`event_date`·`event_time`은 **시간대 없는 날짜·시각**이고, 서비스 시간대(설정 `APP_TIMEZONE`, 기본 `Asia/Seoul`)의 벽시계 값이다. 예: `"2026-10-21"`, `"14:00"`. 변환하지 않고 그대로 쓰면 된다. (v1의 `event_at: "2026-10-21T14:00:00+09:00"` 형식을 대체한다.) 상대 표현("내일", "다음 주 수요일")은 페르소나 쪽에서 **지금 시각**과 비교해 만든다. 그래서 프롬프트에 지금 시각이 꼭 있어야 한다(4절).

### 3.5 event_state의 뜻과 말하기

| event_state | 뜻 | 페르소나 쪽 처리 |
| --- | --- | --- |
| `scheduled` | 예정된 일정 | 앞으로의 일로 말한다. 날짜가 지났어도 결과를 아는 것이 아니다("면접 잘 봤어?"는 되고 "면접 봤잖아"는 단정) |
| `cancelled` | 취소된 일정 | **예정된 일로 말하지 않는다.** "취소됐었지?"처럼 회상은 가능 |
| `done` | 끝난 일정 ("면접 봤어") | 지난 일로 말한다 |
| None | 일정이 아닌 기억 | — |

취소·완료된 일정이 `facts`에 오는 이유: 상태가 바뀌어도 최신 기록은 남기므로 "취소했었나?"에 답할 수 있어야 한다. 대신 선제발화·시간 창에는 `scheduled`만 나온다.

### 3.6 pending_review의 뜻

이 사건에 **아직 반영하지 못한 정정·취소·삭제 후보**가 있다는 표시다. 예: 사용자가 "그 면접 21일로 바뀌었어"라고 했는데 활성 면접이 두 개라 어느 것인지 특정하지 못해 보류 중인 경우. `facts`에는 **마지막으로 확정된 버전**(예: 19일)이 그대로 오되 `pending_review = true`가 붙는다.

- true면 그 사실을 단정하지 않는다. ("19일이라고 했었는데, 바뀌었을 수도 있지?")
- 보류가 해소되면(사용자가 확인해 주거나 정정이 반영되면) 다음 호출부터 false가 되고 내용이 갱신된다.
- 대부분의 기억은 false다. 보류를 사용자에게 되묻는 형식은 미확정.

### 3.7 프롬프트에 쓰는 필드 / 추적용 필드

| 프롬프트에 사용 | 추적·검증용 (프롬프트에 넣지 않음) |
| --- | --- |
| `content`, `event_date`·`event_time`(일정일 때), `event_state`(일정일 때), `kind`(선택), `pending_review` | `event_id`, `version_id`, `version`, `source_message_id` |

추적용 필드는 응답 로그·평가·선제발화 예약 확인에 쓴다. 페르소나 쪽은 받아서 보관만 하면 된다.

## 4. 프롬프트 조립에서 지켜야 할 것

기억 모듈은 프롬프트를 만들지 않지만, 기억이 올바르게 쓰이려면 페르소나 프롬프트에 아래 둘이 있어야 한다. 전략 문서 §1.2·§5.4·§9에서 정한 것이다.

| 항목 | 내용 | 이유 |
| --- | --- | --- |
| **지금 시각 필수** | 서비스 시간대의 현재 날짜·시각(요일 포함 권장)을 프롬프트에 넣는다 | 없으면 모델이 "면접이 어제였다"고 멋대로 판단한다(검증에서 실제 발생). `event_date`와 비교해 "모레", "지난주"를 만들 기준이기도 하다 |
| **최근 대화 우선** | "최근 대화와 기억이 다르면 최근 대화를 따른다"는 지침을 넣는다 | 추출·저장이 응답 뒤 비동기라, 정정 직후 몇 초는 기억(19일)과 최근 대화(21일)가 다를 수 있다. 최신 발화는 20턴 안에 원문으로 있으므로 이 지침으로 보완한다. 구조적 보장은 아니라 실패율을 평가로 잰다 |

프롬프트 순서는 페르소나 담당이 정한다. 전략 문서의 예시 순서는 페르소나 → 지금 시각 → 기억 → 최근 20턴 → 현재 메시지다.

## 5. 예시

### 5.1 기억 있음 (면접 예시, 메시지 125 정정 후)

```json
{
  "status": "ok",
  "user_id": 1,
  "character_id": 1,
  "facts": [
    {
      "event_id": 501, "version_id": 9003, "version": 2, "kind": "schedule",
      "content": "사용자는 10월 21일 오후 2시에 피치회사 면접이 있음",
      "event_date": "2026-10-21", "event_time": "14:00", "event_state": "scheduled",
      "source_message_id": 125, "pending_review": false
    },
    {
      "event_id": 502, "version_id": 9002, "version": 1, "kind": "preference",
      "content": "사용자는 매운 음식은 잘 못 먹지만 순한 로제 떡볶이는 좋아함",
      "event_date": null, "event_time": null, "event_state": null,
      "source_message_id": 101, "pending_review": false
    }
  ],
  "truncated": false,
  "message": null
}
```

19일 버전은 `superseded`라 오지 않는다. 시각은 125에서 "시간은 그대로"라고 했으므로 101의 14:00을 승계한 값이다.

### 5.2 취소 후 (메시지 130 "면접 취소됐어" 반영 후, 질문 "나 면접 취소했었나?")

```json
{
  "status": "ok",
  "user_id": 1,
  "character_id": 1,
  "facts": [
    {
      "event_id": 501, "version_id": 9004, "version": 3, "kind": "schedule",
      "content": "사용자의 10월 21일 오후 2시 피치회사 면접은 취소됨",
      "event_date": "2026-10-21", "event_time": "14:00", "event_state": "cancelled",
      "source_message_id": 130, "pending_review": false
    }
  ],
  "truncated": false,
  "message": null
}
```

취소된 면접은 회상 질문에는 이렇게 오지만, "다음 주 일정 있어?" 같은 시간 창 조회와 선제발화에는 오지 않는다. 날짜만 말한 일정이면 `"event_time": null`로 오고, 그때는 날짜만 말한다.

### 5.3 기억 없음

```json
{ "status": "empty", "user_id": 1, "character_id": 1, "facts": [], "truncated": false, "message": null }
```

### 5.4 검색 실패

```json
{ "status": "unavailable", "user_id": 1, "character_id": 1, "facts": [], "truncated": false,
  "message": "DB에 연결할 수 없습니다." }
```

## 6. 기억 모듈이 보장하는 것 / 하지 않는 것

보장한다:
- `facts`에는 요청한 사용자·캐릭터의, 삭제되지 않은(`deleted_at IS NULL`), `current` 버전만 들어간다. 사건 하나는 한 번만 들어간다.
- 정정·취소·완료·삭제는 **워커 반영이 끝난** 다음 호출부터 적용된다. 반영은 응답 뒤 비동기라 직전 메시지의 변경이 아직 안 들어갔을 수 있다. 그 틈은 4절 "최근 대화 우선" 지침으로 메운다.
- `event_date`·`event_time`은 서비스 시간대의 벽시계 값이며 시간대 변환을 하지 않는다. `schedule`이면 `event_date`가 항상 있고 `event_state`가 항상 있다. 비일정이면 셋 다 None이다.
- `event_time`이 None이면 사용자가 시각을 말하지 않은 것이다. 임의 시각으로 채우지 않는다.

하지 않는다:
- 사실을 문장으로 다듬거나 캐릭터 말투로 바꾸지 않는다. (페르소나 담당)
- 프롬프트 조립·토큰 계산을 하지 않는다. 예산(`max_items`, `max_chars`)만 지킨다.
- 안전 검사를 하지 않는다. (가드레일 담당)
- 변경 이력("원래 언제였지?")은 이력 함수는 있지만 기본 `facts`에 넣지 않는다.

## 7. v2에서 바뀐 것 (페르소나 담당 확인 대상)

v1은 2026-10-19 김신정 확인을 받았다(8절). v2에서 아래가 바뀌었고, 전략 문서 §12의 김신정 확인 항목과 같다.

| 항목 | v1 | v2 | 페르소나 쪽에 미치는 영향 |
| --- | --- | --- | --- |
| 일정 시각 | `event_at: datetime`(시간대 포함, `+09:00`) | `event_date: date` + `event_time: time \| None` | 필드 이름이 바뀐다. `event_time`이 None이면 날짜만 말한다 |
| 일정 상태 | 없음 (취소되면 목록에서 빠짐) | `event_state` 추가. 취소·완료된 일정도 `facts`에 온다 | `cancelled`를 예정으로 말하지 않도록 프롬프트에 상태를 넣어야 한다 |
| 종류 | schedule / preference / fact | + `episode` | 사연은 회상 맥락으로 쓴다 |
| `empty`의 뜻 | 기억이 없다 → "기억 없음"으로 답한다 | 이번 조회에서 돌려줄 것이 없다 → 보통은 최근 대화로 답하고, 콕 집어 물었을 때만 모른다고 한다 | 3.1절 |
| `truncated` | 뜻만 정의 | 페르소나 처리 제안 추가 | 3.3절 (제안) |
| 프롬프트 | 계약 밖 | 지금 시각 필수, 최근 대화 우선 지침 | 4절 |
| `query` 없는 호출 | 추후 협의 | 선제발화용: 시간 창의 `scheduled`만 | 발송 시각 비교와 배치 연동은 미확정 |

## 8. 페르소나 담당 확인 결과 (v1, 2026-10-19, 김신정)

| 항목 | 결론 |
| --- | --- |
| 프롬프트에 쓸 필드 | `content`와 필요한 날짜만. ID·출처·버전은 추적용으로 보관 |
| 예산 기본값 | `max_items=10`, `max_chars=1500`(content 합계)로 시작. 실제 모델 연결 후 조정 |
| `pending_review` | 단정하지 않는 표현으로 처리 |
| `unavailable` | 최근 대화만으로 답변. 기억에 대해 단정하지 않음 |
| `query` 없는 호출 | 우선 `query` 있는 대화부터 구현. 선제발화용 조회는 추후 협의 |
| 호출 방식 | 함수 호출 기본. 최종 형태는 백엔드·인프라 구조에 맞춰 조정 |

## 9. 추후 협의할 것

- 7절 항목의 페르소나 담당 확인 (v2 확정)
- 선제발화: 12절의 함수·주소를 오양호(배치 계획·`/proactive` 계약)·김신정(-305 `/proactive` 구현)이 확인. 시각 없는 일정을 당일 몇 시에 알릴지는 배치 계약
- 모델 연결 후 예산 기본값 재조정 (거리 하한은 -82에서 0.70 제안, 전략 §6.1. 페르소나 쪽 계약은 바뀌지 않는다)
- 보류(`pending_review`)를 사용자에게 되묻는 형식
- 11절 회원 탈퇴 이벤트의 오양호(클라이언트)·김은혜(탈퇴 -231) 확인. `withdrawn_users` 보관 기간

## 10. Spring ↔ FastAPI 연동에서 확인된 것 (-85, 2026-11-03)

-85가 열어 두었던 네 항목을 코드와 실제 재생(-241, 2026-11-02: dev + -151을 Spring `AI_CLIENT=fastapi`로 5턴)으로 확인했다. 질문이 아니라 기록이며, 담당자가 다르게 갈 계획이면 이 절을 고친다.

| 항목 | 확인 내용 | 근거 |
| --- | --- | --- |
| 재시도 때 메시지 ID | 같은 `clientMessageId`는 사용자 메시지를 한 번만 저장하고(대화방 × clientMessageId 고유 인덱스), 답변이 이미 있으면 FastAPI를 다시 부르지 않는다. 답변이 없을 때만 **같은 메시지 ID**로 FastAPI를 다시 부른다. 기억 작업은 (user, character, message) 유일이라 두 번째 호출은 기존 행을 돌려받는다(`existing=true`). `request_id`는 비워 둔다 | -216 설계(오양호). `jobs.register_job` 유일 제약, `mark_queued`는 registered가 아니면 건드리지 않음. **-263 실측(2026-11-05)으로 확인**: 같은 ID 재전송·실패 뒤 재시도·생성 중 409 세 경우 모두 작업 행 하나(`eval/results/retry-memory-job-check-2026-11-05.md`) |
| `queued` 전환 주체 | FastAPI가 응답 직전에 스스로 `BackgroundTasks`로 `mark_queued_later`를 부른다. Spring의 저장 완료 신호는 없다. 응답 뒤 3~6초에 전환됐다 | -151 `app/persona/chat_service.py`, -241 재생 5/5 턴 |
| "최근 20턴"의 정의 | 상태가 정상(`NORMAL`)인 메시지만(차단 제외), 메시지 ID 오름차순, 최대 40개(Spring `AI_HISTORY_LIMIT` = FastAPI `MAX_HISTORY_MESSAGES`), 대화방을 열 때 Spring이 넣는 캐릭터 첫인사(assistant)를 포함. 쌍 완결은 요구하지 않는다(출력 차단 뒤 user가 연속될 수 있음). 시각은 시간대가 붙은 ISO 문자열 | Spring `ChatService.toAiRequest`, FastAPI `ChatRequest.validate_messages`, -241 요청 본문 |
| ID 타입과 순서 | `userId`·`characterId`·메시지 `id`는 Spring `Long` → BIGINT. 이력 순서는 Spring 쿼리가 ID 기준으로 보장하고 FastAPI도 ID로만 순서를 검사한다(시각은 쓰지 않음) | Spring `AiChatRequest`, FastAPI `PositiveId` |

덧붙여 확인된 동작:

- 입력 차단이면 작업을 만들지 않는다(검사가 등록보다 앞). 출력 차단이면 작업을 유지하고 `queued`로 보낸다.
- 답변 LLM이 실패하면(503·504·502) 작업은 `registered`로 남고, `recover_stale`이 60초 뒤 `queued`로 회수한다(-356에서 600 → 60초. `/chat` 전체 제한 25초보다 길고 20턴이 지나가는 시간 240초보다 짧게). 사용자 메시지는 Spring에 이미 저장돼 있으므로 그 기억은 남기는 쪽을 택했다.
- 작업 등록 실패는 503 `MEMORY_JOB_UNAVAILABLE`로 대화를 막는다. 조회 실패는 `unavailable`로 내려간다. 이 비대칭의 운영 정책은 -235. **-235 결정(2026-11-09)**: 등록 실패는 지금처럼 503으로 채팅을 막는다(A). 이유는 기억 없이 답하면(B) 그 턴의 정정이 조용히 빠져 뒤에 옛 값을 말하게 되고, A는 사용자 재전송으로 자가 복구되기 때문. 앱 문구는 이미 "잠시 후 다시 보내 주세요"이고 계약 필드도 바뀌지 않는다. 등록 재시도 1회는 선택 사항으로 보류. 기억 구간 대기 한도는 DB 연결 3초·문장 2초·임베딩 5초(최악 12초). 자세한 비교는 전략 §5.4.1.
- 회원 탈퇴 시 `ai` 스키마 정리 계약은 -239로 분리했다.

## 11. 회원 탈퇴 이벤트 (-239, 초안 2026-11-03, 담당자 확인 전)

Spring `MemberService.withdraw`는 탈퇴를 커밋한 뒤 `AiMemberEventClient.notifyWithdrawn(memberId, withdrawnAt)`를 부른다(실패하면 되돌리지 않고 WARN 로그만). 지금은 가짜 구현이라 FastAPI에 오지 않는다. 이 절은 그 호출이 FastAPI에 닿을 때의 요청·응답과, FastAPI가 `ai` 스키마에서 무엇을 어떻게 지우는지를 정한다. 제공: 윤성용 / 사용: 오양호(`FastApiAiMemberEventClient`), 김은혜(탈퇴 -231).

### 11.1 요청

`POST /memory/users/{userId}/withdrawal` — Spring → FastAPI 내부 호출. 서버 간 인증은 -118 `POST /chat`과 같은 방식을 따른다(현재 둘 다 없음. nginx 밖으로 열지 않는 내부 호출. 인증이 추가되면 두 경로에 같이 적용).

| 위치 | 필드 | 타입 | 필수 | 뜻 |
| --- | --- | --- | --- | --- |
| path | `userId` | BIGINT(양수) | 예 | 탈퇴한 회원. `public.members.id` = 기억의 `user_id` |
| body | `withdrawnAt` | 시간대 포함 ISO 8601 | 예 | 탈퇴 시각. 이 시각 **이후에 도착한** 기억 적용을 버리는 기준 |
| body | `requestId` | 문자열(≤100) | 아니오 | 호출 식별자. 로그·추적용. 멱등성은 이 값이 아니라 상태로 보장한다(11.3) |

```json
POST /memory/users/2/withdrawal
{"withdrawnAt": "2026-11-03T10:30:00+09:00", "requestId": "withdraw-2-7f3a"}
```

### 11.2 응답

동기 처리다. 한 사용자의 기억은 많아야 수백 행이라 한 트랜잭션에서 끝내고 결과를 바로 돌려준다. 접수만 하고 뒤에서 지우는 방식(202)은 두지 않는다. 필요해지면 `result: "ACCEPTED"`와 `jobId`를 추가하는 식으로 확장한다.

| 필드 | 타입 | 뜻 |
| --- | --- | --- |
| `result` | `"DONE"` | 정리 끝. 이미 정리된 사용자에게 또 보내도 `DONE`(건수는 0) |
| `userId` | BIGINT | 요청의 값 |
| `withdrawnAt` | ISO 8601 | FastAPI가 기록한 탈퇴 시각. 처음 받은 값을 유지한다(두 번째 호출의 값이 달라도 바꾸지 않음) |
| `deleted.events` | int | 지운 `memory_events` 행 수(모든 캐릭터 합) |
| `deleted.versions` | int | 지운 `memory_versions` 행 수 |
| `deleted.jobs` | int | 지운 `memory_jobs` 행 수(상태 무관) |
| `alreadyWithdrawn` | bool | 이 호출 전에 이미 탈퇴 기록이 있었는지 |

```json
200
{"result": "DONE", "userId": 2, "withdrawnAt": "2026-11-03T10:30:00+09:00",
 "deleted": {"events": 7, "versions": 11, "jobs": 3}, "alreadyWithdrawn": false}
```

오류는 -118과 같은 봉투(`code`·`message`):

| 상태 | code | 언제 |
| --- | --- | --- |
| 400 | `INVALID_REQUEST` | `userId`가 양수가 아님, `withdrawnAt`이 없거나 시간대가 없음 |
| 503 | `MEMORY_UNAVAILABLE` | DB 연결·트랜잭션 실패. Spring은 WARN 로그만 남기고(현재 동작) 나중에 다시 보낸다 |

모르는 사용자(기억이 한 건도 없음)는 404가 아니라 `DONE`(건수 0)이다. 탈퇴 기록은 남긴다. 그래야 뒤늦게 도착한 메시지의 기억을 막을 수 있다.

### 11.3 FastAPI가 하는 일 (한 트랜잭션)

1. `ai.withdrawn_users`(신설 예정: `user_id` PK, `withdrawn_at`, `purged_at`, `request_id`)에 행을 넣는다. 이미 있으면 그대로 두고 `alreadyWithdrawn=true`.
2. 이 `user_id`의 `memory_jobs`를 **잠그고**(`FOR UPDATE`) 상태와 무관하게 지운다. `running`인 작업의 워커는 적용 직전에 작업 행을 잠그므로(전략 §5.3), 이 잠금을 기다렸다가 행이 없어진 것을 보고 적용 없이 끝난다. 반대로 워커가 먼저 잠갔으면 이 트랜잭션이 기다렸다가 그 결과까지 함께 지운다.
3. 이 `user_id`의 `memory_events`를 캐릭터 구분 없이 **물리 삭제**한다(`memory_versions`는 CASCADE). §5.5의 "잊어줘"가 뼈대를 남기는 이유(같은 메시지 재처리로 되살아남 방지)는 탈퇴에서는 1번의 탈퇴 기록이 대신한다.
4. 커밋 뒤 건수를 돌려준다.

멱등: 같은 사용자에게 몇 번을 보내도 1번에서 기존 기록을 보고 2·3번은 0건으로 끝난다. `requestId`는 비교하지 않는다. Spring이 WARN 로그에서 실패 건을 찾아 다시 보내는 경우(가짜 구현 기간의 탈퇴 포함)가 이 경로다.

### 11.4 탈퇴 뒤에 도착하는 것

탈퇴한 회원은 Spring이 로그인·토큰 재발급을 막으므로 새 `/chat`은 오지 않는다. 남는 건 탈퇴 직전에 들어와 아직 처리 중인 요청이다.

| 경우 | 처리 |
| --- | --- |
| `/chat`이 작업을 등록한 뒤 탈퇴 정리가 먼저 지나감 | `mark_queued`가 행을 못 찾아 아무 일도 안 함(이미 그렇게 동작). 답변은 그대로 나간다 |
| 워커가 추출 중(잠금 밖)인데 탈퇴 정리가 지나감 | 적용 단계에서 작업 행이 없어 버린다(11.3의 2번) |
| 탈퇴 정리 **뒤에** `register_job`이 불림(아주 드묾) | `register_job`·`claim_next`가 `withdrawn_users`를 보고 거부·건너뜀(구현 티켓). 메시지 시각이 `withdrawnAt`보다 늦으면 Spring 쪽 버그로 보고 로그를 남긴다 |

### 11.5 보관과 한계

- `withdrawn_users` 행은 지우지 않는다(제안). 행 하나가 `user_id`·시각뿐이라 개인정보가 아니고, 지우면 11.4의 마지막 경우를 막을 수 없다. 보관 기간을 둬야 하면 김은혜(-231)의 회원 행 보관 정책에 맞춘다.
- 임베딩은 `memory_versions` 행에 들어 있어 3번에서 같이 사라진다. 별도 벡터 테이블은 없다.
- `public.messages`의 원문은 Spring 소유라 이 절의 범위 밖이다(회원 행도 지우지 않고 `WITHDRAWN`만 표시하는 것과 같은 결).
- 실제 삭제 구현은 별도 티켓. 이 절은 양호님 클라이언트와 은혜님 탈퇴 흐름이 먼저 맞출 수 있도록 형식만 정한다.

## 12. 선제발화용 확인 (-81, 2026-11-09, 담당자 확인 전)

배치 서버의 선제발화(`backend/docs/proactive-message.md`, Notion API 명세서 `/proactive`)에 기억 모듈이 제공하는 두 가지. 코드는 `app/memory/proactive.py`, 설계는 전략 §6.4. 양호님 계약을 바꾸지 않고 그 안에 들어가는 쪽으로 맞췄다.

### 12.1 일정 조회 (배치가 계획을 세울 때)

```
GET /memory/schedules?user_id=&character_id=&from=&to=
응답 200: { user_id, character_id, from_date, to_date, facts: [MemoryFact…] }
오류: 422 VALIDATION_ERROR(to가 from보다 앞), 503 DB_UNAVAILABLE
```

- `from` 기본은 서비스 시간대의 오늘, `to` 기본은 `from` + 7일(시간 창과 같다). 둘 다 포함 범위, 날짜만.
- `facts`는 current·scheduled·삭제 안 된 일정만, 날짜 → 시각(없음이 먼저) → 사건 ID 순. 취소·완료된 일정은 없다. 최대 100건.
- 배치는 `facts[].version_id`를 계획에 저장해 두었다가 발화 직전 확인(12.2)에 넘긴다. `event_time`이 없는 일정(날짜만 아는 일정)을 당일 몇 시에 알릴지는 배치 계약이 정한다.

### 12.2 발화 직전 확인 (`/proactive`가 생성 전에 부른다)

같은 프로세스라 **함수 호출이 기본**이고, HTTP 주소는 배치·디버깅용이다.

```python
from app.memory.proactive import check_proactive

result = check_proactive(session, user_id, character_id, version_id=plan.version_id)  # IDLE 트리거면 version_id 없이
```

```
GET /memory/proactive-check?user_id=&character_id=&version_id=
응답 200: { status, reason, user_id, character_id, facts: [MemoryFact…], unfinished_jobs, pending_review, version_fresh, checked_at }
```

| status | 뜻 | `/proactive`(-305) 처리 |
| --- | --- | --- |
| `ready` | 말 걸어도 됨. `facts`는 시간 창의 예정 일정(선제발화 경로 조회, 임베딩 없음). 없으면 빈 목록이어도 ready | `facts`를 프롬프트에 넣고 생성. IDLE 트리거에서 `facts`가 비면 최근 대화만으로 |
| `stale` | 계획의 `version_id`가 더는 current·scheduled가 아님(정정·취소·완료·삭제) | `SKIP`. 기다려도 살아나지 않으니 그 계획은 닫는다 |
| `hold` | 같은 범위에 끝나지 않은 기억 작업(registered·queued·running·retry·failed)이 있거나 보류 중인 사건이 있음 | `SKIP(reason "기억 처리 중 …")`. 배치가 다음 회차에 새 계획을 만든다 |
| `unavailable` | DB 장애로 알 수 없음 | `SKIP`. 기억 없이 말 걸지 않는다 |

- 판정 순서는 stale → hold → ready다. 정정·취소가 이미 반영된 계획은 기다려도 소용없기 때문에 stale을 먼저 본다.
- `version_fresh`만으로는 "취소됐어"가 아직 작업 큐에 있을 때를 못 잡아서 `unfinished_jobs`·`pending_review`가 따로 있다(전략 §6.4).
- 확인 직후 새 사용자 메시지가 들어오는 틈은 기억 모듈이 못 막는다. 배치가 `chat:lock:{conversationId}`를 잡은 채 `/proactive`를 부르는 것으로 막는다(-215·-279). `checked_at` 뒤의 메시지는 반영되지 않았다.
- `reason`은 그대로 `SKIP.reason`으로 써도 된다(로그·효과 측정용, 사용자에게는 안 보임).

### 12.3 양호님 "미정" 3개에 대한 기억 쪽 답

| 미정 | 답 | 이유 |
| --- | --- | --- |
| 장기기억 검색을 써서 말 걸지 | **예정 일정만**(12.2의 `facts`). 의미 검색은 쓰지 않는다 | 질문이 없어 임베딩할 것이 없다. "내일 면접이지?"처럼 일정을 꺼내 먼저 말하는 것이 선제발화의 핵심이고, 그 밖의 기억을 무작위로 넣으면 뜬금없는 말이 된다 |
| 선제발화를 기억 추출(`memory_jobs`)에 넣을지 | **넣지 않는다** | 추출은 사용자 메시지에서 사용자 사실을 뽑는다. 캐릭터가 한 말에는 새 사실이 없고, 넣으면 GMS 호출만 늘고 캐릭터 말을 사용자 사실로 오인할 위험이 생긴다. 다음 사용자 답장은 평소대로 `/chat`에서 추출된다 |
| usage 필드 | 기억 범위 아님 | 페르소나 담당 판단 |

### 12.4 보장하는 것 / 하지 않는 것

- 보장: `ready`의 `facts`는 호출 시점에 current·scheduled·삭제 안 된 일정뿐이다. `hold`·`stale`이면 `facts`는 비어 있다.
- 하지 않는 것: 발송 시각 결정, 계획 저장, 잠금. 확인 뒤 들어온 메시지 반영. 캐릭터 간 기억 공유(가정: 공유 안 함).

## 변경 이력

| 버전 | 일자 | 내용 |
| --- | --- | --- |
| v1 | 2026-10-19 | 최초 작성. 페르소나 담당 확인 반영 |
| v2 | 2026-10-28 | `memory-strategy.md` v1.1에 맞춤(-144). `event_at` → `event_date`+`event_time`, `event_state`·`episode` 추가, `empty`·`truncated` 뜻, 프롬프트 지침(지금 시각, 최근 대화 우선), 선제발화용 `query=None` 조회, 비동기 반영에 따른 보장 범위 |
| v2.1 | 2026-10-30 | -149 구현에 맞춤. 호출 예시를 `app.memory.context.get_context(session, request, now=None)`로, HTTP 쿼리 인자 명시, 임베딩 없는 임시 정책(최근 언급순) 설명 추가. 필드는 그대로 |
| v2.2 | 2026-10-30 | -80 구현에 맞춤. `embedder` 인자, 질문 임베딩 비용 조건, 의미 검색 실패 시 동작(최근 언급순, unavailable 아님), 벡터 없는 기억의 노출 경로. 필드는 그대로 |
| v2.3 | 2026-11-03 | -85 잔여 항목을 10절에 기록. 재시도 메시지 ID(-216 설계), `queued` 전환 주체(-151), 20턴 정의, ID 타입. 코드와 -241 실제 재생으로 확인. 필드는 그대로 |
| v2.4 | 2026-11-03 | -239 회원 탈퇴 이벤트 초안을 11절에 추가. `POST /memory/users/{userId}/withdrawal` 요청·응답·오류, 한 트랜잭션 정리 순서, 진행 중 작업 처리, 탈퇴 기록 보관. 담당자 확인 전 |
| v2.6 | 2026-11-09 | -306 임베딩 시간 상한 5초·차단기(3회/60초)를 1절 "의미 검색이 안 될 때"에 기록. 필드·status는 그대로 |
| v2.7 | 2026-11-09 | -235 기억 장애 시 채팅 정책 결정을 10절에 기록(A: 등록 실패는 지금처럼 503. B는 조용히 틀린 기억을 남겨 택하지 않음. 앱 문구는 이미 적절). 필드·status는 그대로 |
| v2.5 | 2026-11-09 | -81 선제발화용 확인을 12절에 추가. `GET /memory/schedules`(계획용 일정 조회), `check_proactive`/`GET /memory/proactive-check`(ready·stale·hold·unavailable), 양호님 `/proactive` 미정 3개에 대한 기억 쪽 답(예정 일정만·추출 안 함). 기존 필드는 그대로. 담당자 확인 전 |
