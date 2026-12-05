# DB 마이그레이션·덤프·복원

## 기준 이력

마이그레이션 이력은 2026-11-18 읽기 전용 조회 결과다. DB 엔진·확장 버전은 2026-11-17 확인값이다.

| 항목 | 값 |
| --- | --- |
| DB 엔진 / 확장 | PostgreSQL 17.11 / vector 0.8.7 |
| DB | peachtalk |
| Flyway 최신 | 25 / V25__refine_peachgirls_chat_reactions.sql / checksum -722930754 / success=true |
| Alembic | ai.alembic_version = 0005 |
| public | API Flyway가 관리, Batch는 업무 데이터 이용 |
| ai | AI Alembic이 관리, 기억 워커도 이용 |
| batch | Spring Batch 실행 기록 |

Flyway 원본은 `backend/api/src/main/resources/db/migration/`, Alembic 원본은 `ai-service/alembic/versions/`다. [기준 마이그레이션 목록](db/migration-inventory.md)을 함께 확인한다. 소스 파일이 있다는 사실은 적용 증거가 아니므로 DB 이력을 따로 조회한다.

```sql
SELECT version, script, checksum, success
FROM public.flyway_schema_history ORDER BY installed_rank;
SELECT version_num FROM ai.alembic_version;
SELECT extname, extversion FROM pg_extension;
```

## 새 DB와 덤프 복원의 차이

- 빈 DB: 역할·스키마·vector 설치를 준비하고 Alembic 및 API Flyway를 실행한다. 그 뒤 Batch를 시작한다.
- 덤프 복원: 빈 대상 DB에 public·ai·batch와 마이그레이션 이력까지 복원한 뒤 기준 이미지로 기동한다. 이미 있는 테이블에 초기 SQL을 중복 수동 실행하지 않는다.
- Flyway 이력을 삭제하거나 기존 SQL checksum을 임의 수정하지 않는다. `alembic stamp`만으로 실제 마이그레이션이 수행된 것으로 처리하지 않는다.
- 단일 DB 덤프에 클러스터 역할 전체가 포함되는 것은 아니다. BE·AI·Batch 역할·소유권·권한을 먼저 준비한다. 마이그레이션 계정에 필요한 권한과 일반 실행 권한을 구분한다.

## 제출용 최신 덤프 작성

현재 `exec/db`에 덤프 파일은 없다. 운영 V25·Alembic 0005는 적용 완료다. 제출용 DB 준비(필요한 마이그레이션 포함)와 덤프 생성·복원 검증은 보류 중이다. 아래 명령은 추후 재개 시 사용할 절차다.

1. 기준 커밋과 V25·0005를 확인하고 추출 시각·DB 버전을 기록한다.
2. 운영 원본 백업은 저장소 밖 제한 경로에 생성한다. 공개 제출 자료로 바로 복사하지 않는다.
3. 별도 격리 환경에 복원하고 제출용 계정·합성 데이터를 준비한다. 회원 개인정보·대화·장기기억·결제/빌링키·푸시 토큰 등 실제 데이터 제거·대체 범위를 관계·외래키까지 검토한다. 실제 원본 DB에는 정리 SQL을 실행하지 않는다.
4. 필요한 캐릭터·그룹·등급·플랜·약관 등의 초기 데이터와 대응 S3 자산을 보존한다. 시연자 계정과 관리자 로그인 방법을 별도 전달한다.
5. 정리한 제출용 DB를 `exec/db/peachtalk-demo-YYYYMMDD.dump`에 로컬로 생성한다. 아래 복원 검증을 마친 뒤 접근이 제한된 경로로 전달한다.
6. 제출용 덤프 자체를 다시 빈 DB에 복원해 무결성·로그인·시연 데이터·마이그레이션을 확인한다.

아래 명령은 PostgreSQL 클라이언트가 있는 격리 검증 환경용 템플릿이다. `PGSERVICE`의 각 서비스명은 저장소 밖 pg_service.conf에 정의하고 비밀번호는 제한된 pgpass 등으로 전달한다. source·target은 **서로 다른 DB**여야 한다. target은 새 빈 DB여야 하며 운영 DB를 지정하지 않는다.

```bash
PGSERVICE=peachtalk_submission_source pg_dump --format=custom --file=peachtalk-demo-YYYYMMDD.dump
pg_restore --list peachtalk-demo-YYYYMMDD.dump > peachtalk-demo-YYYYMMDD.list.txt
sha256sum peachtalk-demo-YYYYMMDD.dump
PGSERVICE=peachtalk_submission_restore pg_restore --exit-on-error --single-transaction --dbname=peachtalk_restore peachtalk-demo-YYYYMMDD.dump
```

DB 대상·역할·소유권은 서비스 설정과 일치해야 한다. 자동 `--clean`이나 운영 볼륨 삭제를 사용하지 않는다. 역할을 다르게 쓰는 환경에서는 소유권·권한 매핑을 별도로 설계하고 검증한다. `--no-owner`만 붙이면 앱 권한까지 해결된다고 가정하지 않는다.

## 복원 검증

- 덤프 생성·목록 조회·복원 종료 코드가 모두 0인지 확인한다. 목록 조회만으로 복원 성공을 표시하지 않는다.
- 확장 버전, public/ai/batch 스키마, 전체 Flyway 성공 이력, Alembic 0005, 주요 테이블 건수·외래키·identity 시퀀스를 확인한다.
- 모든 외부 자동 작업을 끈 상태에서 시작한다: API 결제 갱신·복구 3개 false, Batch 선제발화 스캔·발송·이벤트 발송 cron 3개 `-`, PUSH_CLIENT=fake. 실제 외부 키를 격리 DB에 연결하지 않는다.
- 기본 데이터와 S3 파일의 객체 키가 일치하고 관리자·앱 로그인이 되는지 확인한다.
- 시연 준비 SQL은 덤프 복원 후 따로 적용한다. 덤프 자체에 47회·예약 준비 상태를 넣었다면 README에 그 사실과 계정 범위를 명시한다.

## 덤프에 포함되지 않는 것

S3 파일, Redis 토큰·잠금, JWT·빌링 암호키, Firebase 서비스 계정, RunPod 모델, APK 서명키, Nginx·Jenkins 설정은 별도다. 기존 암호화 빌링키는 암호키가 없으면 사용할 수 있으리라 가정하지 않는다. 제출용 시연은 테스트 결제 환경과 별도 계정으로 준비한다.
