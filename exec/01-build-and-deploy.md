# 빌드와 배포

## 1. 환경과 버전

| 구성 | 기준 버전 | 근거·범위 |
| --- | --- | --- |
| EC2 OS / 아키텍처 | Ubuntu 24.04.4 LTS / x86_64 | 2026-11-17 서버 조회 |
| Docker / Compose | 29.9.2 / v5.6.1 | 2026-11-17 서버 조회 |
| 웹 서버 | 호스트 Nginx 1.24.0 (Ubuntu) | 2026-11-17 서버 조회. 애플리케이션 Compose 안의 Nginx가 아님 |
| API JVM | Temurin OpenJDK 21.0.13+9 LTS | 실행 중 API 조회 |
| Backend | Spring Boot 4.1.1, Java 21 | 기준 pom.xml. 내장 웹 서버 사용, 별도 WAS 설치 없음 |
| Maven | Wrapper 3.3.4 / Maven 3.9.15 | backend/.mvn/wrapper/maven-wrapper.properties |
| AI | Python 3.11.9, FastAPI 0.143.2, Alembic 1.20.0 | 기준 Dockerfile·requirements.txt |
| DB | PostgreSQL 17.11 / vector 0.8.7 | 2026-11-17 운영 DB 조회 |
| Redis | 7.4.12 | 2026-11-17 운영 컨테이너 조회 |
| Node / npm | 24.18.0 / 11.16.0 | 2026-11-17 작성 PC 조회. 작성 PC 확인값이며 v18 빌드 당시 실제 Node/npm 버전은 별도 대조 필요 |
| 사용자 앱 | Expo ~57.0.0, React Native 0.86.3, React 19.2.3 | 기준 package.json. 정확한 설치 버전은 package-lock.json 사용 |
| 관리자 웹 | Vite ^8.3.6, React ^19.3.1, TypeScript ~7.0.2 | 기준 package.json. 정확한 설치 버전은 lock 사용 |
| Android 빌드 | JDK 21.0.13+9, Gradle Wrapper 9.3.1 | v17 빌드 도구 설정·생성된 Wrapper 확인 |
| Android SDK / Build Tools | compileSdk 36 / targetSdk 36 / minSdk 24 / Build Tools 36.0.0 | v17 성공 빌드 로그의 ExpoRootProject 구성값 |
| Android NDK | 27.1.12297006 | 같은 v17 빌드 로그 |
| IDE | v17 APK는 PowerShell·Expo·Gradle CLI로 빌드. 개발에 사용한 IDE 종류·버전은 미확인 | 제출 안내는 IDE 버전 기재를 요구하므로 개발 담당자의 실사용 버전을 추가해야 함. 설치된 IDE 버전만으로 추정하지 않음 |

API·AI·Batch의 전체 이미지 ID는 [기준 JSON](release-baseline.json)에 있다. 재빌드 결과가 같은 이미지 ID나 APK 바이트 해시가 된다고 보장하지 않는다. 베이스 이미지 태그, 도구 설치값, 서명·공개 설정을 함께 기록해야 한다.

## 2. 소스 확보

아래는 새 빌드 폴더에서 실행한다. 기존 작업 폴더의 수정 내용을 checkout으로 덮어쓰지 않는다.

```bash
git clone https://lab.ssafy.com/s15-final/S15P31C109.git peachtalk-porting
cd peachtalk-porting
git checkout --detach 5bfa87cb8162f3106517322fef8f968908f6527c
git rev-parse HEAD
```

GitLab 저장소 읽기 권한이 필요하다. 인증 토큰을 URL이나 문서에 넣지 않는다. 기준 커밋에 없는 로컬 `outputs/` 파일을 필수 소스로 사용하지 않는다.

## 3. 서비스와 관리자 웹 빌드

저장소 루트, Docker가 설치된 환경에서 실행하는 예다.

```bash
docker build -f infra/docker/backend/Dockerfile -t peachtalk-api:5bfa87c backend
docker build -f infra/docker/ai/Dockerfile -t peachtalk-ai:5bfa87c ai-service
docker build -f infra/docker/batch/Dockerfile -t peachtalk-batch:5bfa87c backend
```

메인 API와 Batch는 서로 다른 이미지이며 같은 커밋으로 빌드한다. AI와 기억 워커는 같은 AI 이미지를 사용한다. 워커 명령은 `python -m app.memory.jobs`이고 외부 포트가 없다. 운영은 별도 종료 제어 실행기를 사용하는 배포 구성도 있으므로 기존 워커를 단순 명령으로 교체하지 않는다.

JAR만 빌드할 때는 `backend/`에서 실행한다.

```bash
./mvnw --batch-mode --no-transfer-progress -pl api -am -DskipTests package
./mvnw --batch-mode --no-transfer-progress -pl batch -am -DskipTests package
```

산출물은 `backend/api/target/` 및 `backend/batch/target/`의 실행 JAR이다. Windows에서는 `mvnw.cmd`를 사용한다. `-DskipTests`는 테스트를 수행하지 않는 빌드이며 검증 성공의 증거가 아니다. DB가 필요한 검사는 `infra/ci/README.md`와 CI용 격리 DB 구성을 사용한다.

관리자 웹은 `admin-web/`에서 실행한다.

```bash
npm ci
npm run build
```

산출물은 `admin-web/dist/` 전체다. 사용자 앱의 `frontend/`와 의존성을 섞지 않는다. 관리자 웹은 같은 출처의 `/api`를 호출하므로 운영 API 주소를 빌드 변수로 넣지 않는다.

## 4. Android APK 빌드

1. 기준 커밋의 `frontend/`를 준비하고 JDK·Android SDK 경로를 지정한다. Windows는 공백·한글 없는 짧은 빌드 경로를 권장한다.
2. [설정 문서](02-configuration.md)의 `EXPO_PUBLIC_*` 값을 `frontend/.env`에 준비한다. API·약관·개인정보처리방침 URL과 버전이 필요하다.
3. 별도 빌드 체크아웃의 `frontend/app.json`에서 `expo.android.versionCode`를 18로 지정한다. 원본 커밋에는 해당 값이 없어 릴리스 빌드 때 추가하는 조건이다. 신규 배포를 만들 때는 기존 배포보다 높은 값을 사용한다.
4. Firebase Android 공개 설정과 패키지 `com.peachtalk.app`이 맞는지 확인한다.
5. `frontend/`에서 아래 명령을 실행한다.

```powershell
npm.cmd ci
npm.cmd run typecheck
npm.cmd test
npx.cmd expo prebuild --platform android --no-install
```

6. 릴리스 keystore와 비밀번호를 저장소 밖에서 준비한다. [서명 init script](templates/release-signing.init.gradle)는 `PEACHTALK_KEYSTORE`, `PEACHTALK_SIGNING_PASSWORD`(keystore 비밀번호), `PEACHTALK_KEY_ALIAS`와 선택 변수 `PEACHTALK_KEY_PASSWORD`(key 비밀번호)를 읽는다. `PEACHTALK_KEY_PASSWORD`를 생략하면 두 비밀번호가 같다는 전제로 keystore 비밀번호를 재사용한다. 서로 다르면 반드시 별도로 지정한다. 명시적으로 빈 문자열을 넣으면 설정 오류로 중단한다. 비밀번호는 승인된 비밀 저장소에서 현재 프로세스에만 주입하고 콘솔·명령 이력에 직접 적지 않는다.
7. `frontend/android/`에서 실행한다. init script 경로는 이 매뉴얼을 보관한 체크아웃의 실제 절대경로로 바꾼다.

```powershell
.\gradlew.bat :app:assembleRelease --no-daemon --max-workers=2 --console=plain -I '<매뉴얼 체크아웃>/exec/templates/release-signing.init.gradle'
```

산출물: `frontend/android/app/build/outputs/apk/release/app-release.apk`.

v18의 서명 인증서 SHA-256은 `25f24d0428c0adb6beb547613fbb4659f48053ef34bfd3d300e09d9c38f5291e`다. 기존 앱 업데이트에는 같은 서명이 필요하다. 새 keystore를 쓰면 동일한 서명으로 재현할 수 없다. 빌드 뒤 두 비밀번호 환경변수를 제거하고 `apksigner verify --print-certs` 및 SHA-256으로 서명·파일을 확인한다. 단말 설치·로그인·채팅은 빌드 검사와 별도다.

## 5. 신규 환경에 설치할 순서

현재 운영 Compose는 기존 external 볼륨·서버 비밀 파일·배포 게이트를 전제로 한다. **clone 직후 기존 운영 Compose 한 번 실행만으로 신규 서버가 설치되는 구성은 아니다.** 아래 준비와 최초 설치 리허설이 필요하다.

| 순서 | 작업 | 정상 판정 |
| --- | --- | --- |
| 1 | OS·Docker·Compose·Nginx 설치, 도메인 DNS·HTTPS 인증서 준비 | 서버 도메인과 인증서 일치, 443 접근 가능 |
| 2 | DB·Redis 전용 저장공간과 data/application 네트워크 생성. 운영 이름을 재사용하지 않는 별도 프로젝트 사용 | 새 환경임을 확인, 다른 볼륨 영향 없음 |
| 3 | DB 관리자·BE·AI 역할, public·ai·batch 스키마와 권한 준비. vector 확장 설치 | 계정별 연결·소유권 확인 |
| 4 | 서버 설정·AWS 자격증명·FCM 파일을 전용 경로에 배치 | 읽기 전용 마운트·설정 누락 없음 |
| 5 | DB 덤프 복원 또는 빈 DB 마이그레이션 중 한 경로 선택 | [DB 문서](04-database.md)의 이력 대조 |
| 6 | AI에서 `python -m alembic upgrade head`, API 기동으로 Flyway 적용 | ai=0005, public=V25, 실패 없음 |
| 7 | API·AI 헬스 확인 후 기억 워커 기동 | AI DB 연결, 큐 처리 확인. 운영 관측 수는 10개 |
| 8 | Batch를 스케줄 비활성으로 준비한 뒤 필요한 예약만 활성화 | public 스키마 검증, FCM 설정, 단일 Batch 실행 |
| 9 | 관리자 dist 게시, Nginx API 연결 및 HTTPS 적용 | API 헬스, 관리자 직접 URL·새로고침 성공 |
| 10 | 해당 서버 주소로 APK 빌드·설치 | 로그인·채팅·시연 검증 |

새 호스트 전용 최초 설치 Compose·계정 초기화 입력의 완전한 재현은 미검증이다. 운영 원본 설정을 비밀값까지 복사해 제출하는 대신 필요한 파일과 권한을 [설정 문서](02-configuration.md)에 따라 새로 준비한다.

## 6. Nginx와 기존 운영 배포

요청 경로는 `HTTPS → 호스트 Nginx → 현재 API 슬롯 → AI/DB/Redis`다. 관리자 웹은 `/admin/` 정적 파일이다. 현재 blue 슬롯이 실행 중이다. AI·DB·Redis를 인터넷에 직접 노출하지 않는다.

관리자 웹 요구:

- `/admin`은 `/admin/`으로 이동한다.
- `/admin/` 하위 화면을 직접 열거나 새로고침하면 `index.html`로 처리한다.
- 존재하지 않는 `/admin/assets/*`는 404로 응답한다.
- `/api`는 선택한 API 슬롯으로 전달한다. 자산에는 장기 캐시, index에는 no-cache를 적용한다.

기존 서버의 흐름은 `로컬 → GitLab dev MR 병합 → 웹훅 → dev-ci 검사·이미지 빌드 → ec2-ci → EC2 슬롯 전환·관리자 게시`다. dev에 직접 push하지 않는다. 앱 빌드는 요청 시 별도로 수행한다.

기존 서버는 실행 중인 컨테이너의 Compose 출처와 배포 게이트 설정을 기준으로 전환한다. 과거 Compose 파일만으로 운영 슬롯을 덮어쓰지 않는다. 기준 커밋 `5bfa87c`에는 `infra/ci/migration_compatibility.py`, `infra/ci/migration_data_rehearsal.py`, `Jenkinsfile.migration-check` 등 배포 검사 코드가 포함돼 있다. 새 서버에 이식할 때는 저장소 코드를 사용하되, 서버에 설치된 게이트의 버전·해시와 대조하고 Jenkins 잡·Credentials 참조·runtime 설정을 별도로 준비한다. 코드가 저장소에 있다는 사실과 서버 설치가 재현됐다는 사실은 구분한다.

마이그레이션이 있는 배포는 기존 이력·후보 이미지 호환성을 확인한 뒤 적용한다. 실패했다고 DB 백업을 즉시 덮어쓰거나 Flyway checksum을 고치지 않는다. DB 변경 여부에 따라 이미지 복구 가능성을 판정한다. 최신 복구·게이트 절차는 인프라 담당이 실제 설치본과 대조해 제공해야 한다.
