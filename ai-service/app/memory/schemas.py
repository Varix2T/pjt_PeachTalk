"""장기기억 모듈의 입출력 형식 (Pydantic).

DB 테이블(models.py)이 "저장하는 모양"이라면 여기는 "주고받는 모양"이다.

- 기억 후보(MemoryCandidate, ExtractionResult): LLM 추출 결과 → 저장 로직 입력
- 기억 Context(ContextRequest, MemoryContext): 기억 모듈 → 페르소나 모듈 (답변 생성 입력)
- 기억 저장·조회(MemoryEventCreate, MemoryEventList, MemoryEventHistory): /memory/events API 입출력
- 기억 변경(MemoryEventChange, MemoryChangeResult): 정정·취소·완료를 기존 사건에 적용하는 API 입출력 (S15P31C109-78)
- 기억 삭제(MemoryDeleteResult): "잊어줘"로 사건을 비운 결과 (S15P31C109-147)
- 의미 검색(MemorySearchHit): 질문과 뜻이 가까운 기억 + 거리 (S15P31C109-82). 조회 깔때기(-80)의 후보 재료
- 기억 추출(ExtractionInput, ExtractionReport): 메시지 원문·직전 턴 → 검증된 후보·거부 목록·호출 기록 (S15P31C109-79)

형식·근거·정책 검증 중 "형식"을 여기서 맡는다. 근거·정책 검증은 service에서 한다.
설계 배경은 docs/memory-schema.md, 페르소나 쪽 계약은 docs/memory-context-contract.md 참고.

날짜·시각 규칙
- 일정의 날짜·시각은 event_date(date) + event_time(time | None)이다. 서비스 시간대(APP_TIMEZONE)의
  벽시계 값이라 시간대 표기가 없고, 변환 없이 그대로 저장·반환한다. JSON에서는 "2026-10-19", "14:00".
- 시각을 말하지 않은 일정은 event_time이 None이다. 시각만 있고 날짜가 없는 값은 거부한다.
- schedule이 아닌 기억에는 event_date·event_time·event_state를 넣지 않는다.
- 발화 시각(message_at)은 "그 순간"이므로 시간대가 있는 datetime이다. 일정 값과 혼동하지 않는다.
"""

from datetime import date, datetime, time
from typing import Literal

from pydantic import BaseModel, ConfigDict, Field, field_serializer, field_validator, model_validator

MemoryKind = Literal["schedule", "preference", "fact", "episode"]
CandidateAction = Literal["create", "correct", "cancel", "done", "delete"]
ContextStatus = Literal["ok", "empty", "unavailable"]
# 선제발화 직전 확인 결과 (-81). ready: 말 걸어도 됨 / stale: 계획의 일정이 더는 유효하지 않음 / hold: 기억 처리 중 / unavailable: DB 장애
ProactiveStatus = Literal["ready", "stale", "hold", "unavailable"]
VersionStatus = Literal["current", "superseded"]
EventState = Literal["scheduled", "cancelled", "done"]
EvidenceRole = Literal["user", "assistant"]
ChangedField = Literal["event_date", "event_time"]


def _require_timezone(value: datetime) -> datetime:
    if value.tzinfo is None:
        raise ValueError("발화 시각에는 시간대가 있어야 합니다. 예: 2026-10-12T20:00:00+09:00")
    return value


def _check_event_date_time(kind: str, event_date: date | None, event_time: time | None) -> None:
    """일정 날짜·시각의 공통 규칙. '날짜 필수' 여부는 호출하는 쪽이 따로 본다."""
    if event_time is not None and event_date is None:
        raise ValueError("event_time만 있고 event_date가 없습니다. 시각만 아는 일정은 저장하지 않습니다.")
    if kind != "schedule" and (event_date is not None or event_time is not None):
        raise ValueError(f"{kind} 기억에는 event_date·event_time을 넣지 않습니다.")


def _check_changed_fields(changed: list[str], event_date: date | None, event_time: time | None) -> None:
    """정정의 '바뀐 항목 목록' 규칙 (A안, 전략 §4.3).

    - 목록에 있는 항목만 요청 값을 쓴다. 목록 밖의 값은 기존 current에서 가져오므로 요청에는 비워 둔다.
      값을 보냈는데 목록에 없으면 뜻이 둘이 되므로 거부한다.
    - event_date를 바꾼다면 값이 있어야 한다(일정은 날짜가 필수). event_time은 비울 수 있다("시간이 아직 안 정해졌대").
    """
    if len(set(changed)) != len(changed):
        raise ValueError("changed_fields에 같은 항목이 두 번 있습니다.")
    if "event_date" in changed and event_date is None:
        raise ValueError("changed_fields에 event_date가 있으면 event_date 값이 필요합니다. 일정의 날짜는 비울 수 없습니다.")
    if "event_date" not in changed and event_date is not None:
        raise ValueError("event_date 값을 보냈는데 changed_fields에 없습니다. 바뀐 항목이면 목록에 넣고, 아니면 값을 비우세요.")
    if "event_time" not in changed and event_time is not None:
        raise ValueError("event_time 값을 보냈는데 changed_fields에 없습니다. 바뀐 항목이면 목록에 넣고, 아니면 값을 비우세요.")


def _hhmm(value: time | None) -> str | None:
    """JSON에서 시각은 "14:00"으로 내보낸다. 사용자는 초 단위로 일정을 말하지 않는다."""
    return value.strftime("%H:%M") if value is not None else None


class EvidenceItem(BaseModel):
    """content의 한 부분을 뒷받침하는 발화 하나. 사연(episode)은 캐릭터 발화도 들어간다."""

    model_config = ConfigDict(extra="forbid", str_strip_whitespace=True)

    role: EvidenceRole
    quote: str = Field(min_length=1, max_length=500)


# ---------------------------------------------------------------------------
# 기억 후보: LLM 추출 결과
# ---------------------------------------------------------------------------


class MemoryCandidate(BaseModel):
    """사용자 메시지 하나에서 추출한 기억 후보 하나."""

    model_config = ConfigDict(extra="forbid")

    action: CandidateAction = Field(
        description="create: 새 사건 / correct·cancel·done·delete: 기존 사건(target_event_id)에 적용"
    )
    kind: MemoryKind
    content: str = Field(min_length=1, max_length=500, description="자연어 사실")
    event_key: str = Field(
        min_length=1, max_length=100, description="후보 검색용 힌트. 사건 확정 근거가 아니다"
    )
    event_date: date | None = Field(default=None, description="일정이면 필수. 서비스 시간대 벽시계 날짜")
    event_time: time | None = Field(default=None, description="사용자가 시각을 말했을 때만")
    target_event_id: int | None = Field(
        default=None,
        description="correct·cancel·done·delete일 때 대상 사건 ID. 서버가 소유 범위를 검증한다",
    )
    changed_fields: list[ChangedField] = Field(
        default_factory=list,
        description="correct일 때 바뀐 날짜·시각 항목만. 목록 밖의 값은 기존 current에서 가져온다(전략 §4.3)",
    )
    evidence: list[EvidenceItem] = Field(default_factory=list, description="근거 발화 (역할: 인용)")
    confidence: float = Field(ge=0.0, le=1.0, description="추출 확신도 0~1")
    needs_review: bool = Field(
        default=False, description="대상 사건이 모호하거나 확신이 낮아 자동 반영하지 않음"
    )
    review_reason: str | None = Field(default=None, max_length=300)

    @model_validator(mode="after")
    def _check_rules(self) -> "MemoryCandidate":
        if self.action == "correct":
            # 정정은 바뀐 항목만 보내므로 시각만 있고 날짜가 없어도 된다(날짜는 기존 current에서 가져온다).
            if self.kind != "schedule" and (self.changed_fields or self.event_date is not None or self.event_time is not None):
                raise ValueError(f"{self.kind} 기억에는 changed_fields·event_date·event_time을 넣지 않습니다.")
            _check_changed_fields(self.changed_fields, self.event_date, self.event_time)
        else:
            _check_event_date_time(self.kind, self.event_date, self.event_time)
        if self.kind == "schedule" and self.action == "create" and self.event_date is None:
            raise ValueError("schedule 후보에는 event_date가 필요합니다.")
        if self.action in ("cancel", "done") and self.kind != "schedule":
            raise ValueError("cancel·done은 schedule 후보에만 쓸 수 있습니다.")
        if self.action in ("correct", "cancel", "done", "delete") and self.target_event_id is None:
            raise ValueError(f"{self.action} 후보에는 target_event_id가 필요합니다.")
        if self.action == "create" and self.target_event_id is not None:
            raise ValueError("create 후보에는 target_event_id를 넣지 않습니다.")
        if self.changed_fields and self.action != "correct":
            raise ValueError("changed_fields는 correct 후보에만 넣습니다.")
        if self.needs_review and not self.review_reason:
            raise ValueError("needs_review가 true면 review_reason을 적어야 합니다.")
        return self


class ExtractionResult(BaseModel):
    """메시지 하나에 대한 추출 결과 전체."""

    model_config = ConfigDict(extra="forbid")

    user_id: int
    character_id: int
    source_message_id: int = Field(description="근거가 된 사용자 메시지 ID")
    message_at: datetime = Field(description="메시지 발화 시각(시간대 포함). 상대 날짜 해석 기준")
    candidates: list[MemoryCandidate] = Field(default_factory=list)

    @field_validator("message_at")
    @classmethod
    def _tz(cls, value: datetime) -> datetime:
        return _require_timezone(value)


# ---------------------------------------------------------------------------
# 기억 Context: 답변 생성 입력
# ---------------------------------------------------------------------------


class ContextRequest(BaseModel):
    """페르소나 모듈이 기억을 요청할 때 보내는 값."""

    model_config = ConfigDict(extra="forbid")

    user_id: int
    character_id: int
    query: str | None = Field(
        default=None,
        max_length=2000,
        description="현재 사용자 메시지. 관련 기억 선별에 사용. None이면 선제발화용 조회(예정 일정만)",
    )
    max_items: int = Field(default=10, ge=1, le=50, description="facts 최대 개수 (상한이지 목표가 아니다)")
    max_chars: int = Field(
        default=1500,
        ge=100,
        le=8000,
        description="facts의 content 글자 수 합계 상한. event_date 등 다른 필드는 세지 않는다",
    )


class MemoryFact(BaseModel):
    """Context에 담기는 기억 하나. 현재 유효한(current·비삭제) 버전만 온다.

    취소·완료된 일정도 최신 기록이므로 온다. event_state로 구분한다.
    """

    model_config = ConfigDict(extra="forbid")

    event_id: int
    version_id: int = Field(description="선제발화 예약 등에서 최신성 재확인에 쓰는 ID")
    version: int
    kind: MemoryKind
    content: str
    event_date: date | None = Field(default=None, description="일정의 날짜. schedule이면 항상 있다")
    event_time: time | None = Field(
        default=None, description="일정의 시각. None이면 사용자가 시각을 말하지 않은 것. 날짜만 말한다"
    )
    event_state: EventState | None = Field(
        default=None,
        description="scheduled: 예정 / cancelled: 취소됨(예정으로 말하지 않는다) / done: 끝남. schedule이 아니면 None",
    )
    source_message_id: int = Field(description="근거 메시지. 답변에서 출처 확인 가능")
    pending_review: bool = Field(
        default=False,
        description="이 사건에 아직 반영하지 못한 정정·취소·삭제 후보가 있음. 내용이 바뀌었을 수 있으니 단정하지 않는다",
    )

    @model_validator(mode="after")
    def _check_rules(self) -> "MemoryFact":
        _check_event_date_time(self.kind, self.event_date, self.event_time)
        if self.kind == "schedule":
            if self.event_date is None:
                raise ValueError("schedule 기억에는 event_date가 있어야 합니다.")
            if self.event_state is None:
                raise ValueError("schedule 기억에는 event_state가 있어야 합니다.")
        elif self.event_state is not None:
            raise ValueError(f"{self.kind} 기억에는 event_state를 넣지 않습니다.")
        return self

    @field_serializer("event_time", when_used="json")
    def _serialize_time(self, value: time | None) -> str | None:
        return _hhmm(value)


class MemoryContext(BaseModel):
    """기억 모듈의 응답. status로 '기억 없음'과 '검색 실패'를 구분한다."""

    model_config = ConfigDict(extra="forbid")

    status: ContextStatus = Field(
        description=(
            "ok: 관련 기억 있음 / empty: 이번 조회에서 돌려줄 기억 없음(정상. '말한 적 없다'는 뜻이 아님) / "
            "unavailable: 검색 실패(DB 오류 등). 있는지 없는지 모름"
        )
    )
    user_id: int
    character_id: int
    facts: list[MemoryFact] = Field(default_factory=list)
    truncated: bool = Field(
        default=False, description="예산 때문에 관련 기억이 통째로 빠진 것이 하나라도 있는지. 문장을 자른 것이 아니다"
    )
    message: str | None = Field(default=None, description="unavailable일 때 원인 설명")

    @model_validator(mode="after")
    def _check_rules(self) -> "MemoryContext":
        if self.status == "ok" and not self.facts:
            raise ValueError("status가 ok면 facts가 비어 있으면 안 됩니다. 비어 있으면 empty를 쓰세요.")
        if self.status == "empty" and self.facts:
            raise ValueError("status가 empty면 facts가 비어 있어야 합니다.")
        if self.status == "unavailable" and not self.message:
            raise ValueError("status가 unavailable이면 message에 원인을 적어야 합니다.")
        return self


class MemorySearchHit(BaseModel):
    """의미 검색 결과 하나 (S15P31C109-82). 가까운 순으로 정렬돼 온다.

    distance는 코사인 거리(0: 같은 뜻 ~ 2: 반대). 어느 값부터 "무관"으로 볼지(하한)는 -82 분포 측정 뒤 정한다.
    취소·완료된 일정도 current이면 후보에 들어오며 fact.event_state로 구분한다.
    """

    model_config = ConfigDict(extra="forbid")

    fact: MemoryFact
    distance: float = Field(ge=0.0, le=2.0, description="질문 임베딩과의 코사인 거리. 작을수록 가깝다")


# ---------------------------------------------------------------------------
# 기억 저장·조회: /memory/events API (S15P31C109-77)
# ---------------------------------------------------------------------------


class MemoryEventCreate(BaseModel):
    """새 사건 1개와 첫 버전(v1, current)을 저장하는 요청.

    같은 사건인지 판단하지 않는다. 같은 요청을 두 번 보내면 사건이 2개 생긴다.
    기존 사건 확인은 추출 단계(S15P31C109-79), 정정·취소·완료는 S15P31C109-78, 삭제는 -147에서 한다.
    """

    # str_strip_whitespace: 앞뒤 공백을 지운 뒤 길이를 검사한다. "   "는 빈 값으로 거부된다.
    model_config = ConfigDict(extra="forbid", str_strip_whitespace=True)

    user_id: int = Field(gt=0)
    character_id: int = Field(gt=0)
    kind: MemoryKind
    event_key: str = Field(min_length=1, max_length=100, description="후보 검색용 힌트. 사건 확정 근거가 아니다")
    content: str = Field(min_length=1, max_length=500, description="자연어 사실")
    event_date: date | None = Field(
        default=None, description="schedule이면 필수, 그 외에는 넣지 않는다. 서비스 시간대 벽시계 날짜"
    )
    event_time: time | None = Field(default=None, description="사용자가 시각을 말했을 때만. 날짜만 알면 비운다")
    evidence: list[EvidenceItem] | None = Field(default=None, description="근거 발화 (역할: 인용)")
    source_message_id: int = Field(gt=0, description="근거가 된 사용자 메시지 ID")

    @model_validator(mode="after")
    def _check_rules(self) -> "MemoryEventCreate":
        _check_event_date_time(self.kind, self.event_date, self.event_time)
        if self.kind == "schedule" and self.event_date is None:
            raise ValueError("schedule 기억에는 event_date가 필요합니다.")
        return self


ChangeAction = Literal["correct", "cancel", "done"]
ChangeOutcome = Literal["applied", "stale", "already_applied", "held"]


class MemoryEventChange(BaseModel):
    """기존 사건 하나에 정정·취소·완료를 적용하는 요청 (S15P31C109-78). 삭제는 -147.

    대상 사건은 주소의 event_id다. 어느 사건인지 고르는 일(후보 5건 안에서 ID 선택)은
    추출 단계(-79)가 하고, 여기서는 그 ID가 이 사용자·캐릭터 소유인지만 확인한다.

    정정(correct)의 규칙 (A안, 전략 §4.3 "changed_fields 밖의 값은 기존 current에서 가져옴"):
    - content는 항상 새 "지금 상태" 문장이라 필수다.
    - changed_fields에 바뀐 날짜·시각 항목만 적는다. 125 "21일로 바뀌었어, 시간은 그대로"는
      changed_fields=["event_date"], event_date=10-21이고 event_time은 비워 둔다 → 서버가 14:00을 가져온다.
    - 목록에 event_time을 넣고 값을 비우면 "시각 없음"으로 바꾼다("시간이 아직 안 정해졌대").
      그래서 "안 바뀜"(목록 밖)과 "지움"(목록 안, 값 없음)을 구분할 수 있다.
    - 취향·사실처럼 날짜가 없는 기억은 changed_fields를 비운다.
    취소·완료(cancel·done)는 event_state만 바뀐다. content가 None이면 기존 문장을 둔다(회사·시각을 보존해 회상에 쓴다).

    보류(S15P31C109-148): 추출이 대상을 특정하지 못했거나 확신이 낮으면 needs_review=true로 보낸다.
    서버는 적용하지 않고 사건에 pending_review 표시만 켠 뒤 outcome=held로 답한다.
    """

    model_config = ConfigDict(extra="forbid", str_strip_whitespace=True)

    user_id: int = Field(gt=0)
    character_id: int = Field(gt=0)
    action: ChangeAction = Field(description="correct: 내용·날짜·시각 정정 / cancel: 일정 취소 / done: 일정 끝남")
    content: str | None = Field(
        default=None, min_length=1, max_length=500, description="새 '지금 상태' 문장. correct면 필수, cancel·done은 생략 가능"
    )
    changed_fields: list[ChangedField] = Field(
        default_factory=list, description="correct에서 바뀐 날짜·시각 항목. 목록 밖의 값은 기존 current에서 가져온다"
    )
    event_date: date | None = Field(default=None, description="changed_fields에 event_date가 있을 때의 새 날짜")
    event_time: time | None = Field(
        default=None, description="changed_fields에 event_time이 있을 때의 새 시각. 목록에 있는데 None이면 '시각 없음'으로"
    )
    evidence: list[EvidenceItem] | None = Field(default=None, description="이 변경의 근거 발화")
    source_message_id: int = Field(gt=0, description="이 변경을 말한 사용자 메시지 ID. 순서 검사 기준")
    needs_review: bool = Field(
        default=False, description="대상 사건이 모호하거나 확신이 낮아 적용하지 않고 보류. 사건에 pending_review 표시만 켠다"
    )
    review_reason: str | None = Field(default=None, max_length=300, description="보류 이유. needs_review면 필수")

    @model_validator(mode="after")
    def _check_rules(self) -> "MemoryEventChange":
        if self.action == "correct":
            if self.content is None:
                raise ValueError("correct에는 content가 필요합니다.")
            _check_changed_fields(self.changed_fields, self.event_date, self.event_time)
        elif self.changed_fields or self.event_date is not None or self.event_time is not None:
            raise ValueError(f"{self.action}에는 changed_fields·event_date·event_time을 넣지 않습니다. 상태만 바뀝니다.")
        if self.needs_review and not self.review_reason:
            raise ValueError("needs_review가 true면 review_reason을 적어야 합니다.")
        return self


class MemoryChangeResult(BaseModel):
    """변경 요청의 결과. 적용하지 않은 경우도 오류가 아니라 outcome으로 알린다.

    - applied: 새 버전을 만들었다.
    - stale: 이 사건에 더 나중 메시지가 이미 반영돼 있어 적용하지 않았다(늦게 도착한 결과).
    - already_applied: 같은 메시지로 만든 버전이 이미 있다(재처리). 아무것도 바꾸지 않았다.
    - held: 적용하지 않고 보류했다. 사건에 pending_review 표시가 켜졌고 review_reason에 이유가 있다.
      마지막 반영 메시지는 갱신하지 않으므로, 확인 뒤 같은 메시지로 다시 보내면 적용된다. (S15P31C109-148)
    fact는 처리 뒤의 current 버전이다. held면 pending_review=true로 온다.
    """

    model_config = ConfigDict(extra="forbid")

    outcome: ChangeOutcome
    fact: MemoryFact
    review_reason: str | None = Field(default=None, description="held일 때 보류 이유. 그 외 None")

    @model_validator(mode="after")
    def _check_rules(self) -> "MemoryChangeResult":
        if (self.outcome == "held") != (self.review_reason is not None):
            raise ValueError("held면 review_reason이 있어야 하고, 아니면 없어야 합니다.")
        return self


DeleteOutcome = Literal["deleted", "stale"]


class MemoryDeleteResult(BaseModel):
    """"잊어줘" 삭제의 결과 (S15P31C109-147). 요청은 본문 없이 주소·쿼리로 받는다.

    - deleted: 사건에 deleted_at을 적고 모든 버전의 content·evidence를 비웠다. 행은 뼈대로 남는다.
    - stale: 이 사건에 더 나중 메시지가 이미 반영돼 있어 지우지 않았다. 사용자가 나중에 다시 말한 것은
      새 동의로 보기 때문이다(전략 §5.5). 그 뒤 다시 "잊어줘"가 오면 그때 지운다.
    이미 지운 사건·남의 사건·없는 사건은 결과가 아니라 404다.
    """

    model_config = ConfigDict(extra="forbid")

    outcome: DeleteOutcome
    event_id: int
    deleted_at: datetime | None = Field(default=None, description="지운 시각(설정 시간대). stale이면 None")
    versions_cleared: int = Field(ge=0, description="content·evidence를 비운 버전 수. stale이면 0")


class MemoryEventList(BaseModel):
    """사용자·캐릭터별 활성 기억 목록. 삭제된 사건과 superseded 버전은 빠진다.

    취소·완료된 일정은 current 버전으로 남아 있으므로 포함된다(event_state로 구분).
    """

    model_config = ConfigDict(extra="forbid")

    user_id: int
    character_id: int
    facts: list[MemoryFact] = Field(default_factory=list)


class MemorySchedules(BaseModel):
    """선제발화 계획용 예정 일정 목록 (S15P31C109-81). 배치가 SCHEDULE 트리거 계획을 세울 때 쓴다.

    current·scheduled·삭제 안 된 일정만, 날짜 → 시각(없음이 먼저) 순. 취소·완료된 일정은 없다. 없으면 빈 목록(200)이다.
    """

    model_config = ConfigDict(extra="forbid")

    user_id: int
    character_id: int
    from_date: date = Field(description="조회 기간 시작(포함). 기본은 서비스 시간대의 오늘")
    to_date: date = Field(description="조회 기간 끝(포함). 기본은 시작 + 7일")
    facts: list[MemoryFact] = Field(default_factory=list, description="version_id는 발화 직전 최신성 재확인에 쓴다")


class ProactiveCheck(BaseModel):
    """선제발화 직전 확인 결과 (S15P31C109-81, 전략 §6.4). /proactive(-305)가 생성 전에 부른다.

    ready일 때만 facts가 올 수 있다(시간 창의 예정 일정. 없으면 빈 목록이어도 ready). 나머지 상태는 facts가 비어 있고
    reason에 이유가 있다. hold·stale·unavailable이면 /proactive는 SKIP으로 답한다.
    """

    model_config = ConfigDict(extra="forbid")

    status: ProactiveStatus
    reason: str | None = Field(default=None, description="ready가 아닐 때 이유. SKIP의 reason으로 그대로 써도 된다")
    user_id: int
    character_id: int
    facts: list[MemoryFact] = Field(default_factory=list, description="프롬프트에 넣을 예정 일정(선제발화 경로 조회 결과)")
    unfinished_jobs: bool = Field(description="같은 범위에 done이 아닌 기억 작업이 있는가")
    pending_review: bool = Field(description="같은 범위에 보류 중인 사건이 있는가")
    version_fresh: bool | None = Field(default=None, description="version_id를 줬을 때만. 아직 current·scheduled인가")
    checked_at: datetime = Field(description="확인 시각(시간대 포함). 이 뒤에 들어온 메시지는 반영되지 않았다")


class MemoryVersionItem(BaseModel):
    """사건 이력의 버전 하나."""

    model_config = ConfigDict(extra="forbid")

    version_id: int
    version: int
    content: str
    event_date: date | None = None
    event_time: time | None = None
    version_status: VersionStatus
    event_state: EventState | None = None
    evidence: list[EvidenceItem] | None = None
    source_message_id: int
    created_at: datetime

    @field_serializer("event_time", when_used="json")
    def _serialize_time(self, value: time | None) -> str | None:
        return _hhmm(value)


class MemoryEventHistory(BaseModel):
    """사건 하나의 전체 버전 이력 (version 오름차순). 삭제된 사건은 조회되지 않는다."""

    model_config = ConfigDict(extra="forbid")

    event_id: int
    user_id: int
    character_id: int
    kind: MemoryKind
    event_key: str
    pending_review: bool = False
    versions: list[MemoryVersionItem]


# ---------------------------------------------------------------------------
# 기억 추출: 입력과 보고 (S15P31C109-79)
# ---------------------------------------------------------------------------
#
# 추출은 "메시지 하나 → 기억 후보 목록"이다. 적용(저장·정정·삭제)은 하지 않고 결과만 돌려준다(전략 §4, §11).
# 입력 원문은 요청에 실려 온다. FastAPI는 public 스키마를 읽지 않으므로 메시지 번호만 받아서는 원문을 볼 수 없다.
# 보고(ExtractionReport)는 워커가 jobs.result에 그대로 적을 수 있는 모양이다. 어느 단계에서 멈췄는지,
# LLM에 무엇을 보여 줬는지, 무엇을 거부했는지, 호출 수·토큰·지연이 얼마였는지를 남긴다(완료 기준).

ExtractionStage = Literal["rule", "gate", "extract"]
LlmStage = Literal["gate", "extract", "embedding"]


class SourceMessage(BaseModel):
    """추출 대상인 현재 사용자 메시지. 상대 날짜("다음 주 금요일")는 at을 기준으로 푼다."""

    model_config = ConfigDict(extra="forbid", str_strip_whitespace=True)

    message_id: int = Field(gt=0, description="public.messages.id. 후보의 source_message_id가 된다")
    text: str = Field(min_length=1, max_length=4000, description="사용자 메시지 원문")
    at: datetime = Field(description="발화 시각(시간대 포함). 지금 시각이자 상대 날짜 해석 기준")

    @field_validator("at")
    @classmethod
    def _tz(cls, value: datetime) -> datetime:
        return _require_timezone(value)


class RecentMessage(BaseModel):
    """직전 1~2턴의 발화 하나. 오래된 것부터 순서대로 넣는다.

    캐릭터(assistant) 발화는 evidence에만 들어가고, 그것만으로 사건을 만들지 않는다(전략 §4.3).
    """

    model_config = ConfigDict(extra="forbid", str_strip_whitespace=True)

    role: EvidenceRole
    text: str = Field(min_length=1, max_length=4000)
    message_id: int | None = Field(default=None, gt=0, description="있으면 현재 메시지보다 작아야 한다")


class ExtractionInput(BaseModel):
    """추출 한 번의 입력. 직전 턴 수는 미확정이라 상한(발화 4개 = 2턴)만 둔다."""

    model_config = ConfigDict(extra="forbid")

    user_id: int = Field(gt=0)
    character_id: int = Field(gt=0)
    message: SourceMessage
    recent: list[RecentMessage] = Field(
        default_factory=list, max_length=4, description="직전 1~2턴. 요청의 20턴에서 꺼낸다. 오래된 것부터"
    )

    @model_validator(mode="after")
    def _check_order(self) -> "ExtractionInput":
        for item in self.recent:
            if item.message_id is not None and item.message_id >= self.message.message_id:
                raise ValueError("recent의 message_id는 현재 메시지보다 작아야 합니다. 직전 발화만 넣으세요.")
        return self


class GateVerdict(BaseModel):
    """1단계 게이트 판정. 재현율 우선이라 '확실히 없음'일 때만 has_memory=False다. raw는 평가용 원문."""

    model_config = ConfigDict(extra="forbid")

    has_memory: bool
    raw: str = Field(max_length=200, description="모델이 돌려준 원문. 놓침 비율을 잴 때 쓴다")


class RejectedCandidate(BaseModel):
    """서버 검증(전략 §4.3)에서 거부한 후보. 적용하지 않고 이유만 남긴다."""

    model_config = ConfigDict(extra="forbid")

    reason: str = Field(max_length=300)
    raw: dict = Field(description="LLM이 돌려준 후보 원문(JSON). 프롬프트를 고칠 때 본다")


class LlmCallUsage(BaseModel):
    """외부 호출 한 번의 기록. 완료 기준의 '호출 수·토큰·지연·실패 사례'."""

    model_config = ConfigDict(extra="forbid")

    stage: LlmStage
    model: str | None = None
    prompt_tokens: int | None = Field(default=None, ge=0)
    completion_tokens: int | None = Field(default=None, ge=0)
    elapsed_ms: int = Field(ge=0)
    ok: bool = True
    error: str | None = Field(default=None, max_length=300, description="실패했을 때 분류. 키·원문은 넣지 않는다")


class ExtractionReport(BaseModel):
    """추출 한 번의 결과 전체. result.candidates가 검증을 통과한 후보(보류 포함)다.

    stage는 어디까지 갔는지다.
    - rule: 0단계 규칙에서 멈춤(감탄·웃음·이모지뿐이고 보류 없음). LLM 호출 0회
    - gate: 1단계 게이트가 "기억할 것 없음". 본 추출 안 함
    - extract: 본 추출까지 감. 후보가 0개일 수도 있다("저장할 것 없음"도 정상)
    """

    model_config = ConfigDict(extra="forbid")

    result: ExtractionResult
    stage: ExtractionStage
    gate: GateVerdict | None = None
    presented_event_ids: list[int] = Field(
        default_factory=list, description="본 추출 때 LLM에 보여 준 후보 사건 ID. target_event_id는 이 안에서만 허용"
    )
    rejected: list[RejectedCandidate] = Field(default_factory=list)
    adjusted: list[str] = Field(
        default_factory=list, description="서버가 거부하는 대신 모양을 바꿔 받은 후보의 설명(-332). 예: 날짜 없는 일정 → 사실"
    )
    usage: list[LlmCallUsage] = Field(default_factory=list)

    @model_validator(mode="after")
    def _check_rules(self) -> "ExtractionReport":
        if self.stage == "rule":
            if self.gate is not None or self.result.candidates or self.rejected or self.presented_event_ids:
                raise ValueError("stage가 rule이면 게이트·후보·거부·제시 목록이 모두 비어 있어야 합니다.")
        elif self.stage == "gate":
            if self.gate is None or self.gate.has_memory:
                raise ValueError("stage가 gate면 게이트 판정이 '없음'이어야 합니다.")
            if self.result.candidates or self.rejected:
                raise ValueError("게이트에서 멈췄는데 후보가 있을 수 없습니다.")
        else:
            if self.gate is None or not self.gate.has_memory:
                raise ValueError("본 추출까지 갔다면 게이트 판정이 '있음'이어야 합니다.")
        if len(set(self.presented_event_ids)) != len(self.presented_event_ids):
            raise ValueError("presented_event_ids에 같은 사건이 두 번 있습니다.")
        for candidate in self.result.candidates:
            if candidate.target_event_id is not None and candidate.target_event_id not in self.presented_event_ids:
                raise ValueError("후보의 target_event_id가 LLM에 보여 준 사건 목록 밖입니다.")
        return self
