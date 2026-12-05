"""장기기억 테이블.

- memory_events: 사건 1개 = 행 1개. 누구(user)·어느 캐릭터·어떤 종류·어떤 사건인지.
- memory_versions: 사건의 변화 1번 = 행 1개. 내용·날짜·시각·상태·근거 메시지·근거 발화.

규칙 (자세한 내용은 docs/memory-schema.md v3. 설계 기준은 docs/memory-strategy.md)
- 기억이 바뀌면 새 버전을 추가하고 이전 current 버전은 superseded로 바꾼다. 행을 지우지 않는다.
- 버전 상태는 두 축이다. version_status(current/superseded)는 "이 사건의 최신 기록인가",
  event_state(scheduled/cancelled/done)는 "그 일이 어떻게 됐나"이며 schedule에만 값이 있다.
- 한 사건에 current 버전은 최대 하나다(부분 유니크 인덱스로 DB가 보장). "반드시 하나"는 코드가 지킨다.
  취소·완료도 상태가 바뀐 새 current 버전이다. 그래서 취소된 일정도 "취소했었나?"에 회상할 수 있다.
- 일정의 날짜·시각은 event_date(DATE) + event_time(TIME)이고, 시간대 없는 서비스 시간대의 벽시계 값이다.
  시각을 말하지 않은 일정은 event_time이 NULL이다. 시각만 있고 날짜가 없는 일정은 DB 제약이 막는다.
- 사건의 확정 식별자는 memory_events.id다. event_key는 후보를 찾는 힌트일 뿐 유일하지 않다.
- 같은 사건·같은 근거 메시지의 버전은 하나뿐이다. 재처리는 아무 변경 없이 끝난다.
- last_source_message_id: 이 사건에 마지막으로 반영한 메시지. 취소·삭제 뒤에도 남아
  더 오래된 메시지의 늦은 반영을 거부하는 기준이 된다.
- 사용자가 잊어 달라고 하면 memory_events.deleted_at에 시각을 적고 모든 버전의 내용을 비운다(S15P31C109-147).
  행은 뼈대로 남겨 같은 메시지 재처리가 사건을 되살리지 못하게 한다.
- user_id·character_id·source_message_id는 public 스키마(Spring)의 ID를 가리키지만
  외래키는 걸지 않는다. 테이블 소유가 다르고 FastAPI는 public을 읽지 않기 때문이다.

- embedding·embedding_model은 content의 의미 검색용 벡터와 그 벡터를 만든 모델 이름(S15P31C109-82). 함께 있거나 함께 비어 있다.
  삭제되면 content·evidence와 같이 비운다. 벡터를 못 만든 행은 NULL로 두고 의미 검색에서 건너뛴다.

- memory_jobs(S15P31C109-229): 응답 뒤 처리할 작업 1개 = 행 1개. payload에 원문 임시 사본, result에 처리 결과.
  (user_id, character_id, source_message_id)당 하나. 상태는 registered → queued → running → done, 실패는 retry/failed.
  사건과 외래키는 없다. 자세한 규칙은 app/memory/jobs.py와 전략 §2·§5.4.

마이그레이션: 0002(최초) + 0003(v3 열) + 0004(임베딩 열) + 0005(memory_jobs).
"""

from datetime import date, datetime, time

from sqlalchemy import (
    BigInteger,
    Boolean,
    CheckConstraint,
    Date,
    DateTime,
    ForeignKey,
    Index,
    Integer,
    Text,
    Time,
    UniqueConstraint,
    func,
)
from pgvector.sqlalchemy import Vector
from sqlalchemy.dialects.postgresql import JSONB
from sqlalchemy.orm import Mapped, mapped_column, relationship

from app.core.models import AI_SCHEMA, Base

MEMORY_KINDS = ("schedule", "preference", "fact", "episode")
VERSION_STATUSES = ("current", "superseded")
EVENT_STATES = ("scheduled", "cancelled", "done")
JOB_STATUSES = ("registered", "queued", "running", "retry", "done", "failed")
# 임베딩 벡터 길이. GMS text-embedding-3-small 기준. 바꾸려면 마이그레이션(열 크기)과 저장된 벡터 재생성이 필요하다.
# alembic/versions/0004_memory_embedding_columns.py의 값과 같아야 한다.
EMBEDDING_DIMENSIONS = 1536


class MemoryEvent(Base):
    __tablename__ = "memory_events"
    __table_args__ = (
        CheckConstraint(f"kind IN {MEMORY_KINDS}", name="ck_memory_events_kind"),
        # event_key는 유일하지 않다. 같은 키의 사건이 여럿일 수 있고(1차·2차 면접),
        # 같은 사건인지의 판단은 코드가 id 기준으로 한다. 후보 검색용 인덱스만 둔다.
        Index("ix_memory_events_key", "user_id", "character_id", "event_key"),
        Index("ix_memory_events_owner", "user_id", "character_id"),
    )

    id: Mapped[int] = mapped_column(BigInteger, primary_key=True, autoincrement=True)
    user_id: Mapped[int] = mapped_column(BigInteger, nullable=False)
    character_id: Mapped[int] = mapped_column(BigInteger, nullable=False)
    kind: Mapped[str] = mapped_column(Text, nullable=False)
    event_key: Mapped[str] = mapped_column(Text, nullable=False)
    # 사용자가 잊어 달라고 한 시각. 값이 있으면 삭제된 사건이다. 조회는 항상 IS NULL 조건을 건다.
    deleted_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True), nullable=True)
    # 이 사건을 대상으로 한 정정·취소·삭제 후보가 보류 중이면 true. 조회 때 "확인 중"으로 전달한다.
    pending_review: Mapped[bool] = mapped_column(Boolean, nullable=False, server_default="false")
    # 이 사건에 마지막으로 반영한 사용자 메시지. 정정·취소·완료·삭제 모두 갱신한다.
    last_source_message_id: Mapped[int | None] = mapped_column(BigInteger, nullable=True)
    created_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), nullable=False, server_default=func.now()
    )

    versions: Mapped[list["MemoryVersion"]] = relationship(
        back_populates="event", order_by="MemoryVersion.version"
    )


class MemoryVersion(Base):
    __tablename__ = "memory_versions"
    __table_args__ = (
        CheckConstraint(
            f"version_status IN {VERSION_STATUSES}", name="ck_memory_versions_version_status"
        ),
        CheckConstraint(
            f"event_state IS NULL OR event_state IN {EVENT_STATES}",
            name="ck_memory_versions_event_state",
        ),
        # 시각만 있고 날짜가 없는 일정은 없다.
        CheckConstraint(
            "event_time IS NULL OR event_date IS NOT NULL",
            name="ck_memory_versions_event_time_needs_date",
        ),
        # 벡터와 모델 이름은 함께 있거나 함께 비어 있다.
        CheckConstraint(
            "(embedding IS NULL) = (embedding_model IS NULL)",
            name="ck_memory_versions_embedding_pair",
        ),
        UniqueConstraint("event_id", "version", name="uq_memory_versions_event_version"),
        # 같은 사건·같은 근거 메시지의 버전은 하나뿐이다. 같은 메시지 재처리를 막는다.
        UniqueConstraint("event_id", "source_message_id", name="uq_memory_versions_event_source"),
        # 한 사건에 current 버전은 최대 하나다.
        Index(
            "ux_memory_versions_current",
            "event_id",
            unique=True,
            postgresql_where="version_status = 'current'",
        ),
        # 시간 창 조회(예정 일정, 지난 1일~앞으로 7일)용.
        Index("ix_memory_versions_event_date", "event_date"),
    )

    id: Mapped[int] = mapped_column(BigInteger, primary_key=True, autoincrement=True)
    event_id: Mapped[int] = mapped_column(
        BigInteger, ForeignKey(f"{AI_SCHEMA}.memory_events.id", ondelete="CASCADE"), nullable=False
    )
    version: Mapped[int] = mapped_column(Integer, nullable=False)
    # 자연어 사실. 3인칭 한 문장, 지금 상태만. 삭제되면 비운다.
    content: Mapped[str] = mapped_column(Text, nullable=False)
    # 일정(schedule)일 때만 값이 있다. 시간대 없는 서비스 시간대 벽시계 값.
    event_date: Mapped[date | None] = mapped_column(Date, nullable=True)
    # 사용자가 시각을 말했을 때만. 날짜만 아는 일정은 NULL.
    event_time: Mapped[time | None] = mapped_column(Time, nullable=True)
    # "이 사건의 최신 기록인가": current / superseded
    version_status: Mapped[str] = mapped_column(Text, nullable=False)
    # "그 일이 어떻게 됐나": scheduled / cancelled / done. schedule이 아니면 NULL.
    event_state: Mapped[str | None] = mapped_column(Text, nullable=True)
    # 이 버전의 근거가 된 사용자 메시지 (public.messages.id, BIGINT). 항상 사용자 메시지.
    source_message_id: Mapped[int] = mapped_column(BigInteger, nullable=False)
    # content를 뒷받침하는 발화 목록 [{"role": "user"|"assistant", "quote": "..."}]. 삭제되면 비운다.
    evidence: Mapped[list[dict[str, str]] | None] = mapped_column(JSONB, nullable=True)
    # content의 임베딩(의미 검색용)과 그 벡터를 만든 모델 이름. 못 만들었거나 삭제되면 둘 다 NULL.
    embedding: Mapped[list[float] | None] = mapped_column(Vector(EMBEDDING_DIMENSIONS), nullable=True)
    embedding_model: Mapped[str | None] = mapped_column(Text, nullable=True)
    created_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), nullable=False, server_default=func.now()
    )

    event: Mapped[MemoryEvent] = relationship(back_populates="versions")


class MemoryJob(Base):
    __tablename__ = "memory_jobs"
    __table_args__ = (
        CheckConstraint(f"status IN {JOB_STATUSES}", name="ck_memory_jobs_status"),
        # Spring이 같은 메시지를 다시 보내도(-119 타임아웃 재시도) 작업은 하나다.
        UniqueConstraint("user_id", "character_id", "source_message_id", name="uq_memory_jobs_scope_message"),
        Index("ix_memory_jobs_claim", "status", "created_at"),
        Index("ix_memory_jobs_scope", "user_id", "character_id", "source_message_id"),
    )

    id: Mapped[int] = mapped_column(BigInteger, primary_key=True, autoincrement=True)
    # 요청 식별자. -119의 clientMessageId를 그대로 쓰는 안(-85 미확정)이라 비울 수 있다.
    request_id: Mapped[str | None] = mapped_column(Text, nullable=True)
    user_id: Mapped[int] = mapped_column(BigInteger, nullable=False)
    character_id: Mapped[int] = mapped_column(BigInteger, nullable=False)
    source_message_id: Mapped[int] = mapped_column(BigInteger, nullable=False)
    # 원문 임시 사본(ExtractionInput JSON). done이 되면 NULL. retry·failed는 유지.
    payload: Mapped[dict | None] = mapped_column(JSONB, nullable=True)
    # 처리 결과(게이트 판정·적용 결과·거부·보류·호출 기록). 보류 내용은 다음 조회·추출이 읽는다.
    result: Mapped[dict | None] = mapped_column(JSONB, nullable=True)
    status: Mapped[str] = mapped_column(Text, nullable=False, server_default="registered")
    attempts: Mapped[int] = mapped_column(Integer, nullable=False, server_default="0")
    # 워커가 잡고 있는 기한. 지나면 다른 워커가 회수한다.
    lease_until: Mapped[datetime | None] = mapped_column(DateTime(timezone=True), nullable=True)
    # 이 시각 뒤에 재시도. 없으면 같은 작업을 즉시 연달아 실패시켜 failed로 만든다(전략 §9 보완 4).
    next_retry_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True), nullable=True)
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), nullable=False, server_default=func.now())
    updated_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), nullable=False, server_default=func.now())
