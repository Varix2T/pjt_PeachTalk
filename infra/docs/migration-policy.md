# 마이그레이션 자동 처리 범위와 MR 사전 검사

관련 작업: S15P31C109-400. SQL 판정 기준은 `infra/ci/migration_compatibility.py`의 `schema-data-rehearsal-v3-<검사 코드 해시>`다. MR 검사는 같은 모듈을 호출한다. V24 같은 특정 버전 번호를 예외로 승인하지 않는다.

## 처리 단계

1. **MR 사전 검사:** `peachtalk-migration-check`가 인증된 GitLab MR 웹훅의 MR 번호와 커밋 SHA를 받는다. 고정된 신뢰 코드로 MR head와 최신 dev의 공통 조상 이후 변경을 읽는다. MR 내부의 Python·Jenkinsfile은 실행하지 않는다. 실패하면 `jenkins/migration-policy` 상태와 Jenkins 산출물에 파일명·이유를 남긴다.
2. **dev 빌드:** Jenkinsfile의 `Migration policy preflight`가 병합 커밋과 첫 부모를 비교한다. 미지원 변경은 DB 준비·애플리케이션 테스트·이미지 빌드 전에 차단한다. 이 단계는 해당 Jenkinsfile이 dev에 리뷰·병합된 뒤 적용된다.
3. **배포 전 호환성 시험:** 운영 public 구조와 Flyway 이력만 폐기용 DB로 복제한다. 실제 구·신 API/Batch 이미지로 기존 구조·합성 행·기존 이력 보존, 로그인·채팅·숨김·복구 동작을 확인한다. 운영 회원/대화 데이터를 복사하지 않고 외부 어댑터는 fake다.
4. **승인·배포:** 이미지 ID·DB 이력·기존 이미지·검증 증거 해시가 맞을 때만 배포한다. 조건이 달라지면 다시 시험한다. 숨김을 무시하는 V22로 복구하지 않는 정책은 [기존 복구 정책](migration-recovery.md) 그대로다.

MR 통과는 구조 변경의 정적 정책 검사와, 데이터 변경이 있을 때의 격리 SQL 시험 결과다. 전체 업무 기능·실제 운영 데이터 분포·운영 규모의 잠금/성능은 보장하지 않는다. MR 생성·업데이트 웹훅 수신 후 Jenkins 대기열에서 실행한다. 정기 조회·cron·SCM polling은 사용하지 않는다. 이 잡은 배포 잡을 트리거하지 않는다.

## 자동 검증 대상

| 변경 | 범위 |
|---|---|
| 새 테이블 | public 스키마, 명시적 컬럼 정의. 여러 테이블·여러 SQL 문장·여러 신규 파일 가능 |
| 새 테이블의 제약조건 | PK, UNIQUE, FK, NOT NULL, 제한된 CHECK |
| 새 테이블의 기본값 | 문자열·숫자·NULL·불리언 리터럴, now(), CURRENT_TIMESTAMP, identity |
| 기존 테이블의 컬럼 추가 | nullable·기본값 없음. 새 컬럼의 FK 가능. 여러 ADD COLUMN 가능 |
| 인덱스 | 일반 컬럼 목록. UNIQUE 인덱스는 이번 마이그레이션 묶음에서 만든 테이블에만 가능 |
| 타입 | smallint, integer/int, bigint, text, boolean, uuid, json/jsonb, date, timestamp/timestamptz, varchar, numeric/decimal, real, double precision, bytea |
| CHECK | 컬럼·리터럴 비교, IN, IS [NOT] NULL, LIKE, AND/OR, 괄호. 임의 함수·서브쿼리·형변환 제외 |
| 표기 | 따옴표 없는 식별자, public 생략 가능, 대소문자 무관, `--` 행 주석, 문장 끝 세미콜론 필수 |

## 자동 처리하지 않는 변경

- 이미 존재하는 Flyway 파일 수정·삭제·이름 변경. 새 파일을 추가해야 한다.
- 최신 dev와 중복되는 정규화 버전(예: V25와 V25_0), dev보다 낮은 신규 버전, repeatable 또는 중첩 경로의 SQL.
- 기존 컬럼 삭제·타입 변경·이름 변경, 기존 테이블의 NOT NULL/DEFAULT/UNIQUE 추가, 데이터 DELETE 및 검증 조건이 없는 UPDATE/INSERT.
- 함수·트리거·임의 실행문·CREATE TABLE AS/LIKE·표현식/부분 인덱스·FK CASCADE 등 미지원 문법.
- 추가형 구조 정책으로 호환성을 증명하지 못한 타입/표현식. 정상 블록 주석 자체는 차단하지 않는다. SQL 문법 오류라는 뜻이 아니라 현재 자동 검증 범위 밖이라는 뜻이다.
- AI Alembic 버전 파일 변경. 별도 호환성 검증이 필요하다. 이 저장소는 Flyway/Alembic을 사용하며 Liquibase·Prisma 검사기를 추가한 것은 아니다.

미지원 변경은 운영 배포를 반복 실행하거나 `repair`, 이력 삭제, 승인 파일 임의 작성으로 통과시키지 않는다. MR에서 영향·이전 버전 호환성·복구 방식·검증 증거를 검토한다. 반복적으로 필요한 안전한 SQL 형태라면 **공통 판정 코드·긍정/부정 테스트·이 문서**를 함께 보완하고 MR 검사 고정 코드와 운영 게이트에 같은 정책을 적용한다. 특정 V번호만 우회하지 않는다.

## 로컬 및 CI 재현

```bash
python3 infra/ci/check_migration_policy.py --repo . --target <dev의_40자리_SHA> --head <MR의_40자리_SHA> --rehearse-data
python3 -m unittest discover -s infra/ci -p test_migration_policy.py
python3 -m unittest discover -s infra/ci -p test_mr_migrations.py
```

종료 코드 0은 POLICY_PASSED, 1은 REVIEW_REQUIRED 또는 COMPARISON_FAILED다. `.ci-state/migration-policy.json`에 정책 해시·source/target/base SHA·파일별 판정이 남는다. 비교 커밋이 없으면 통과시키지 않고 정확한 Git 이력을 먼저 가져오게 한다.

## 운영 연결과 권한

- `Jenkinsfile.migration-check`를 **검증한 코드 SHA**에 고정한다. 후보 MR의 스크립트를 불러오지 않는다. 기존 GitLab API 자격증명을 Jenkins `gitlabApiToken` 바인딩으로 사용하고 로그·Git 설정에 저장하지 않는다.
- GitLab 사용자 김채원 계정에서 Webhooks 추가·수정 권한을 확인했다. Jenkins API 연결 토큰의 Developer 권한과 구분한다. MR 전용 웹훅만 추가하고 기존 dev Push 웹훅은 유지한다. 오래된 MR 이벤트는 SKIPPED_STALE로 기록한다. 검사 도중 MR/dev가 바뀌면 성공 처리하지 않고 웹훅 재전송 또는 정확한 MR 번호·SHA의 수동 재검사를 안내한다.
- 현재 동일 프로젝트의 dev 대상 MR을 검사한다. 외부 fork MR은 별도 상태 게시 권한 구성이 필요하다.
- **병합 조건:** 2026-11-17 사용자 요청으로 `only_allow_merge_if_pipeline_succeeds=true`, `allow_merge_on_skipped_pipeline=false`를 설정했다. 실패·실행 중·성공 결과 없음은 병합을 허용하지 않는다. 프로젝트 전체 설정이므로 dev 외 대상 MR도 성공 파이프라인이 필요하다. 현재 웹훅 검사 범위는 동일 프로젝트의 dev 대상 MR이다. 다른 CI를 추가하면 최신 MR 파이프라인에 이 검사가 포함되는지 다시 검증한다.
- 검증 MR !312에서 미지원 SELECT 파일 → Jenkins #4 실패 → `ci_must_pass` 및 화면 `Merge blocked: 1 check failed`, 파일 제거 → #5 성공 → `mergeable`을 확인했다. 검증 MR은 병합하지 않고 닫았다.
- 잡 생성·수정 시에는 기존 잡/토큰/웹훅을 덮어쓰지 않고, 운영 배포 잡과 별도로 유지한다. MR 검사는 DB와 운영 배포 권한을 사용하지 않는다.

공식 연결 근거: [Jenkins GitLab 상태 게시](https://www.jenkins.io/doc/pipeline/steps/gitlab-plugin/), [GitLab API 토큰 바인딩](https://www.jenkins.io/doc/pipeline/steps/credentials-binding/).

### Jenkins MR update settings

Use `triggerOnMergeRequest=true`, `triggerOpenMergeRequestOnPush=source`, and `triggerOnPush=false`. The `never` setting rejects updates to open MRs even when the webhook is received. Select only Merge request events in GitLab.

Install `infra/jenkins/init.groovy.d/migration-mr-queue.groovy` as a Jenkins startup script. For this checker job only, it removes candidate RevisionParameterAction overrides to retain the trusted checker SHA, and uses MR IID plus SHA as queue identity. Validate changes with `infra/jenkins/test_migration_queue.groovy` in the Jenkins classloader.


## 2026-11-17 보완: 데이터 수정 검증 (로컬 검증, 운영 미적용)

기존 판정기는 추가형 DDL만 대상으로 만들었으며, 이를 전체 마이그레이션의 필수 검사로 사용하면서 기존 UPDATE/INSERT 이력을 충분히 포괄하지 못했다. V1~V25 감사에서 PostgreSQL 17 구문 분석은 25개 모두 성공했고, 기존 분류기는 20개 파일을 거절했다. 과거에 적용한 파일을 소급 차단했다는 뜻은 아니다. `migration-history-audit.json`에 파일별 근거를 남긴다.

- 구문 분석은 PostgreSQL 17 기반 `pglast==7.23`을 사용한다. SQL_SYNTAX_ERROR와 STRUCTURAL_REHEARSAL_REQUIRED, DATA_REHEARSAL_REQUIRED를 구분한다. 파싱 성공 자체는 승인하지 않는다.
- UPDATE/INSERT는 버전 번호와 무관하게 공통 경로로 분류한다. 달러 인용, E 문자열, CASE, 문자열 결합, VALUES JOIN, 검토된 내장 함수 등을 파싱한다. 무조건 UPDATE 허용, SQL 해시만으로 승인하는 예외는 없다.
- 변경 의도는 `backend/api/src/main/resources/db/migration-contracts/<SQL UTF-8 SHA256>.json`에 함께 작성하고 MR에서 리뷰한다. 일반 변경마다 인프라 코드·웹훅·게이트를 다시 수정할 필요가 없다. 파일은 API JAR에 들어가며 배포 검사는 후보 이미지에서 직접 읽는다.
- 조건 파일은 버전 1, sql_sha256, scenarios 배열이다. 각 시나리오는 name, fixture_sql(가상 데이터 INSERT/조건부 UPDATE만), before/after(단일 읽기 전용 SELECT로 true 한 행), rules(테이블, 정확한 key, update/insert, 허용 columns)를 가진다. 새 행 삽입은 기대값 assertion도 작성한다. 조건 파일 자체의 부실함까지 자동 추론하지 않으므로 SQL과 함께 담당자 리뷰가 필요하다.
- 후보 조건 파일은 임의 Python·셸로 실행하지 않는다. SQL도 AST로 중첩 쓰기, COPY/DO/임의 함수, 시스템·다른 스키마 접근을 차단한 뒤 실행한다. 데이터 이력·삭제·전체 행 UPDATE·UPSERT 등 별도 영향 확인이 필요한 종류는 계속 검토 대상으로 남긴다.
- MR/dev 검사에서는 대상 브랜치의 기존 SQL을 로컬 폐기용 PostgreSQL에 재현한 뒤 후보 SQL과 조건을 시험한다. Docker는 --network none, 외부 포트·호스트 마운트·Docker 소켓 없음, tmpfs, 자원/시간 제한, 일반 DB 역할 사용, --pull=never다. 기존 로컬 이미지 ID를 증거에 남긴다. 운영 데이터와 외부 API는 사용하지 않는다.
- 정확한 대상 행이 존재하는지, 의도한 값으로 바뀌었는지, 비대상 행·필드가 보존됐는지 검사한다. 0건 수정이나 의도와 다른 값은 정상 성공으로 처리하지 않는다. 새 nullable 컬럼의 NULL 추가는 기존 값 훼손과 구분한다.
- 운영 전 호환성 시험의 무조건적인 행 불변 비교도 데이터 변경 조건에 맞게 연결했다. 구·신 API·숨김·복구 검증은 유지한다. 여러 미배포 DML이 같은 행을 연속 수정하는 경우 독립 fixture가 서로 덮어쓰지 않도록 DATA_BATCH_REHEARSAL_REQUIRED로 배포 시작 전에 막는다. 이 경우 합성된 연속 변경 시나리오를 추가 검증해야 하며 자동 승인 완료 범위가 아니다.
- 새 테이블/컬럼/인덱스 외의 제약조건 변경 등 구조 변경은 정상 PostgreSQL 문법이어도 추가 호환성 시험이 필요하다. Alembic 자동 승인은 이번 범위에 넣지 않았다. 모든 미래 SQL의 무조건 통과를 보장하는 변경이 아니다.

### 적용 전 필수 확인

1. 로컬 변경을 리뷰·병합하고 기존 검사 잡의 신뢰 코드 SHA를 갱신한다. 이번 작업에서 잡·웹훅·운영 게이트는 변경하지 않았다.
2. 기존 Jenkinsfile은 전용 venv에 고정 parser 버전을 준비한 뒤 공통 검사를 실행하도록 수정했다. 이미지가 없는 경우 몰래 pull하지 않고 중단한다.
3. 게이트 설치기는 실제 실행할 `/usr/bin/python3`의 고정 parser 설치 여부를 dispatcher 변경 전에 확인한다. 서버 Python에 parser를 준비하지 않고 설치/배포를 진행하지 않는다. 새 migration_sql.py도 승인 해시 묶음에 포함한다.
4. 실제 Jenkins/GitLab 결과 게시와 후보 이미지 내 검증 JSON 포함, 운영 전 구·신 이미지 호환성은 별도로 확인한다. 로컬 SQL 통과를 실제 운영 배포 완료로 기록하지 않는다.

문법 분석기 근거: https://pglast.readthedocs.io/en/v7/introduction.html
