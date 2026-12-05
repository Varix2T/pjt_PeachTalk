# S15P31C109-427 격리 1 VU 스모크 테스트

## 목적과 범위
로그인·대화 목록·대화 내역 API가 실제 저장 데이터를 올바르게 반환하는지 확인한다.
이 검증을 통과한 뒤 다중 VU 부하 측정으로 확대한다. 운영 용량 측정이나 AI 품질 검증이 아니다.

- 기준 코드: f7a14e5e7fb1ac9aaec55f4d55726ffa6c9bb553
- 브랜치: test/S15P31C109-427-isolated-load-smoke
- Jira: https://ssafy.atlassian.net/browse/S15P31C109-427
- 기존 infra/ci/compose.yaml의 임시 DB·Redis 구성을 extends로 재사용한다.
- Compose 프로젝트: peachtalk-427-smoke. 기존 운영/로컬 서비스와 이름·네트워크가 다르다.
- 네트워크 internal=true: API·DB·Redis·k6는 외부 서비스로 연결하지 않는다.
- 호스트 포트는 127.0.0.1 임의 포트이며 재기동 시 달라질 수 있다.
- AI·가드레일·TTS·메일·결제·저장소는 fake. 결제 관련 예약 작업은 비활성화.
- FastAPI·AI 워커·Batch는 실행하지 않고 GMS 호출도 없다.
- local 프로필의 임시 JWT 키와 공개된 개발용 빌링 암호화 키만 사용한다.
- 호스트 .env 또는 운영 자격 증명을 마운트하지 않는다.

## 실행 (저장소 루트, PowerShell)
Docker Desktop Linux 엔진이 필요하다. 이미지 빌드·다운로드는 인터넷을 사용하지만
테스트 서비스의 런타임 네트워크는 외부와 격리된다.

```powershell
docker build -f infra/docker/backend/Dockerfile -t peachtalk-fork-loadtest-api:f7a14e5 backend
docker compose -f infra/loadtest/compose.smoke.yaml pull k6
New-Item -ItemType Directory -Force infra/loadtest/results | Out-Null
docker compose -f infra/loadtest/compose.smoke.yaml up -d api
docker compose -f infra/loadtest/compose.smoke.yaml run --rm --no-deps k6
if ($LASTEXITCODE -ne 0) { throw 'Smoke test failed' }
```

현재 이미지 태그는 위 기준 코드용이다. 다른 코드로 비교할 때는 이미지 태그와 Compose image를 함께 바꾸고 커밋 SHA를 기록한다.
빌드는 -DskipTests를 사용하며 전체 단위/통합 테스트를 실행한 것으로 간주하지 않는다.

k6는 /api/health 준비 상태를 기다린 후 데이터를 생성한다.
results/summary.json이 결과 원본이며 실행할 때 덮어쓴다. 비교 실행 전 별도 이름으로 보관한다.
results/는 Git에서 제외한다. 매 실행 새 계정을 만들기 때문에 데이터가 누적된다.
깨끗한 DB로 재현하려면 아래 전용 프로젝트 종료 후 다시 실행한다.

```powershell
docker compose -f infra/loadtest/compose.smoke.yaml down
```

DB·Redis는 tmpfs이므로 컨테이너를 정지/제거하면 데이터가 사라진다. 운영 Compose에는 이 명령을 사용하지 않는다.

## 데이터 준비를 API로 하는 이유
회원가입에서 비밀번호·약관 처리를 거치고, 로그인에서 실제 JWT를 받는다.
캐릭터는 /characters 응답에서 선택하므로 이름이나 ID를 하드코딩하지 않는다.
대화방을 열고 fake AI로 6턴을 전송한다. 전송 응답의 메시지 ID·본문·발신자를 기대값으로 보관한다.
이 준비 단계의 쓰기 요청은 조회 성능 측정에서 제외한다.

## 1 VU 시나리오와 판정
1 VU(순차 실행 사용자 한 명), 5회 반복, HTTP 요청 사이 think time 0.2초.
반복마다 로그인 → 목록 → limit=5 내역을 nextCursor가 없을 때까지 조회한다.

- HTTP 200, 로그인 회원 ID와 access token 확인
- 준비한 대화방과 캐릭터가 목록에 있는지 확인
- 메시지 본문·발신자·캐릭터·페이지 내 순서·이전 페이지 경계 검증
- 중복·누락·예상 밖 메시지 및 끝나지 않는 페이지 순회 검출
- checks=100%, smoke_request_failed=0%, iterations=5가 통과 기준
- 측정 Trend: smoke_login_ms / smoke_list_ms / smoke_history_ms
- HTTP 실패와 내용 검증 실패는 각각 Rate와 checks로 분리
- 준비·readiness 요청은 일반 http_reqs에 포함되지만 위 세 Trend에서는 제외
- 이번에는 응답시간 임계값을 정하지 않았다. 기능 스모크에 성능 SLA를 소급 적용하지 않는다.

## 해석과 다음 단계
이번 실행은 별도 고정 워밍업 없이 준비 API를 거친 소표본 스모크다.
p95/p99는 참고값이며 안정적인 성능 기준값(Baseline) 또는 최대 수용량이 아니다.
nginx·TLS·모바일 네트워크·실제 AI·대규모 데이터는 포함하지 않는다.
동일 PC에서 부하 발생기와 API가 실행되므로 자원도 공유한다.
다음 단계에서는 데이터 규모·워밍업·측정 시간·think time을 고정하고 1→5→10 VU로 확대한다.
CPU/메모리/DB 연결의 시계열을 함께 수집하고, 병목 근거가 있을 때만 한 설정씩 변경·재측정한다.

## 고정 조건 1·5·10 VU 비교
2026-11-19 결과는 [comparison-2026-11-19.md](comparison-2026-11-19.md)에 있다.
스모크 구성과 같은 이미지·프로젝트를 사용한다. API가 기동 중이어야 한다.

```powershell
python infra/loadtest/run-comparison.py
python infra/loadtest/analyze-comparison.py
```

비교 스크립트는 427 브랜치와 프로젝트 라벨, 내부 네트워크를 확인한다.
10개 계정을 한 번 준비해 모든 단계에서 공유하고, 각 단계 전 API를 재시작하고 **해당 격리 Redis만 FLUSHDB**한다.
기존 스모크 로그인 토큰도 무효화되므로 테스트 후에는 다시 로그인한다.
워밍업 30초 → 측정 120초를 1·5·10 VU 순서로 수행한다. 매 회차 로그인하므로 로그인 비중이 높은 시나리오다.

본 측정 중 API·DB·Redis·k6의 Docker stats를 약 2초 간격으로 수집한다.

원시 결과를 보호하기 위해 results/comparison-*.json이 이미 있으면 실행을 거부한다.
재실행 전 기존 결과를 보관하고, 데이터 규모를 재현하려면 **이 테스트 전용 Compose 프로젝트만**
종료·재기동한 뒤 스모크 1회로 기존 fixture를 만들고 비교 스크립트를 실행한다.
계정/토큰 등의 원시 fixture는 results/에만 두고 공유 보고서에는 집계 수치만 사용한다.


## 데이터 확장·토큰 재사용 비교
[session-2026-11-19.md](session-2026-11-19.md)에 결과와 이전 시험의 차이를 기록했다.

```powershell
python infra/loadtest/run-session.py
python infra/loadtest/analyze-session.py
```

이 실행은 이전 run-comparison.py가 생성한 results/comparison-fixtures.json(테스트 계정 정보)과 health.js를 재사용한다.
기존 비교 결과를 보존하며, 해당 계정 10개의 공개 캐릭터별 방을 API로 연 뒤 전용 DB에 방당 1,000개의 합성 이력을 준비한다.
회원별 JWT를 phase setup에서 한 번 받고 조회 동안 재사용한다. 대화방 목록 → 최신 내역 20개×3페이지를 반복한다.
각 단계는 같은 API 이미지, 워밍업 30초, 측정 120초, think time 0.2초다.
results/session-*.json이 있으면 덮어쓰지 않고 중단한다.

**확장 후에는 기존 작은 데이터용 baseline.js의 기대값(방 1개·메시지 13개)이 더 이상 맞지 않는다.**
이전 시험을 재현하려면 결과를 먼저 보관한 뒤 전용 Compose 프로젝트만 초기화하고 스모크·기존 비교 순서로 다시 준비해야 한다.
같은 환경에서 이전/이번 스크립트를 번갈아 실행하는 것만으로 통제된 대조 시험이 되지는 않는다.


## 같은 데이터·조회 조건의 로그인 방식 대조
[auth-ab-2026-11-19.md](auth-ab-2026-11-19.md)에 매회 로그인과 토큰 재사용 비교를 기록했다.

```powershell
python infra/loadtest/run-auth-ab.py
python infra/loadtest/analyze-auth-ab.py
```

앞선 확장 데이터와 results/session-fixtures.json·health.js를 재사용하며 데이터를 다시 만들지 않는다.
공통 auth-ab.js에서 AUTH_MODE만 repeat/reuse로 바꾼다. 조회 사이 대기는 동일하며, 추가 로그인 뒤 별도 대기는 없다.
각 방식은 처음에 사용자당 한 번 로그인하고 repeat만 회차마다 추가 로그인한다.
실행 순서는 1 VU reuse→repeat / 5 VU repeat→reuse / 10 VU reuse→repeat다.
시험마다 격리 API restart·전용 Redis FLUSHDB 후 워밍업 30초·측정 120초를 수행한다.
모든 시험 전후 데이터 해시와 이미지 digest가 같은지 확인한다. 원시 결과 ab-*.json이 있으면 덮어쓰지 않고 중단한다.
이전 결과를 보관한 뒤 재실행해야 하며, 입력 fixture 파일은 보존한다.


## 50계정·15만 메시지에서 20→30→50 VU 확대 (2026-11-20)

```powershell
docker compose -f infra/loadtest/compose.smoke.yaml up -d api
python infra/loadtest/run-scale.py
python infra/loadtest/analyze-scale.py
```

`run-scale.py`는 427 브랜치·전용 Compose 프로젝트·내부 네트워크를 확인한다.
`seed-scale.js`가 API로 합성 계정 50개와 공개 캐릭터별 대화방을 만들고,
runner가 해당 계정의 방만 대상으로 방당 1,000개 이력을 SQL로 준비한다.
캐릭터는 API 응답에서 선택하며 ID를 고정하지 않는다. 2026-11-20에는 공개 캐릭터 3개로 150방·150,000메시지였다.
계정·정답 데이터는 Git 제외된 results/에만 저장한다.

1 VU·10초 사전 확인 후 20·30·50 VU를 순서대로 실행한다.
단계마다 격리 API 재시작·격리 Redis 초기화·readiness 확인 → 60초 워밍업 → 300초 측정이다.
각 phase setup에서 VU별 1회 로그인하고 토큰을 재사용한다.
반복 1회는 목록 1요청과 최신 내역 20개씩 3페이지, 총 대기 0.8초다.
전체 50계정 데이터는 모든 단계에서 유지하고, 데이터 수와 메시지·대화방 해시를 전후 비교한다.
HTTP 오류율 0%, 내용 검증 100% 통과를 요구하며 실패하면 다음 단계로 진행하지 않는다.

기존 `results/scale-20261120-*.json`이 있으면 덮어쓰기를 거부한다.
같은 데이터 규모로 다시 실행하려면 기존 결과를 별도 보관하고 **이 격리 DB만** 새로 준비해야 한다.
이 runner는 실행할 때마다 새 계정을 만들기 때문에 기존 데이터가 남은 DB에 재실행하면 전체 규모가 달라진다.
Docker DB는 tmpfs이므로 재시작 후 데이터가 없어질 수 있다. 어제 fixture 파일은 현재 DB의 유효 계정을 보장하지 않는다.
실측 보고서는 `scale-2026-11-20.md`, 집계는 `scale-2026-11-20.json`이다.

50 VU 응답시간 계측 이상 재확인용 실행은 기존 50계정 데이터를 그대로 사용한다.
```powershell
python infra/loadtest/confirm-scale.py
python infra/loadtest/analyze-scale.py --confirm
```
원본 scale-20261120 결과와 분리된 scale-confirm-20261120 파일을 저장한다.
음수 시간은 보정하거나 삭제하지 않고 negative_timing_samples로 횟수를 추가 기록한다.
현재 run-scale.py는 기존 회원이 없는 격리 DB에서만 새 데이터를 만들도록 검사한다.

## 같은 50계정 데이터에서 75→100 VU 확대

```powershell
python infra/loadtest/run-high.py
python infra/loadtest/analyze-high.py
```

기존 scale-fixtures.json과 150,000개 메시지를 재사용하며 데이터 생성·수정은 하지 않는다.
기존 데이터 해시와 427 브랜치·격리 프로젝트·내부 네트워크를 검사한다.
75 VU는 처음 25계정에 2세션, 나머지 25계정에 1세션이다. 100 VU는 모든 계정에 2세션이다.
각 VU는 별도로 로그인한 토큰을 사용한다. 계정 수를 늘리지 않으므로 서로 다른 75·100계정 시험과 구분한다.
조회 흐름·응답 내용 검증·0.8초 대기·60초 워밍업·300초 측정은 50 VU와 같다.
단계마다 API 재시작·격리 Redis 초기화를 수행하고 데이터 해시를 재검사한다.
음수 응답시간 횟수를 warmup/measure 별로 저장하며 값을 보정하지 않는다.
API·DB·Redis·k6 자원 샘플은 본 측정 창에 온전히 포함된 것만 집계한다.
원본 결과는 보존하고 scale-high-20261120-*에 저장한다. 같은 이름의 파일이 있으면 실행을 거부한다.

## k6 정답 데이터 공유 구조 개선 및 50→75→100 VU 재측정

```powershell
python infra/loadtest/run-shared.py
python infra/loadtest/analyze-shared.py
```

shared-session.js는 SharedArray 콜백 안에서 fixture JSON을 읽는다.
setup은 세션별 JWT만 반환하고, 각 VU는 자기 계정의 정답 항목 1개만 최초 접근 시 가져와 재사용한다.
SharedArray 자체나 전체 정답 데이터를 setup 반환값에 넣지 않는다.
계정 배정은 VU index modulo 50, VU별 별도 로그인, 조회·내용 검증·think time·60초 예열·300초 측정은 이전과 같다.
기존 결과를 보존하고 scale-shared-20261120-*에 별도로 저장한다.
참고: https://grafana.com/docs/k6/latest/javascript-api/k6-data/sharedarray/

## 100 VU·30분 유지 및 토큰 재발급

```powershell
python infra/loadtest/run-soak.py
python infra/loadtest/analyze-soak.py
```

SharedArray 정답 구조와 기존 데이터·조회 흐름을 유지한다.
1 VU·10초 사전 검증에서 2초 후 재발급을 실행하고, 이후 API 재시작·격리 Redis 초기화 뒤 100 VU 워밍업 60초·본 측정 1800초를 수행한다.
각 세션이 별도 Refresh Token을 갖고 Access JWT exp 60초 전에 POST /api/auth/reissue를 호출한다.
새 토큰의 사용자·유효기간과 Refresh Token 교체를 검사하고 이후 조회 내용도 동일하게 검증한다.
만료된 Access Token의 401 복구 시험이 아니라 만료 전 갱신 시험이다. 서버 TTL은 변경하지 않는다.
조회 지표와 재발급 지표를 분리하고 조회 지표를 5분 구간 6개로 추가 집계한다.
워밍업에서는 재발급 0회, 사전 검증 1회, 본 측정은 100회를 요구한다.
원시 파일 접두사 soak-20261120는 실행 식별자이며 실제 실행 시각은 WINDOW_START_MS가 기준이다. 최초 실행은 2026-11-22다.
5분 구간 Trend 추가는 계측 메모리 비용을 늘릴 수 있어 이전 5분 시험과 메모리를 비교할 때 고려한다.

## 로그인→조회→전송→답변 1 VU 확인

`python infra/loadtest/run-journey.py`로 실행한다. 기존 결과 이름이 있으면 덮어쓰지 않는다.
새 시험 계정으로 로그인 1회·5턴 송수신 및 저장 내역 재조회를 수행한다.
현재 격리 API의 fake AI를 사용하므로 실제 GMS의 품질·지연 검증은 아니다.
최소 계측은 timing-diagnostics.js로 분리했다. 음수 시간일 때만 민감정보 없는 timing 상세를 VU당 최대 5건 기록한다.
보고서: journey-2026-11-22.md. 기존 50계정 데이터는 보존했지만 새 계정·방·메시지가 추가돼 전체 DB 해시 기반 이전 runner는 실행을 거부할 수 있다.

## 실제 GMS 1 VU 대화

별도 compose.gms.yaml 프로젝트에서 실제 GMS 대화 1회만 실행했다.
상세 결과: gms-2026-11-22.md. 외부 호출 3회(입력 검사·생성·출력 검사), 최대 허용 4회였다.
원래 fake 프로젝트는 유지했다. run-gms.py는 결과가 있거나 중계가 이미 호출했으면 반복 실행을 거부한다.
시험용 HTTPS 인증서·키 파일 준비와 AI DB migration이 필요하며, 비밀 값은 results/ 밖에 저장하거나 출력하지 않는다.
실행 후 GMS용 API·AI·중계를 정지·제거하고 복사한 임시 GMS 키 파일을 삭제했다. 재실행은 키 파일을 다시 준비해야 한다.

## 실제 GMS 5 VU 단회 대화

별도 compose.gms5.yaml에서 서로 다른 5명이 각 1메시지를 전송했다. 실제 호출 상한 15회, 자동 메시지 재전송 없음.
결과: gms5-2026-11-22.md / .json. 평균 답변 8.596초, 오류 0%, 실제 GMS 15회 모두 성공.
run-gms5.py는 기존 결과를 덮어쓰지 않는다. 재실행에는 격리 환경·인증서·임시 키·AI DB migration 준비가 필요하다.

## 실제 GMS 10 VU 단회 대화

compose.gms10.yaml 및 run-gms10.py로 새 계정 10명이 각 1메시지를 전송했다. 외부 호출 상한 30회, 자동 재전송 없음.
결과: gms10-2026-11-22.md / .json. 평균 7.971초·최대 10.596초, 흐름 오류 0/80, 실제 GMS 30회 모두 성공.
기존 결과가 있으면 재실행을 거부한다. 격리 환경·인증서·임시 키·AI DB migration 준비가 필요하다.

## 실제 GMS 20 VU 단회 대화

compose.gms20.yaml 및 run-gms20.py로 새 계정 20명이 각 1메시지를 전송했다. 외부 호출 상한 60회, 자동 재전송 없음.
결과: gms20-2026-11-22.md / .json. 평균 6.815초·최대 7.800초, 흐름 오류 0/160, 실제 GMS 60회 모두 성공.
기존 결과가 있으면 재실행을 거부한다. 격리 환경·인증서·임시 키·AI DB migration 준비가 필요하다.

## 실제 GMS 30 VU 단회 대화

compose.gms30.yaml 및 run-gms30.py로 새 계정 30명이 각 1메시지를 전송했다. 외부 호출 상한 90회, 자동 재전송 없음.
결과: gms30-2026-11-23.md / .json. 평균 7.167초·최대 9.064초, 흐름 오류 0/240, 실제 GMS 90회 모두 성공.
기존 결과가 있으면 재실행을 거부한다. 격리 환경·인증서·임시 키·AI DB migration 준비가 필요하다.

## 실제 GMS 50 VU 단회 대화

compose.gms50.yaml 및 run-gms50.py로 새 계정 50명이 각 1메시지를 전송했다. 외부 호출 상한 150회, 자동 재전송 없음.
결과: gms50-2026-11-23.md / .json. 평균 9.654초·최대 11.241초, 흐름 오류 0/400, 실제 GMS 150회 모두 성공.
30 VU 대비 지연 증가를 외부 호출 시간만으로 설명할 수 없어 내부·중계 대기 구간은 원인 미확정이다.
기존 결과가 있으면 재실행을 거부한다. 격리 환경·인증서·임시 키·AI DB migration 준비가 필요하다.

## 실제 GMS 75 VU 단회 대화

compose.gms75.yaml 및 run-gms75.py로 새 계정 75명이 각 1메시지를 전송했다. 외부 호출 상한 225회, 자동 재전송 없음.
결과: gms75-2026-11-23.md / .json. 평균 13.006초·최대 19.041초, 흐름 오류 0/600, 실제 GMS 225회 모두 성공.
외부 호출 시간 증가만으로 전체 지연 증가를 설명할 수 없다. 앱 및 시험 중계 대기 구간은 원인 미확정이다.
기존 결과가 있으면 재실행을 거부한다. 격리 환경·인증서·임시 키·AI DB migration 준비가 필요하다.

## 실제 GMS 100 VU 단회 대화

compose.gms100.yaml 및 run-gms100.py로 100명이 각 1메시지를 전송했다. 호출 상한 300회, 자동 재전송 없음.
결과: gms100-2026-11-23.md / .json. 답변 99/100, 성공 평균 15.531초·최대 21.325초.
GMS 검사 HTTP 500 1건에 따른 앱 502 1건. 실제 GMS 298회(297 성공), 흐름 오류 1/798, k6 종료 99. 실패를 보존하고 재시험하지 않았다.
기존 결과가 있으면 재실행을 거부한다. 격리 환경·인증서·임시 키·AI DB migration 준비가 필요하다.

## 실제 GMS 150 VU 단회 대화

compose.gms150.yaml 및 run-gms150.py로 150명이 각 1메시지를 전송했다. 상한 450회·자동 재전송 없음.
결과: gms150-2026-11-23.md / .json. 답변 14/150, 504 135건·502 1건. 성공 평균 23.301초, 전체 평균 26.994초.
최종 GMS 340회(200 299회·429 41회). 초기 감사 이후 남은 처리 완료까지 확인했으며 재시험하지 않았다.
기존 결과가 있으면 재실행을 거부한다. 격리 환경·인증서·임시 키·AI DB migration 준비가 필요하다.

## 실제 GMS 200 VU 단회 대화

compose.gms200.yaml 및 run-gms200.py로 200명이 각 1메시지를 전송했다. 상한 600회·자동 재전송 없음.
결과: gms200-2026-11-23.md / .json. 답변 1/200, 시간 초과 199건. 전체 평균 26.142초·최대 26.405초.
최종 GMS 427회(200 334회·429 93회). 초기 감사 이후 남은 처리 종료를 확인했으며 재시험하지 않았다.
예약 200-vu-gms는 중복 실행 방지를 위해 일시 중지했다. 재실행에는 격리 환경·인증서·임시 키·AI DB migration 준비 및 새 결과 식별자가 필요하다.

## 2026-11-23 시험 중계 최소 수정 및 검증

먼저 diagnosis-fix-2026-11-23.md를 참고한다. 인증서 설정을 호출마다 만드는 중계 비용이 재현돼 SSLContext만 재사용하도록 수정했다.
무료 로컬 200 VU 앱 흐름: 125/200 성공·평균 24.520초 → 200/200 성공·13.232초. 실제 GMS 1 VU: 6.111초·3회 호출 모두 성공.
기존 고부하 수치는 시험 중계의 추가 지연을 포함하며 운영 수용량 판정에 사용하지 않는다. GMS 429 및 수정 후 실제 고부하 한계는 별도 미확정이다.
대조용 gms_budget_proxy_legacy.py는 무료 진단 전용이며 새 실제 GMS 시험에는 사용하지 않는다.

## 직접 GMS 연결 최소 재시험 — 최신 판단

먼저 direct-retest-2026-11-23.md를 참고한다. 수정 중계도 직접 연결보다 지연이 남아 실제 재시험에서는 제외했다.
본문 복사 없는 HTTPX send 계측을 무료 대조한 뒤 50·100 VU만 실제 GMS로 재시험했다. 각각 50/50·100/100 성공, 평균 9.170초·17.656초, 실제 호출 150·300회 모두 HTTP 200.
계측 영향 0이나 운영 최대 수용량을 보장하지 않는다. 재시험은 run-direct-retest.py의 중복 방지 lock과 기존 결과 보호를 따른다.

## 단계별 대기 시간 무료 측정

최신 측정: stage-timing-2026-11-23.md / .json. 실제 GMS 호출 0회. 입력·출력 1초, 생성 3초 고정 로컬 서버로 1명·100명을 비교했다.
100명에서 입력 3.355초·DB 2.139초·생성 4.482초·출력 3.008초, 공유 작업자 시작 전 대기 합계 약 4.93초.
계측 끔/켬 전체 평균 14.057/14.074초로 차이 약 0.12%. 서비스 개선은 아직 적용하지 않았으며 실제 GMS 17.66초의 정확한 분해값은 아니다.

## 기억/DB 작업 전용 실행자 분리

최신 개선 결과: db-isolation-2026-11-23.md / .json. 대화 기억 등록·조회만 전용 4개 작업자로 분리했다.
무료 100 VU 비교: DB 시작 전 대기 1.363→0.021초, 전체 평균 13.856→9.418초, 양쪽 오류 0/800. 기능·취소·종료·평가 재생 151개 테스트 통과.
실제 GMS 재시험은 하지 않았고 운영·dev 변경 없음. 소스는 변경됐지만 기존 f7a14e5 이미지에는 포함되지 않으므로 후속 실제 시험은 변경 소스 적용을 확인해야 한다.


## DB 분리 후 실제 GMS 100 VU (2026-11-23)

[결과](db-isolation-gms-2026-11-23.md): 현재 소스를 읽기 전용 연결하여 개선 적용을 검증했다. 100/100 성공, 평균 17.66→9.71초, 실제 GMS 300회 모두 성공. 단회 비교이며 유료 재시험은 중복 실행 방지 잠금을 유지한다.


## DB 분리 적용 실제 GMS 150·200 VU

[비교 보고서](db-isolation-gms-scale-2026-11-23.md): 모두 성공. 평균 100명 9.71초 → 150명 13.33초 → 200명 16.75초. 이번 실제 GMS 호출 1,050회 모두 성공.
