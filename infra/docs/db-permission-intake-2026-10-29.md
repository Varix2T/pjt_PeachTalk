# 서버 DB 권한·마이그레이션 인수 — 2026-10-29 [S15P31C109-155]

> 아래 표는 10월 29일 인수 기록이다. 코드 링크는 현재 모듈 경로로 연결한다. 서버 계정·권한과 Redis 인증·정책 구성은 [현재 서버 안내](../deploy/README.md), 현재 Flyway 범위(V1~V10)와 적용 검증 구분은 [DB·Redis 인수 안내](db-redis-runtime-handoff.md)를 우선한다.

- 기준: 원격 dev `ed765f9ce94556295be1b840a3e07c3b364c9f5d`. 155번 Jira 본문·기존 담당자 답변·현재 소스와 병합 커밋을 대조했다.
- 관련 MR: [!49](https://lab.ssafy.com/s15-final/S15P31C109/-/merge_requests/49) 기존 인수, [!39](https://lab.ssafy.com/s15-final/S15P31C109/-/merge_requests/39) Flyway/DB 연결, [!88](https://lab.ssafy.com/s15-final/S15P31C109/-/merge_requests/88) Alembic 0003. MR 본문·리뷰의 이번 재조회는 웹 로그인 만료로 미확인이며 코드·병합 이력과 Jira 145번 완료를 구분해 근거로 쓴다.
- 정보 인수 기록이며 업무 SQL·계정·권한·서버·설정은 변경하지 않는다. 기존 ssafy와 Jenkins 데이터 보존. 실제 비밀값을 기록하지 않는다.

## 항목별 확보·대기

| 항목 | 확보 근거 | 남은 확인·제공자 | 적용 |
| --- | --- | --- | --- |
| 이미지·포트 | [로컬 Compose](../compose.local.yaml): pgvector/pgvector:0.8.7-pg17, 내부 5432. 기존 검증 PostgreSQL 17.11·pgvector 0.8.7 | 로컬 검증값과 운영 최종 선택을 구분. 채원이 BE/AI 요구와 호환성을 확인해 운영 이미지 식별을 기록. 다음: 168·169번 적용 전 | 168·169 |
| 입력·계정 | [BE 입력](../../backend/api/.env.example)의 DB_HOST/PORT/NAME/USERNAME/PASSWORD, AI DATABASE_URL. 로컬·CI는 공통 테스트 계정 | 운영 계정명·서비스별 스키마 권한·소유권·마이그레이션 수행 계정은 미확정. 채원이 초안을 정리하고 BE 김은혜/오양호·AI 윤성용과 확인. 실제 비밀값은 제한 경로로 주입 | 168·169·170·171 |
| public 책임 | [공통 설정](../../backend/api/src/main/resources/application.properties): Flyway enabled, schemas=public, clean-disabled=true, JPA validate. BE 기존 답변: 별도 수동 초기화 불필요 | public은 BE·Batch 소유라는 답변 확보, 재질문 불필요. 서버의 생성/변경·시퀀스·실행 권한 적용은 대기 | 155·169·171·173 |
| BE 마이그레이션 | [V1~V5](../../backend/api/src/main/resources/db/migration/): 회원, 구독, seed, 대화, 캐릭터 그룹. 마지막 SQL 변경 9b8207fa | 업무 SQL은 담당자 산출물 사용. 파일 존재와 실제 운영 DB 적용은 구분 | 169·171 |
| ai 책임·버전 | [env.py](../../ai-service/alembic/env.py)는 ai 생성·ai.alembic_version 사용. [0001~0003](../../ai-service/alembic/versions/) 존재. 0003 변경 100e4970, MR !88/145번 완료 | AI는 public 업무 테이블을 읽지 않음. 0003의 상태 두 축·날짜/시각·삭제/evidence 및 변환·downgrade 한계를 기존 0002 설명과 구분 | 169·170 |
| 권한 요구 | env.py의 CREATE SCHEMA, 0001의 CREATE EXTENSION vector, 0002 테이블/인덱스, 0003 ALTER/UPDATE/제약·인덱스 변경 | 스키마/객체 소유 및 확장 설치 주체를 운영 역할 명세로 합의. 공통 테스트 계정 CI 성공은 서비스별 최소 권한 검증이 아님. GRANT/업무 SQL을 이 기록에서 작성하지 않음 | 168·169·170·171 |
| 볼륨 | Compose: peachtalk-db-data → /var/lib/postgresql/data. down은 유지, down -v는 삭제. CI DB는 tmpfs | 운영 프로젝트·볼륨·데이터 경로의 최종 매핑은 168번. 기존 로컬/CI 볼륨을 운영 볼륨으로 대입하지 않음 | 168·169·177 |
| 명령·순서 | Spring 시작 시 Flyway 자동 실행. AI 디렉터리에서 alembic upgrade head / alembic current. [CI 스크립트](../ci/run.sh)는 DB 준비→BE 테스트/Flyway→AI Alembic/테스트 순서 | 운영은 DB와 합의된 역할/스키마/확장 준비 후 소유자별 마이그레이션·서비스 기동으로 구성. BE와 AI 사이에 없는 의존성을 임의 추가하지 않음. 최종 수행 계정·순서는 168·169번 적용 전 담당자와 확인 | 168·169·170·171 |
| 정상 판정 | public.flyway_schema_history의 적용 성공·V1~V5, alembic current의 head 0003, AI /health/db의 vector 설치·ai_schema=true 확인 | health의 status만으로 완료 판정하지 않음. 실제 운영 결과는 각 실행 티켓에 기록 | 169·170·171 |

## 실행 근거와 한계

어제 EC2 Jenkins #3의 테스트·이미지 빌드 성공은 사용자 확인 결과이며 소스는 1573fac이다. 해당 CI는 폐기 DB에 담당자 마이그레이션을 적용하는 경로다. 최신 dev 전체·운영 계정·최소 권한·영속 볼륨·기존 데이터 이전 성공으로 확대하지 않는다. 이번 작업에서는 명령·앱·SQL을 재실행하지 않았다.

0003은 기존 0002 파일을 고치지 않고 후속 변경을 적용한다. downgrade는 evidence 등 일부 정보를 보존하지 못하는 한계가 소스에 명시돼 있으므로 복구 수단으로 임의 실행하지 않는다. 운영 백업·복구 절차 인수는 157번, 실제 분리 복구는 177번으로 연결한다.

## 완료 판단 전 확인

155번은 담당자 확인과 근거 경로·명령·미수령 목록 기록이 완료 기준이며 실제 서버 실행은 168~178번이다.

1. 기존 BE public/Flyway 답변·AI 제공 버전/명령은 확보 상태로 유지한다.
2. 운영 이미지·계정·소유권·권한·수행 순서의 미확정 입력은 제공자·다음 확인 시점과 함께 남긴다. 위 표의 다음 확인은 일정 약속이 아닌 적용 전 확인 지점이다.
3. 최신 기록의 팀 리뷰·dev 반영과 Jira 본문 대조 후 채원 확인을 받아 완료 여부를 판단한다. 기록 작성·MR 준비만으로 상태를 바꾸지 않는다.
4. 실제 DB 생성·권한 부여·마이그레이션·서버 기능 시험은 별도 승인된 실행 범위에서 수행한다. 일부 입력 미수령을 전체 확보로 표시하지 않는다.
