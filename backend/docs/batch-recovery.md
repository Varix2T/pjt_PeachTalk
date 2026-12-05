# Batch 중복 실행 및 중단 복구 (S15P31C109-174)

## 적용 범위

Batch 모듈만 변경한다. API/common의 채팅 잠금 구현, AI·장기기억·S3, public Flyway 스키마와 API 계약은 변경하지 않는다. 운영 적용은 별도이며 이 문서만으로 배포하거나 실제 알림을 보내지 않는다.

## 실행 보호

- `BatchExecutionGuard`는 Spring의 `JobOperator` 빈을 감싸 CLI와 예약의 start/restart 진입점을 함께 보호한다.
- PostgreSQL session advisory lock `(1347703880, 174)`을 획득한 실행만 진행한다. 같은 DB의 scan/send를 직렬화하므로 서로 다른 runAt도 경합하지 않는다. 잠금을 못 얻은 호출은 `BATCH_EXECUTION_BUSY`로 거절하며 실행 기록·업무 계획을 변경하지 않는다.
- **현재 동기 JobOperator 전용이다.** start/restart 반환 전 tasklet·커밋·푸시 callback·메타 기록 갱신이 완료되는 구성이 전제다. 비동기 TaskExecutor로 바꾸려면 이 보호 범위부터 다시 설계해야 한다. 직접 `Job.execute` 호출로 launcher를 우회하지 않는다.
- 잠금용 DB 연결 1개를 실행 동안 사용한다. 현재 기본 풀 외에 업무용 연결이 필요하므로 풀 크기를 1로 줄이지 않는다. pooled connection 반환만으로 session lock이 풀리지 않아 명시적으로 unlock하고, unlock 실패 시 물리 연결을 abort한다.

## 중단된 실행 복구

잠금 획득 뒤 기존 `proactiveScanJob`/`proactiveSendJob`의 STARTING·STARTED·STOPPING 실행과 그 미종료 step을 하나의 트랜잭션으로 FAILED 처리한다. 버전·종료 시각·복구 사유를 남긴다. 다른 Job 및 완료된 실행은 수정하지 않는다. 이때 plans/messages는 변경하지 않는다.

그 다음 Spring Batch가 같은 식별 파라미터의 실패 실행을 재시작할 수 있다. 이미 커밋된 SENT 계획은 발송 대상이 아니므로 다시 보내지 않는다. 완료된 동일 파라미터는 기존처럼 재실행이 거절된다. 예약 실행은 다음 주기에 새 runAt로 남은 PLANNED를 처리한다. 예약을 꺼 둔 상주 프로세스는 기동만으로 업무를 다시 실행하지 않으며, 다음 실제 실행 진입 시 복구한다.

**첫 운영 적용 시 기존 guard 없는 Batch를 먼저 중지하고 종료를 확인해야 한다.** 구·신 버전을 겹쳐 띄우면 새 잠금에 참여하지 않는 구버전의 실행 기록을 잘못 복구할 수 있다. 이 변경은 rolling overlap을 허용하는 변경이 아니다. 다중 인스턴스 확장을 위한 부하 분산 기능도 아니다.

## 대화 잠금

Batch 전용 `BatchReplyLock`이 기존 `chat:lock:{conversationId}`와 `proactive:` 접두사를 유지한다. TTL은 기존과 같은 AI 읽기 제한 + 30초다.

- Lua로 획득과 기존 소유자 분류를 원자적으로 처리한다.
- 실제 사용자 요청의 잠금이면 기존 정책대로 CANCELED 처리한다.
- Batch 잠금이면 PLANNED를 보존하고 `BATCH_PLAN_DEFERRED`로 이번 실행을 실패 처리한다. 즉시 반복하지 않으며 TTL 만료 후 같은 파라미터 또는 다음 예약으로 재시도할 수 있다. 만료 전에 재시도하면 다시 보류된다.
- 소유자 값에 실행별 UUID를 붙인다. DB 커밋/롤백 완료 후 Lua compare-and-delete로 자기 잠금만 해제한다. 이전 실행이 늦게 끝나도 새 소유자의 잠금을 지우지 않는다.

## 검증과 한계

격리된 로컬 PostgreSQL/Redis, HTTP stub 및 fake push로 중복·종료·재실행을 검증한다. 실제 FCM·GMS·S3·기억 API에 연결하지 않는다. 로그의 COMPLETED만 보지 않고 plan 상태, 메시지 수, fake push 수, 잔여 잠금 및 메타 실행 상태를 대조한다.

이 변경은 DB 메시지 커밋과 FCM 전달 사이의 원자성을 추가하지 않는다. 커밋 후 푸시 전 강제 종료, 실제 FCM 전달 중 장애 및 네트워크 분할은 별도 검증/설계 범위다. DB advisory session이 정상 유지되는 동기 실행과 프로세스 종료 복구를 검증하며 모든 분산 장애에서 exactly-once 알림을 보장하지 않는다.
