# Redis 최신 업무·운영 입력 인수 — 2026-10-29 [S15P31C109-156]

> 아래 표는 10월 29일 인수 기록이다. 코드 링크는 현재 모듈 경로로 연결한다. 서버 계정·권한과 Redis 인증·정책 구성은 [현재 서버 안내](../deploy/README.md), 현재 Flyway 범위(V1~V10)와 적용 검증 구분은 [DB·Redis 인수 안내](db-redis-runtime-handoff.md)를 우선한다.

- 기준: 원격 dev `ed765f9ce94556295be1b840a3e07c3b364c9f5d`. Jira 156번과 완료된 89·95·96번 정책, 반영 코드를 대조했다.
- 근거 MR: [!76](https://lab.ssafy.com/s15-final/S15P31C109/-/merge_requests/76) Refresh 저장/회전(aed513f), [!77](https://lab.ssafy.com/s15-final/S15P31C109/-/merge_requests/77) 로그아웃/503(5a962dc), [!91](https://lab.ssafy.com/s15-final/S15P31C109/-/merge_requests/91) 탈퇴 정리, [!72](https://lab.ssafy.com/s15-final/S15P31C109/-/merge_requests/72) 중복 요청 설계.
- MR 본문·리뷰 재조회는 로그인 만료로 미확인이다. 병합 이력·실제 코드·Jira 확정 정책을 근거로 하며 구현 존재와 이번 실행 성공을 구분한다. 설정·업무 코드·Redis·서버는 변경하지 않는다.

## 확보 완료 — 미수령에서 제외

| 항목 | 현재 확보한 내용 | 근거·제공자 |
| --- | --- | --- |
| 용도·저장값 | 회원가입/로그인/재발급 시 Refresh Token 유효 키 저장, 회전 시 이전 키 소비, 기기별 로그아웃·회원별 전체 키 삭제. 토큰 원문은 저장하지 않고 값은 문자열 1 | [RefreshTokenService](../../backend/api/src/main/java/com/peachfive/peachtalk/user/service/RefreshTokenService.java), 김은혜 |
| 키 규칙 | refresh:{memberId}:{tokenId}. 로그인 기기마다 tokenId를 분리 | 위 서비스·[실제 Redis 테스트](../../backend/api/src/test/java/com/peachfive/peachtalk/user/RefreshTokenServiceTest.java) |
| TTL | jwt.refresh-token-expires-in=1209600초(14일), 저장 시 TTL 설정. 만료 자동 삭제, 별도 만료 정리 불필요 | [application.properties](../../backend/api/src/main/resources/application.properties), 테스트의 저장 직후 TTL 검증 |
| 회전·동시 재사용 | consume은 키 삭제에 성공한 한 요청만 true. 이미 사용/삭제/만료된 Refresh는 재사용할 수 없음 | RefreshTokenService.consume·[AuthService](../../backend/api/src/main/java/com/peachfive/peachtalk/user/service/AuthService.java), Jira 95 완료 |
| 키 유실 시 동작 | 서명 유효 여부와 별개로 Redis에 키가 없으면 재발급 401 INVALID_REFRESH_TOKEN. 앱은 재로그인. 이미 발급한 Access Token을 즉시 폐기하는 것은 아님 | AuthService.reissue, [AuthReissueTest](../../backend/api/src/test/java/com/peachfive/peachtalk/user/AuthReissueTest.java) |
| 연결/시간 초과 | RedisConnectionFailureException·QueryTimeoutException은 503 SERVICE_UNAVAILABLE로 변환. 일반 가입/로그인/재발급/로그아웃 경로의 저장 실패를 성공으로 응답하지 않음. 모든 종류의 Redis 오류가 503이라는 뜻은 아님 | [GlobalExceptionHandler](../../backend/api/src/main/java/com/peachfive/peachtalk/common/exception/GlobalExceptionHandler.java), [오류 테스트](../../backend/api/src/test/java/com/peachfive/peachtalk/common/exception/GlobalExceptionHandlerTest.java) |
| 탈퇴 커밋 후 실패 | 회원 상태 변경은 유지하고 Redis 전체 키 삭제 실패는 WARN 기록. 다른 후처리도 별도 예외 처리 | [MemberService](../../backend/api/src/main/java/com/peachfive/peachtalk/user/service/MemberService.java), 김은혜 |
| 블랙리스트 | Access Token 블랙리스트는 두지 않음. Access는 최대 30분 유효. 과거 블랙리스트 용도 설명을 현재 정책으로 쓰지 않음 | Jira 89·96 완료 정책, AuthService.logout, [AuthLogoutTest](../../backend/api/src/test/java/com/peachfive/peachtalk/user/AuthLogoutTest.java) |
| 보존 기초 | BE의 재시작 후 보존 희망·소규모 예상 답변 확보. 로컬 Redis 7.4·AOF(--appendonly yes)·peachtalk-redis-data:/data, 내부 redis:6379 | [로컬 Compose](../compose.local.yaml), 기존 인수 기록. 운영 승인/실측/무손실 보장과 구분 |

위 키·TTL·유실/연결 실패 처리는 더 이상 BE 미수령 질문 목록에 넣지 않는다. 실제 운영에서 해당 정책을 수용하는지와 서버 적용은 별도로 확인한다.

## 설계·구현·운영 정책 구분

- [중복 요청 설계](../../backend/docs/chat-duplicate-request.md)의 chat:lock:{conversationId}, TTL=AI 타임아웃+30초(현재 설계 60초), 소유값 확인 후 해제는 설계 근거다. 현재 ChatService에 잠금 구현과 V6 SQL이 없으므로 이미 동작하는 Redis 키로 집계하지 않는다.
- 메시지 재시도 중복 방지·Redis 카운터는 해당 담당자의 구현/합의 범위다. 인프라가 대신 구현하거나 신규 필수 기능으로 요구하지 않는다.
- CI Redis는 폐기용 구성이다. 로컬 AOF·영속 볼륨 결과와 CI 임시 Redis, 운영 보존 정책을 서로 대체하지 않는다.

## 남은 입력·제공자·다음 확인

| 입력 | 현재 상태 | 제공자·다음 확인 | 후속 |
| --- | --- | --- | --- |
| 운영 이미지 | Redis 7.4 로컬 검증값 확보, 최종 운영 이미지/digest 선택은 대기 | 채원이 BE 호환 요구와 대조, 168·169 구성 전 | 168·169 |
| 인증·주입 | 프로젝트 예시/설정에는 host/port만 명시. 운영 인증과 BE의 실제 주입 조합은 미확정. REDIS_PASSWORD가 매핑됐다고 쓰거나 Spring 표준 외부 설정 가능성까지 불가능하다고 단정하지 않음 | 채원·김은혜 등 BE, 인증 활성화 전 서버/클라이언트 입력을 함께 검증 | 168·169·171 |
| 지속성 | AOF·볼륨 기준안과 보존 희망 확보. 운영 AOF 세부·재기동/장애 유실 수용 범위는 승인 대기 | 채원 구성안·BE 업무 영향 확인, 169번 적용 전 | 156·169·177 |
| 데이터량·메모리/제거 | 소규모 예상이라는 기존 답변은 확보. 활성 사용자·기기 기준 정량 추정, maxmemory·제거 정책은 미확정 | 김은혜 등 BE/팀의 사용량 가정과 채원의 EC2 자원 배분을 함께 대조. 임의 수치를 확정하지 않음 | 156·168·169 |
| 운영 유실 영향 수용 | 키 유실 시 재발급 실패/재로그인이라는 코드 동작은 확보. 이를 운영 장애/제거 정책에서 허용하는 범위는 합의 대기 | 채원·BE, 지속성·제거 정책 확정 전 | 156·169·177 |

다음 확인은 담당자가 약속한 날짜가 아닌 적용 전 확인 지점이다. 기존 질문을 중복 발송하지 않으며 미정 값은 대기로 기록한다. 실제 인증값은 166번 원칙에 따라 제한 경로/Jenkins Credentials로 필요한 단계에만 주입한다.

## 완료 판단·검증 한계

156번 완료 기준은 항목별 확보/대기·제공자·서버 적용 입력 정리다. 위 업무 규칙은 확보로 갱신하고 남은 운영 정책은 대기로 기록한다. 실제 Redis 운영 기동·인증·보존 확인은 169·171번, 백업/복구 절차는 157번·실제 시험은 177번이다. 모든 정책 값을 지금 확정하거나 실제 운영 장애 시험을 새 완료 조건으로 요구하지 않는다.

문서 리뷰·dev 반영·Jira 본문 대조 후 채원 확인을 받아 완료 여부를 판단한다. 이번 작업에서 상태·포인트·담당·스프린트 변경, 서버/앱/CI/유료 API 실행은 하지 않는다. 기존 ssafy·Jenkins·서버 데이터와 설정을 보존한다.
