# EC2 서비스 Compose 운영 안내 [S15P31C109-168]

## 현재 범위

서버에서 준비하고 구문 검사한 구성의 저장소 재현본이다. 실행 대상은 db·redis·ai·backend다.
기존 infra/compose.prod.yaml은 과거 준비 파일로 보존한다. 이 폴더 구성과 병합하지 않는다.
기존 Jenkins Compose·볼륨·systemd와 로컬 ssafy 계정·홈·Jenkins 데이터를 보존한다.

목표 흐름: 로컬 → GitLab dev MR → 웹훅 → Jenkins 검증·빌드 → Docker 이미지 → EC2 컨테이너 교체.
사용자 요청은 HTTPS → Nginx → 서비스 컨테이너다.
현재 서버 구성·정적 검증까지 확보했으며 실제 기동·기능·HTTPS·자동 배포 성공과 구분한다.

## 파일과 배치

| 파일 | 역할 |
| --- | --- |
| compose.yaml | DB·Redis·전용 볼륨·내부 네트워크 |
| compose.application.yaml | AI·BE 설정 주입·애플리케이션 네트워크 |
| compose.bootstrap.yaml | 최초 DB 계정 초기화와 Redis 정책 후보 선택 |
| 10-db-accounts.sh | 제한 경로의 초기화 SQL 실행 |
| images.ci-build-3.env | 기존 이미지·소스 SHA·전체 이미지 ID 기록. 비밀값 없음 |

EC2 배치 위치는 /srv/peachtalk/deploy/services다.
서버 원본과 PC 복사본의 네 구성 파일별 SHA256 일치를 채원이 확인했다.
같은 내용의 서버 파일은 덮어쓰지 않는다. 변경 시 별도 검토·백업·차이 확인 후 적용한다.
초기화 셸은 LF 줄바꿈을 사용한다.

## 이미지 출처 확인

- Jenkins 잡 peachtalk-ec2-ci 빌드 3.
- 소스 SHA: 1573fac4e1d27a92fc68044fe97e7b6ed3db9dbb.
- 같은 빌드의 source-sha.txt·images.txt와 EC2 실제 이미지 ID 전체를 대조해 일치했다.
- AI: sha256:99e4d6f9c95b967c0701b8ac0baf7872ddb07b283ec1dfe0dae5598da6dc4146.
- BE: sha256:ecb031384be3fa9696e0c1c9580d9fc11da82c4c327fa29d6b66dd986059c443.
- DB·Redis는 compose.yaml의 RepoDigest로 고정했다.
- 기존 AI·BE 이미지의 출처를 확인한 것이며 최신 dev 빌드로 표현하지 않는다.
- images.ci-build-3.env는 기존 검증 버전 선택 파일이다. 최초 AI·BE 실행 전 사용할 버전을 명시적으로 선택하고 실제 ID를 재확인한다.
- SHA 환경 항목은 기록용이며 Compose가 이미지 ID 일치를 자동 강제하지 않는다.
- 새로운 서비스 변경을 적용하려면 해당 소스로 검증·재빌드하고 별도 버전 기록을 만든다.

## 설정·비밀값 경계

시크릿은 /srv/peachtalk/secrets/services에만 보관한다.
db_admin_password·db_be_password·db_ai_password·JWT 키·backend.properties·ai.env·redis.conf·
redis-policy-candidate.conf·db-bootstrap.sql은 이 폴더나 Git에 복사하지 않는다.
SQL의 SCRAM 인증 검증값도 비밀값이다. 기본 Compose secrets는 암호화 저장소가 아니다.

- BE: prod, SPRING_CONFIG_IMPORT=file:/run/secrets/backend.properties.
- BE 입력: datasource URL/계정/비밀번호, Redis host/port/password, JWT 키, SQL 출력 비활성.
- 현재 dev의 BE는 서버 기동에 BILLING_KEY_SECRET도 필요하다. 실제 토스 결제 선택 시 PAYMENT_GATEWAY=toss·TOSS_SECRET_KEY를 제한된 외부 설정으로 주입한다. 이 안내는 기존 CI #3 이미지나 서버 비밀 파일에 해당 설정을 적용했다는 뜻이 아니다.
- AI: ai.env를 /app/.env로 읽기 전용 주입. prod·시간대·AI 전용 DATABASE_URL.
- BE→AI: fastapi·http://ai:8000. 실제 대화 API·인증 호환성은 172번에서 확인.
- GMS 키·한도는 확보 상태지만 현재 서버 ai.env에 아직 주입하지 않았다. 모델 설정은 170/172에서 연결.
- S3 미구성 상태의 기본 fake 저장소를 회원 이미지 운영 연동 완료로 표시하지 않는다.
- DB 관리자와 BE(public 소유)·AI(ai 소유) 계정 분리. 두 서비스 계정은 마이그레이션 가능한 초기 계정이며 최소 실행 전용 계정과 구분.
- AI의 public USAGE는 확장 자료형 접근 목적이며 BE 업무 테이블 SELECT 부여가 아님.
- Redis 후보는 AOF everysec·maxmemory 256MiB·noeviction, 컨테이너 1GiB.
- 후보값은 초기 시험값이다. 무손실·모든 쓰기 성공·실측 운영 용량을 보장하지 않음.
- 호스트 포트 미공개, data 내부 네트워크, 서비스 로그 json-file 10m/3개.

## EC2 검사 명령

아래 명령은 EC2 배치 경로와 비밀 파일이 준비된 환경에서 실행한다.
기존과 같은 파일은 재전송하거나 덮어쓰지 않는다. 이미지 기록 파일만 새로 배치할 때도 기존 존재 여부를 확인한다.
구문 검사에는 이미지 내려받기·컨테이너 기동이 포함되지 않는다.

```bash
cd /srv/peachtalk/deploy/services
sudo docker compose -f compose.yaml -f compose.bootstrap.yaml config --quiet
sudo docker compose --env-file images.ci-build-3.env -f compose.yaml -f compose.application.yaml -f compose.bootstrap.yaml config --quiet
sudo docker compose --env-file images.ci-build-3.env -f compose.yaml -f compose.application.yaml -f compose.bootstrap.yaml config --services
```

DB·Redis 최초 기동은 169번에서 대상 컨테이너·볼륨이 없는지 먼저 확인한 뒤 수행한다.
AI·BE를 이 명령으로 기동하지 않는다.

```bash
sudo docker compose -f compose.yaml -f compose.bootstrap.yaml up -d --pull never db redis
```

이 명령은 후속 절차 안내다. 이번 문서 반영에서 실제 실행하지 않았다.
공식 DB 초기화는 빈 데이터 디렉터리에서만 실행된다. 실패 시 볼륨 삭제·인증값 재생성으로 해결하지 않는다.
초기화 후 SQL 파일 마운트·기동 시 구성 선택은 169번 결과에 맞춰 별도로 정리한다.
일반 유지 운영에서 초기화 구성을 무조건 재사용하지 않는다.

## 검증과 후속

확보: 서버 구문·결합 검사 4개 서비스 표시, 인증 자료 일치, 원본/복사본 해시,
Jenkins 보관 소스 SHA·이미지 ID/실제 ID 대조.
한계: 이번 기록의 서버 검증은 채원 제공 결과다. Codex가 EC2를 재실행하지 않았다.
이미지 ID만으로 최신 기능 포함을 보장하지 않는다.

169: DB·Redis 최초 기동·인증·스키마 권한·정책·보존.
169~171: 담당자 Flyway/Alembic과 서비스별 실행·DB 연결.
172: 실제 대화와 서버 간 인증. 152/160: Batch·관리자 웹 후속.
Jira 상태와 MR 병합은 별도 사용자 확인을 따른다.
