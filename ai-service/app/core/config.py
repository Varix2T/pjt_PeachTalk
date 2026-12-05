"""환경변수(.env) 기반 설정.

실제 값은 .env 파일에 두고 git에 올리지 않는다. 필요한 항목은 .env.example 참고.
"""

from functools import lru_cache
from zoneinfo import ZoneInfo, ZoneInfoNotFoundError

from pydantic import Field, SecretStr, field_validator
from pydantic_settings import BaseSettings, SettingsConfigDict


class Settings(BaseSettings):
    model_config = SettingsConfigDict(
        env_file=".env",
        env_file_encoding="utf-8",
        extra="ignore",
    )

    # 실행 환경: local / dev / prod
    app_env: str = "local"

    # DB 연결 문자열. 없으면 서버는 뜨되 DB 기능만 503을 낸다.
    # 예: postgresql+psycopg://peachtalk:peachtalk@127.0.0.1:5432/peachtalk
    database_url: str | None = None

    # 외부 LLM(GMS) 호출 정보. 모델 호출 공통 모듈에서 사용한다.
    # SecretStr은 로그나 오류 메시지에 값이 찍히지 않게 가려 준다.
    gms_api_key: SecretStr | None = None
    gms_base_url: str | None = None

    # 기억 문장 임베딩(S15P31C109-82). GMS의 OpenAI 호환 /embeddings를 쓰고 키는 gms_api_key를 같이 쓴다.
    # 모델을 바꾸면 저장된 벡터와 비교할 수 없어 전부 다시 만들어야 한다. 답변 생성 모델(GMS_MODEL)과는 독립이다.
    embedding_model: str = "text-embedding-3-small"
    # 전체 주소. 비우면 gms_base_url 뒤에 /embeddings를 붙인다.
    embedding_url: str | None = None
    # 임베딩 호출 시간 상한(초). -265 실측(eval/results/memory-latency-paths-2026-11-09.md)에서 질문 임베딩은 중앙값 0.5초,
    # 관측 최댓값 1.37초였다. 15초면 GMS 무응답 장애 때 채팅마다 15초를 기다린 뒤에야 최근 언급순으로 내려가므로 5초로 둔다(-306).
    embedding_timeout_seconds: float = 5.0
    # 임베딩 차단기(-306): 연속 실패가 이 횟수에 이르면 open_seconds 동안 임베딩을 부르지 않고 바로 실패 처리한다(조회는 최근 언급순,
    # 저장은 벡터 없이). 시간이 지나면 한 번 시도해(반열림) 성공하면 닫힌다. 0이면 차단기를 쓰지 않는다.
    embedding_breaker_failures: int = 3
    embedding_breaker_open_seconds: float = 60.0
    # 의미 검색 하한(코사인 거리). 이보다 먼 기억은 "무관"으로 보고 후보에서 뺀다. 조회 깔때기(-80)가 쓴다.
    # 2026-10-30 개발용 측정(eval/results/embedding-distance-2026-10-30.md)에서 관련 63%·무관 2.3%가 남는 지점. 제안값이며 운영 데이터로 다시 잰다.
    memory_search_max_distance: float = 0.70
    # 가장 가까운 이 수만큼은 하한 밖이어도 후보에 넣는다(S15P31C109-369). 0이면 끔(-369 이전 동작).
    # 기억이 11건을 넘는 순간 정답 기억이 하한에 걸려 빠지던 것을 줄인다. 확인용 세트(기억 29건·질문 30개)에서
    # 답변 통과가 0(끔) 21/30 → 3 25/30이었고 잃은 질문은 없었다(eval/results/retrieval-rule-2026-11-12.md).
    # 하한을 아예 없애려면 MEMORY_SEARCH_MAX_DISTANCE=2.0(코사인 거리의 최댓값). 같은 세트에서 25/30이지만 일정을 통째로 묻는 질문 2개를 잃었다.
    memory_search_guarantee: int = Field(default=3, ge=0, le=30)

    # 응답 뒤 기억 추출 워커(S15P31C109-229). 켜면 FastAPI 프로세스 안에서 주기적으로 memory_jobs를 집어 처리한다.
    # 별도 프로세스로 띄우려면 끄고 `python -m app.memory.jobs`로 실행한다(실행 형태는 인프라와 합의 전, 전략 §12).
    memory_worker_enabled: bool = False
    memory_worker_interval_seconds: float = 2.0
    # 워커가 작업을 잡고 있는 기한. 지나면 다른 워커가 회수한다. 추출 호출(게이트+임베딩+추출) 최대 시간보다 길게.
    memory_job_lease_seconds: int = 120
    # 실패 재시도 횟수와 대기(시도 횟수에 비례). 초과하면 failed이고 같은 사용자×캐릭터의 뒤 작업은 대기한다.
    memory_job_max_attempts: int = 3
    memory_job_retry_base_seconds: int = 30
    # registered에 머문 작업을 queued로 회수하는 기준. 답변 생성이 실패하면 queued 전환이 없어 이 시간만큼 멈추고,
    # 같은 대화의 뒤 작업도 함께 기다린다. /chat 전체 제한(25초)보다 길고 저장 지연 한도(240초, 20턴 소요 시간)보다
    # 짧아야 한다. 600 → 60초(S15P31C109-356, 근거 eval/results/memory-delay-budget-2026-11-11.md).
    memory_job_registered_timeout_seconds: int = 60
    # 끝난 작업 기록 정리(S15P31C109-393, app/memory/job_cleanup.py). 기억 워커가 시작할 때와 그 뒤 주기마다 돌린다.
    # done이 된 지 이 일수가 지난 행은 지운다. 0이면 지우지 않는다. 지우면 그 작업의 처리 기록(게이트 판정 등)도 사라지므로
    # 운영 기록으로 하는 측정(-390 게이트 놓침)에 필요한 기간보다 길게 둔다.
    memory_job_done_retention_days: int = Field(default=90, ge=0)
    # failed가 된 지 이 일수가 지난 행은 원문 사본(payload)만 비운다(행·result는 남김). 0이면 비우지 않는다.
    # 비운 작업은 다시 처리할 수 없다. 원문의 영구 보관처는 public.messages다(-264 제안).
    memory_job_failed_payload_days: int = Field(default=30, ge=0)
    memory_job_cleanup_interval_seconds: float = Field(default=3600.0, gt=0)
    # 한 번에 지우는 건수와 한 번 실행의 묶음 수. 남은 것은 다음 주기가 이어서 한다(기본값이면 시간당 최대 2만 건).
    memory_job_cleanup_batch: int = Field(default=1000, ge=1)
    memory_job_cleanup_max_batches: int = Field(default=20, ge=1)

    # 답변 전 기억 구간(작업 등록·기억 조회) 소요 시간 기록 파일(JSONL, S15P31C109-238). 비우면 로그만 남긴다.
    # 지연 측정을 할 때만 켠다. 집계는 `python eval/memory_timing_report.py <파일>`.
    memory_timing_file: str | None = None

    # API 응답의 시각을 표시할 시간대 (IANA 이름). DB에는 시간대와 함께 저장되고,
    # 응답 직전에 이 시간대로 바꿔 내보낸다. 같은 순간이라도 "05:00Z"를 LLM이
    # 새벽 5시로 읽는 실수를 막기 위해서다.
    app_timezone: str = "Asia/Seoul"

    @field_validator("app_timezone")
    @classmethod
    def _known_timezone(cls, value: str) -> str:
        # 오타가 있으면 첫 요청이 아니라 서버 시작 시점에 바로 실패하게 한다.
        try:
            ZoneInfo(value)
        except (ZoneInfoNotFoundError, ValueError) as exc:
            raise ValueError(f"알 수 없는 시간대입니다: {value!r}. 예: Asia/Seoul") from exc
        return value

    @property
    def tz(self) -> ZoneInfo:
        return ZoneInfo(self.app_timezone)


@lru_cache
def get_settings() -> Settings:
    """설정을 한 번만 읽어 재사용한다."""
    return Settings()
