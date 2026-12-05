# PeachTalk AI Service

장기기억·페르소나·가드레일 등 AI 기능을 제공하는 FastAPI 서버다.

- 관련 Jira: [S15P31C109-28](https://ssafy.atlassian.net/browse/S15P31C109-28) 실행 환경, [S15P31C109-29](https://ssafy.atlassian.net/browse/S15P31C109-29) 구조·공통 설정, [S15P31C109-30](https://ssafy.atlassian.net/browse/S15P31C109-30) DB 연결
- 현재 범위: 모듈 구조, 공통 설정, 공통 오류 형식, 자동 테스트, PostgreSQL·pgvector 연결, Alembic 마이그레이션
- Docker 실행 구성은 [인프라 실행 안내](../infra/README.md), [AI Dockerfile](../infra/docker/ai/Dockerfile), [로컬 Compose](../infra/compose.local.yaml)에서 관리한다. 서버 구성·AI 기동 검증은 168·170번에서 진행하며 로컬 기동과 실제 기능 연동 성공은 구분한다.

## 구조

```text
ai-service/
├── main.py                 입구. 설정 읽기, 오류 규칙 등록, 모듈 라우터 연결
├── .env.example            필요한 설정 변수 견본 (.env로 복사해 사용)
├── requirements.txt        실행용 의존성
├── requirements-dev.txt    개발·테스트용 의존성
├── pytest.ini              테스트 설정
├── alembic.ini             마이그레이션 설정 (DB 주소는 .env에서 읽음)
├── alembic/
│   ├── env.py              마이그레이션 실행 환경 (ai 스키마만 다룸)
│   └── versions/           DB 변경 이력 파일
├── app/
│   ├── core/               공통 (담당: 윤성용)
│   │   ├── config.py       .env 기반 설정
│   │   ├── errors.py       공통 오류 응답 형식
│   │   ├── db.py           DB 엔진·세션·연결 확인
│   │   └── models.py       SQLAlchemy Base (모든 테이블은 ai 스키마)
│   ├── memory/             장기기억 (담당: 윤성용)      /memory/...
│   │   ├── models.py       memory_events·memory_versions·memory_jobs 테이블 (설계: docs/memory-schema.md)
│   │   ├── schemas.py      기억 후보·Context·추출 입출력 형식 (계약: docs/memory-context-contract.md)
│   │   ├── service.py      저장·변경·삭제·의미 검색
│   │   ├── embedding.py    기억 문장 임베딩 (GMS)
│   │   ├── context.py      답변 전 기억 조회 깔때기 get_context (계약: docs/memory-context-contract.md)
│   │   ├── extraction.py   메시지 → 기억 후보 추출·검증 (전략: docs/memory-strategy.md §4)
│   │   ├── llm.py          추출용 LLM 연결 (페르소나 GMS 클라이언트 재사용)
│   │   ├── worker.py       응답 뒤 추출·적용 최소판 (BackgroundTasks용, /chat 요청 → 추출 입력 변환)
│   │   ├── jobs.py         memory_jobs 작업 등록·워커 루프·재시도 (설정 MEMORY_WORKER_ENABLED, 또는 python -m app.memory.jobs)
│   │   ├── job_cleanup.py  끝난 작업 기록 정리: done 90일 뒤 삭제, failed 30일 뒤 원문 비움 (워커가 1시간마다, 또는 python -m app.memory.job_cleanup --dry-run)
│   │   ├── job_admin.py    실패한 작업 뒤의 멈춤 풀기: python -m app.memory.job_admin list | retry <번호> | skip <번호> (--dry-run)
│   │   └── prompts.py      게이트·추출 프롬프트
│   ├── persona/            페르소나·답변 생성 (담당: 김신정)  /persona/...
│   └── guardrail/          입력·출력 검사 (담당: 우희연)     /guardrail/...
├── docs/                   설계 문서·SQL 연습 파일
├── eval/                   기억 평가. scenarios/(시나리오, 채점: docs/memory-eval-guide.md), *.py(측정 스크립트), results/(측정 기록 .md)
└── tests/                  자동 테스트
```

### 모듈 안 파일 규칙

| 파일 | 역할 |
| --- | --- |
| `router.py` | API 주소 정의. `main.py`가 모듈 접두사(`/memory` 등)를 붙여 연결한다. |
| `schemas.py` | 요청·응답 형식(Pydantic 모델). DB 스키마와 다른 개념이다. |
| `service.py` | 실제 처리 로직. 라우터는 얇게 두고 로직은 여기에 둔다. |

각 담당자는 자기 모듈 폴더만 수정한다. `app/core`와 `main.py` 변경은 담당자(윤성용)와 상의한다.

### 내 모듈에 API 추가하기

1. `app/<모듈>/router.py`의 `router`에 함수를 추가한다.

   ```python
   @router.post("/extract")
   def extract(body: ExtractRequest) -> ExtractResponse:
       return service.extract(body)
   ```

2. 요청·응답 형식은 `schemas.py`, 로직은 `service.py`에 둔다.
3. 서버를 실행해 http://127.0.0.1:8000/docs 에서 모듈 태그 아래 주소가 보이는지 확인한다.
4. `tests/`에 테스트를 추가하고 `pytest`를 통과시킨다.

## 사전 조건

- Python 3.11 이상
- 아래 명령은 `ai-service/` 폴더의 Git Bash에서 실행한다.

## 처음 한 번: 가상환경·의존성·설정

```bash
python -m venv .venv
source .venv/Scripts/activate
pip install -r requirements-dev.txt
cp .env.example .env
```

macOS·Linux에서는 `source .venv/bin/activate`를 사용한다.  
활성화되면 프롬프트 앞에 `(.venv)`가 표시된다.  
`.env`에는 실제 값을 채우며 git에 올리지 않는다. 새 설정 변수를 추가할 때는 `app/core/config.py`의 `Settings`와 `.env.example`을 함께 수정한다.

## 개발용 DB 띄우기

PostgreSQL 17 + pgvector 0.8.7을 Docker로 실행한다. compose 설정은 인프라 담당이 `infra/`에서 관리한다.

```bash
docker compose -f ../infra/compose.yaml up -d
```

PC에 PostgreSQL이 이미 설치되어 5432를 쓰고 있으면 `DB_PORT=5433`처럼 다른 포트를 지정하고, `.env`의 `DATABASE_URL` 포트도 같이 바꾼다.

### 테이블 만들기 (마이그레이션)

DB 변경 이력은 `alembic/versions/`에 번호순으로 쌓인다. DB를 새로 띄웠거나 새 변경 파일을 받았으면 적용한다.

```bash
alembic upgrade head      # 최신까지 적용
alembic current           # 현재 적용 버전 확인
```

`ai` 스키마와 `alembic_version` 테이블은 FastAPI가 관리하고, `public` 스키마는 Spring 쪽이 관리한다.

## 실행

```bash
source .venv/Scripts/activate
fastapi dev main.py
```

`dev`는 코드 저장 시 자동으로 다시 시작하는 개발 모드다. 종료는 `Ctrl + C`.

### 기억 워커

응답 뒤 기억 추출·저장은 `memory_jobs` 작업 큐를 워커가 처리한다(S15P31C109-229). 서버에서는 **별도 프로세스**로 돌린다(S15P31C109-236 결정. 같은 프로세스 모드는 기억 저장마다 요청 처리를 2.5~4.4초 막는다). 같은 `.env`를 읽으므로 다른 터미널에서:

```bash
python -m app.memory.jobs
```

로컬에서 간단히 볼 때만 `MEMORY_WORKER_ENABLED=true`로 FastAPI 안에서 돌릴 수 있다. 둘을 동시에 켜지 않는다.

## 확인

| 주소 | 기대 결과 |
| --- | --- |
| http://127.0.0.1:8000/health | `{"status":"ok","env":"local"}` |
| http://127.0.0.1:8000/health/db | `{"status":"ok","postgres":"PostgreSQL 17...","pgvector":"0.8.7","ai_schema":true}`. DB가 없으면 503 |
| http://127.0.0.1:8000/memory/ping | `{"module":"memory"}` (persona·guardrail도 동일) |
| http://127.0.0.1:8000/docs | API 문서 화면. 모듈별 태그로 구분 |

## 테스트

```bash
pytest
```

테스트는 실제 DB 없이 실행된다. DB 관련 테스트는 설정을 가짜로 바꿔 오류 경로만 확인한다.

## DB 사용 규칙

- 테이블 클래스는 `app.core.models.Base`를 상속한다. 자동으로 `ai` 스키마에 만들어진다.
- 라우터에서 DB가 필요하면 `session: Session = Depends(get_session)`으로 받는다. (`app.core.db`)
- 테이블을 추가·변경하면 `alembic revision --autogenerate -m "설명"`으로 변경 파일을 만들고, 내용을 확인한 뒤 같은 MR에 포함한다.
- `public` 스키마의 테이블은 읽기만 하고 변경하지 않는다.

## 오류 응답 형식

모든 오류는 아래 모양으로 응답한다. Spring 쪽 API 명세와 같은 모양이다. (2026-10-20 변경, S15P31C109-105)

```json
{"code": "MEMORY_NOT_FOUND", "message": "기억을 찾을 수 없습니다."}
```

모듈에서는 `app.core.errors.AppError`를 던지면 된다.

```python
from app.core.errors import AppError

raise AppError("MEMORY_NOT_FOUND", "기억을 찾을 수 없습니다.", status_code=404)
```

- `code`: 대문자 스네이크 케이스, 모듈 접두사 포함 (`MEMORY_`, `PERSONA_`, `GUARDRAIL_`)
- 요청 형식 오류는 `VALIDATION_ERROR`(422), 없는 주소는 `HTTP_404`로 자동 변환된다.

## 의존성 추가 시

새 라이브러리를 설치하면 `requirements.txt`(실행용) 또는 `requirements-dev.txt`(개발용)에 버전을 고정해 추가하고 같은 MR에 포함한다. 두 파일은 한글 없이 작성한다. Windows의 pip가 시스템 인코딩으로 읽기 때문이다.
