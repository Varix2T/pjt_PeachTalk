# 인프라 Jira 스토리 참조 기준

- 기준일: 2026-10-26. Jira `S15P31C109`의 현재 스토리 본문과 범위로 대조했다.
- 기존 9개 기준 티켓은 36개 독립 스토리로 분할 후 삭제됐다. 아래 이전 번호는 이관 이력용이며 삭제된 Jira 페이지로 연결하지 않는다.
- 진행 상태·포인트·스프린트는 Jira를 기준으로 확인한다. 문서/MR 병합은 실행 입력 확보·실제 EC2 배포·기능 검증 완료를 뜻하지 않는다.
- 기존 MR !36·!49·!51은 dev에 병합됐다. 브랜치명·과거 커밋·날짜별 개발 로그의 이전 번호는 당시 이력이며 현재 작업 지시가 아니다.

## 이전 범위와 현재 실행 스토리

| 이전 번호(삭제됨) | 현재 독립 스토리와 범위 |
| --- | --- |
| 62 | [150번](https://ssafy.atlassian.net/browse/S15P31C109-150) BE 서버 설정·외부 연동 입력 인수<br>[152번](https://ssafy.atlassian.net/browse/S15P31C109-152) Batch 코드·실행·예약 조건 인수<br>[154번](https://ssafy.atlassian.net/browse/S15P31C109-154) BE 인수 자료·미수령 목록 최종 대조 |
| 64 | [155번](https://ssafy.atlassian.net/browse/S15P31C109-155) 서버 DB 권한·마이그레이션 명세 확인<br>[156번](https://ssafy.atlassian.net/browse/S15P31C109-156) Redis 보존·인증·메모리 요구 인수<br>[157번](https://ssafy.atlassian.net/browse/S15P31C109-157) DB·Redis 백업·복구 검증 절차 정리 |
| 65 | [158번](https://ssafy.atlassian.net/browse/S15P31C109-158) 모바일 서버 주소·실행 환경 적용 방법 인수<br>[160번](https://ssafy.atlassian.net/browse/S15P31C109-160) 관리자 웹 빌드·라우팅 또는 배포 제외 합의 |
| 69 | [161번](https://ssafy.atlassian.net/browse/S15P31C109-161) EC2 SSH 접속·사용 권한 확인<br>[163번](https://ssafy.atlassian.net/browse/S15P31C109-163) EC2 OS·자원·시간 상태 점검<br>[164번](https://ssafy.atlassian.net/browse/S15P31C109-164) 기존 서비스·포트·방화벽 제한 점검 |
| 70 | [165번](https://ssafy.atlassian.net/browse/S15P31C109-165) Docker·Compose 동작 및 테스트 실행 확인<br>[166번](https://ssafy.atlassian.net/browse/S15P31C109-166) 서버 배포 경로·비밀 설정 보관 위치 준비<br>[167번](https://ssafy.atlassian.net/browse/S15P31C109-167) 컨테이너 로그 회전·보관 설정 확인 |
| 71 | [168번](https://ssafy.atlassian.net/browse/S15P31C109-168) EC2 서버용 Compose·설정 주입 구성<br>[169번](https://ssafy.atlassian.net/browse/S15P31C109-169) 서버 DB·Redis 기동·초기화·연결 검증<br>[170번](https://ssafy.atlassian.net/browse/S15P31C109-170) 서버 AI 기동·헬스·DB 연결 검증<br>[171번](https://ssafy.atlassian.net/browse/S15P31C109-171) 서버 BE 기동·DB·Redis 연결 검증<br>[172번](https://ssafy.atlassian.net/browse/S15P31C109-172) BE–AI 실제 요청·로그 기반 오류 수정 협업<br>[173번](https://ssafy.atlassian.net/browse/S15P31C109-173) Batch 별도 실행 단위·설정 구성<br>[174번](https://ssafy.atlassian.net/browse/S15P31C109-174) Batch 실행·중복 방지·종료·재시작 검증<br>[175번](https://ssafy.atlassian.net/browse/S15P31C109-175) 회원 이미지 S3 서버 설정·실제 연동 검증<br>[176번](https://ssafy.atlassian.net/browse/S15P31C109-176) TTS 합성·S3 저장·앱 재생 연결 검증<br>[177번](https://ssafy.atlassian.net/browse/S15P31C109-177) 재배포·재기동 데이터 보존·분리 복구 시험<br>[178번](https://ssafy.atlassian.net/browse/S15P31C109-178) 최종 배포 결과·로그·재실행 방법 인계 |
| 133 | [179번](https://ssafy.atlassian.net/browse/S15P31C109-179) Jenkins 수신 경로·웹훅 인증 준비<br>[180번](https://ssafy.atlassian.net/browse/S15P31C109-180) Push·MR 필터·SHA·중복 방지 구성<br>[181번](https://ssafy.atlassian.net/browse/S15P31C109-181) 실제 웹훅 정상 수신·성공 보고 검증<br>[182번](https://ssafy.atlassian.net/browse/S15P31C109-182) 실제 웹훅 실패·중단·정리 보고 검증 |
| 138 | [183번](https://ssafy.atlassian.net/browse/S15P31C109-183) S3 사용 권한·서비스 저장 요구 확인<br>[184번](https://ssafy.atlassian.net/browse/S15P31C109-184) 이미지·음성 경로·접근 방식 합의<br>[185번](https://ssafy.atlassian.net/browse/S15P31C109-185) S3 자원·최소 권한·설정 전달 구성<br>[186번](https://ssafy.atlassian.net/browse/S15P31C109-186) S3 이미지·음성 허용·차단·삭제 시험 |
| 139 | [187번](https://ssafy.atlassian.net/browse/S15P31C109-187) SES 권한·리전·발신자·제한 확인<br>[188번](https://ssafy.atlassian.net/browse/S15P31C109-188) SES 발신자 검증·발송 권한·설정 전달<br>[189번](https://ssafy.atlassian.net/browse/S15P31C109-189) SES 허용 대상 실제 발송·수신 확인 |

## 문서에서 사용하는 연결

- BE 서버 설정은 150번, Batch 실행 자료 인수는 152번, 인수 자료·미수령 대조는 154번이다. 실제 Batch 구성·실행 검증은 173·174번에서 수행한다.
- DB 권한·마이그레이션 명세는 155번, Redis 업무·보존·인증·메모리 요구는 156번, 백업·복구 절차는 157번이다. 실제 서버 기동·연결은 169번, 분리 복구 시험은 177번이다.
- 모바일 환경 적용 안내는 158번, 관리자 웹 빌드·라우팅 또는 배포 제외 합의는 160번이다. 인수 문서 작성과 앱/관리자 기능 구현을 구분한다.
- EC2 점검은 161·163·164번, 호스트 실행 환경은 165·166·167번, 서버용 Compose 이후 서비스별 배포·연결·인계는 168~178번이다. 선행 조건은 각 Jira 본문을 따른다.
- Jenkins 연결 준비·수동 결과 보고 검증은 완료된 116번을 재사용한다. 실제 웹훅은 179~182번이며 수동 Replay 성공을 실수신 검증으로 대체하지 않는다.
- S3 기반은 183~186번, 회원 이미지·TTS 실제 서비스 연동은 175·176번, SES 환경·허용 대상 발송 확인은 187~189번이다. BE·AI·FE 기능 코드를 인프라에서 대신 작성하지 않는다.

## 기록 보존 원칙

날짜별 개발 로그와 주간 KPT는 작성 당시의 작업 번호·검증 결과를 보존한다. 파일 상단의 이 문서 연결로 현재 스토리를 안내하고, 과거 테스트 수치·완료/미완료 표현을 오늘의 실행 결과나 Jira 상태로 바꾸지 않는다. 새로 발견한 미수령 항목은 관련 스토리에서 확인하며 임의 완료 처리하지 않는다.
