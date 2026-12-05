# 기억 워커 실패·복구 운영 동작 확인 (S15P31C109-264, 2026-11-09)

-229에서 만든 워커의 실패·복구 규칙은 단위 테스트(가짜 시계)로만 확인했었다. 여기서는 **진짜 워커 프로세스를 띄우고 시간을 줄이지 않은 채** 작업 행의 상태가 바뀌는 시각을 1초마다 읽어 규칙대로 움직이는지 봤다. 담당: 윤성용. 서비스 코드 수정 없음. GMS 호출 0회.

## 조건

- 코드: dev `8c6b832`(2026-11-09, -235 머지 직후). 브랜치 `test/S15P31C109-264-worker-failure-recovery`.
- 로컬 DB(5433, Alembic 0005)만. FastAPI·Spring·Redis 없음. 워커는 도구가 `python -m app.memory.jobs`로 띄우고 끝에 끈다.
- 설정은 기본값 그대로: retry 30초×시도, 최대 3회, lease 120초, registered_timeout 600초, 워커 주기 2초.
- 도구 `eval/worker_failure_check.py`. 원본 `worker-failure-check-2026-11-09.json`, 워커 로그 `.log`는 git 제외.

### 실패와 성공을 비용 없이 만든 방법

| 필요한 것 | 어떻게 | 왜 괜찮은가 |
| --- | --- | --- |
| 추출 실패 | 워커의 게이트 모델 주소를 닫힌 포트(`127.0.0.1:9`)로 바꿈 → 연결 거부 → `MemoryLlmError(network)` → `ExtractionError` | 실패를 적는 경로(`record_failure`)는 실제 GMS 장애와 같다. 티켓의 "잘못된 모델명"은 GMS가 4xx를 돌려주는 형태라 호출이 나간다. 이쪽은 호출이 안 나가 비용 0 |
| 추출 성공 | 메시지 본문을 "ㅋㅋㅋ"로 → 0단계 규칙에서 `stage=rule`로 끝나 LLM을 부르지 않음 | 작업 행의 상태 전이는 성공 경로 그대로 |
| 죽은 워커 | 도구가 `claim_next`로 작업을 집어 `running`(lease 120초)으로 만들고 처리하지 않고 버려 둠 | 워커가 집은 직후 죽은 상태와 DB상 같다 |
| 응답 전 서버 사망 | `register_job`만 하고 `mark_queued`를 부르지 않음 → `registered` 그대로 | FastAPI가 응답 전에 죽은 상태와 DB상 같다 |

테스트 사용자 번호 9001~9004는 `ai` 스키마에서만 쓰이는 가짜 번호다(`public`과 연결 없음).

## 결과: 상태 전환 (t = 워커 시작 뒤 초)

| t | 경우 | 상태 | 시도 | 다음 시도 예약 | 오류 |
| ---: | --- | --- | ---: | --- | --- |
| 0 | C-lease(죽은 워커) | running | 1 | lease 만료 +120s | |
| 0 | A-fail · A-wait · B-other | queued | 0 | | |
| 0 | D-registered | registered | 0 | | |
| 2 | A-fail | running | 1 | | |
| 4 | A-fail | retry | 1 | +30s | MEMORY_EXTRACTION_UNAVAILABLE |
| 4 | B-other(다른 사용자) | done | 1 | | |
| 34 | A-fail | running | 2 | | |
| 36 | A-fail | retry | 2 | +60s | MEMORY_EXTRACTION_UNAVAILABLE |
| 98 | A-fail | running | 3 | | |
| 100 | A-fail | **failed** | 3 | | MEMORY_EXTRACTION_UNAVAILABLE |
| 122 | C-lease | done | 2 | | |
| 602 | D-registered | done | 1 | | |
| 끝 | A-wait(A-fail 뒤 작업) | queued | 0 | | 끝까지 집히지 않음 |

### 기대 vs 관측

| 규칙 | 기대 | 관측 | 판정 |
| --- | --- | --- | --- |
| 1. 1번째 실패 뒤 다음 시도 예약 간격 | 30s | 30s | 일치 |
| 1. 2번째 실패 뒤 다음 시도 예약 간격 | 60s | 60s | 일치 |
| 1. 예약 시각 뒤 첫 주기에 다시 집기 | 예약 + 0~4s | +0s, +1s | 일치 |
| 1. 3회째 실패 뒤 failed | attempts=3, failed | attempts=3, failed | 일치 |
| 2. failed 뒤 같은 사용자×캐릭터의 다음 작업은 대기 | queued, attempts=0 | queued, attempts=0 (610초 동안) | 일치 |
| 2. 다른 사용자는 진행 | 첫 주기 안 done | 4초에 done | 일치 |
| 3. 죽은 워커의 running은 lease 만료 뒤 회수·재집기 | lease_until + 0~4s | +2s | 일치 |
| 3. 회수된 작업은 처리돼 done | done | 122초, attempts=2 | 일치 |
| 4. registered에 남은 작업은 600초 뒤 회수 | 600~604s | 601s | 일치 |
| 4. 회수된 작업은 처리돼 done | done | 602초 | 일치 |

11/11 일치. 워커 로그에도 `작업 389 실패 → retry (시도 1)` … `→ failed (시도 3)`, `작업 388 완료 (시도 2)`가 순서대로 남았다. 도구 자체는 먼저 `--fast`(3·10·20초)로 11/11을 확인한 뒤 실제 값으로 돌렸다.

점검 SQL `eval/sql/memory-health-check.sql` 11번("failed 뒤 막힌 작업")을 실험 뒤 로컬 DB에 돌리면 사용자 9001 · 캐릭터 1 · 막힌 작업 1건 · failed 작업 389가 나온다. 운영에서 이 표에 행이 있으면 그 사용자의 새 기억이 멈춰 있는 것이다.

## 해석

1. **규칙은 적힌 대로 움직인다.** 단위 테스트의 가짜 시계와 실제 시간 사이에 차이가 없었다. 재시도 간격은 DB에 적힌 예약 시각 기준으로 정확하고, 예약 뒤 다시 집기까지는 워커 주기(2초) 안이다.
2. **회수된 작업은 바깥에서 `queued`로 보이지 않는다.** `recover_stale`과 `claim_next`가 같은 주기 안에서 연달아 돌아 `queued`는 수 ms다. 운영 점검에서 "회수됐는가"는 `queued`가 아니라 `attempts`가 올라갔는지(C-lease는 1→2)로 봐야 한다.
3. **실패 원인이 코드만 남는다.** `failed` 행의 `result`는 `{"error": "MEMORY_EXTRACTION_UNAVAILABLE", "attempt": 3}`뿐이다. 게이트였는지 추출이었는지, network였는지 timeout이었는지는 워커 로그에만(그마저 코드만) 있다. 운영에서 원인을 보려면 `ExtractionError`의 메시지("gate 모델 호출에 실패했습니다: network")를 `result.error_detail`로 함께 적는 작은 변경이 필요하다(제안, 후속).
4. **failed 뒤 멈춤은 설계대로 "사람이 풀 때까지"다.** 이번 실험에서 A-wait은 10분 넘게 기다렸고 자동으로 풀리지 않는다. 그 정책 제안은 아래.

## 제안 (전략 §5.4에 같이 적음, 결정 전)

- **failed 뒤 멈춤**: 자동 해제는 두지 않는다(옛 날짜 승계 문제를 다시 열기 때문). 대신 점검 SQL 11번으로 막힌 사용자를 보고, 운영자 명령 두 개를 후속 작은 티켓으로 만든다. 다시 시도(`failed → queued`, attempts 0)와 건너뛰기(`failed → done`, `result.skipped = "operator"`). 운영 7일 실패 0건이라 사람이 볼 수 있는 규모다. 사용자가 늘어 failed가 하루 몇 건씩 나오면 자동 규칙(예: 24시간 뒤 자동 건너뛰기 + WARNING)을 -318과 함께 정한다.
- **failed 행 payload 보관**: `retry`·`failed`에서는 재시도 재료라 유지하고, failed가 된 지 30일이 지나면 payload만 NULL로 비운다(행·result는 남김). 원문 영구 보관처는 `public.messages`다. 구현은 `recover_stale` 옆 하루 1회 정리(후속 작은 티켓). 회원 탈퇴 즉시 삭제는 탈퇴 정리 티켓.
- **운영 지표**: 점검 SQL 10번(상태별 미완료 수·가장 오래된 작업 나이·만료된 lease 수)이 "워커가 죽었는가"를 본다. `running`에 `lease_expired > 0`이 주기 2회 이상 지속되거나 `registered`의 나이가 600초를 크게 넘으면 워커가 멈춘 것이다.

## 한계·안 잰 것

- 실패 한 가지 형태(연결 거부)만 썼다. GMS가 5xx·타임아웃을 돌려주는 형태는 실패 코드가 같아 전이는 동일하지만, 처리 시간(타임아웃 25초)은 다르다.
- "죽은 워커"는 DB 상태를 흉내 낸 것이다. 처리 도중(추출 LLM 호출 중) 프로세스를 실제로 죽이는 경우는 하지 않았다. 그 경우도 lease 기준 회수라 같은 경로지만, 추출이 두 번 돌면 `already_processed`가 중복을 막는지는 -229 단위 테스트에만 있다.
- 워커 1개다. 여러 워커의 SKIP LOCKED 동시성은 -318에서.
- 로컬 DB(도커, 같은 PC)라 DB 시각과 PC 시각 차이는 없었다. 운영은 한 EC2 안이라 같다.

## 뒷정리

- 로컬 `ai.memory_jobs`에 테스트 사용자 9001~9004 행 5개가 남아 있다(failed 1, queued 1, done 3). 도구를 다시 돌리면 시작할 때 지운다. 수동으로 지우려면 `DELETE FROM ai.memory_jobs WHERE user_id BETWEEN 9001 AND 9004;`.
- `.gitignore`에 `eval/results/*.log`를 추가했다(도구가 띄운 워커 로그).
