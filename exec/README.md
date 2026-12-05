# 피치톡 포팅 매뉴얼

기준일: 2026-11-18 (KST).

GitLab 소스의 빌드·배포·외부 서비스 설정·DB 복원·시연 절차를 정리한다. 소스코드는 `exec`에 중복 복사하지 않는다.

## 기준 버전

| 항목 | 값 |
| --- | --- |
| 앱·운영 API/AI/Batch 소스 | `5bfa87cb8162f3106517322fef8f968908f6527c` |
| APK | `peachtalk-server-1.0.0-v18.apk` / versionName 1.0.0 / versionCode 18 |
| APK 크기 | 214,436,660 bytes |
| APK SHA-256 | `42EEC17D20FB9287D2AE2DFE276206E47B1EE97A27D60735D141342180A5F497` |
| 패키지 | `com.peachtalk.app` |
| 운영 DB 이력 | Flyway V25 / Alembic 0005 |
| 공개 API | `https://k15c109.p.ssafy.io/api` |
| 관리자 웹 | `https://k15c109.p.ssafy.io/admin/` |

APK 원본 해시와 운영 이미지 revision·DB 이력은 기준일에 확인했다. 릴리스 파일의 과거 배포 실패 기록은 현재 운영 상태와 구분한다. v18 테스트 결과는 252개 통과·1개 실패이며 상세는 검증 문서를 참고한다.

## 문서

1. [빌드·배포](01-build-and-deploy.md)
2. [환경변수·설정 파일](02-configuration.md)
3. [외부 서비스](03-external-services.md)
4. [DB 마이그레이션·덤프·복원](04-database.md)
5. [시연 시나리오·준비 SQL](05-demo-scenario.md)
6. [검증 결과와 남은 항목](06-verification.md)

전체 이미지 ID와 APK 검증 정보는 [release-baseline.json](release-baseline.json), 마이그레이션 목록과 덤프 준비 상태는 [DB 자료](db/README.md)에 있다.

## 제출 준비

운영 DB의 V25·Alembic 0005는 적용 완료 상태다. 보류 중인 것은 제출용 DB 준비(필요한 마이그레이션 포함)와 덤프 생성·복원 검증이다. DB 덤프 파일은 아직 없다. 최신 APK 실기기 시연·화면 캡처·신규 환경 전체 재현도 추가 검증이 필요하다.

APK는 담당자의 지정 배포 폴더에 보관하며 위 해시로 식별한다. 실제 비밀값과 운영 원본 DB 덤프는 Git에 넣지 않는다. 제출용 DB 데이터와 S3 자산은 별도로 준비한다.

기존 아키텍처 문서에는 배포·TTS 등이 예정으로 남아 있으므로 실행 환경은 이 매뉴얼의 기준일과 실제 배포 설정으로 확인한다.
