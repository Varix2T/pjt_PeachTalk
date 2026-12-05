# 백엔드 로컬 DB·Redis·Flyway 설정

## 1. 설정

### 의존성 추가 (`pom.xml`)

| 용도 | 의존성 |
| --- | --- |
| JPA | `spring-boot-starter-data-jpa` |
| PostgreSQL 드라이버 | `org.postgresql:postgresql` (runtime) |
| Flyway | `spring-boot-starter-flyway`, `flyway-database-postgresql` |
| Redis | `spring-boot-starter-data-redis` |

- Spring Boot 4부터 Flyway는 `flyway-core`만으로는 자동 실행되지 않아 `spring-boot-starter-flyway`가 필요하다.
- `flyway-database-postgresql`이 없으면 `Unsupported Database` 오류가 난다.

### 설정 파일

| 파일 | 내용 |
| --- | --- |
| `application.properties` | 기본 프로필 `local`, JPA(`ddl-auto=validate`, `open-in-view=false`), Flyway(`public` 스키마, `clean-disabled=true`) |
| `application-local.properties` | `.env` 읽기, DB·Redis 접속 정보 |
| `db/migration/` | 마이그레이션 SQL 폴더 |

접속 정보는 환경변수로 받고, 없으면 팀 로컬 compose와 같은 기본값을 쓴다.

```properties
spring.config.import=optional:file:.env[.properties]
spring.datasource.url=jdbc:postgresql://${DB_HOST:127.0.0.1}:${DB_PORT:5432}/${DB_NAME:peachtalk}
spring.data.redis.port=${REDIS_PORT:6379}
```

### 환경변수 파일

- `backend/.env.example`: 키 견본. Git에 올린다.
- `backend/.env`: 실제 값. `.gitignore`로 제외한다.
- 처음 받은 사람은 `cp .env.example .env`로 만든다.
- Spring이 `backend/` 폴더 기준으로 `.env`를 읽으므로, IntelliJ 실행 구성의 Working directory는 `backend`여야 한다.

## 2. 실행 순서

```bash
# 1) DB·Redis 실행 (저장소 최상위 폴더)
docker compose -f ./infra/compose.local.yaml up -d

# 2) 백엔드 실행: IntelliJ에서 PeachtalkApplication 실행
#    또는 backend 폴더에서
./mvnw spring-boot:run
```

## 3. 확인 방법

### 시작 로그

```text
No active profile set, falling back to 1 default profile: "local"
HikariPool-1 - Added connection org.postgresql.jdbc.PgConnection@...
Database: jdbc:postgresql://127.0.0.1:5432/peachtalk (PostgreSQL 17.x)
Creating Schema History table "public"."flyway_schema_history" ...
Tomcat started on port 8080 (http) with context path '/api'
```

`No migrations found` 경고는 마이그레이션 파일이 없어서 나오는 것이며 정상이다.

### 헬스체크

http://localhost:8080/api/health → `{"status":"UP"}`

### DB에서 Flyway 기록 테이블 확인

```bash
docker compose -f ./infra/compose.local.yaml exec db psql -U peachtalk -d peachtalk -c '\dt public.*'
```

`public.flyway_schema_history`가 보이면 Flyway가 동작한 것이다.

### Redis

Spring은 Redis를 처음 사용할 때 연결하므로 시작 로그만으로는 확인되지 않는다. 팀 compose에서 Redis 호스트 포트(6379)가 열린 뒤 별도로 확인한다. **(미확인)**

## 4. 참고

- 기존 테스트 `PeachtalkApplicationTests`는 앱 전체를 띄우므로 이제 DB가 실행 중이어야 통과한다.
- Spring의 `public` 스키마 사용은 AI 쪽 문서의 가정이며 백엔드에서 최종 확인이 필요하다. AI 서비스는 `ai` 스키마를 쓴다.
