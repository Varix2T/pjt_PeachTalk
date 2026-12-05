# 피치톡 시스템 아키텍처 (현재 기준: v1, 2026-10-19)

다이어그램: `architecture_latest.png` (같은 버전)

## 한눈에 보기

AWS EC2 한 대에 Docker Compose로 컨테이너 5개를 올린다. 클라이언트는 팬용 React Native 앱과 관리자용 브라우저 두 가지이며, 모든 요청은 nginx를 거친다.

```
RN 앱(팬) ──HTTPS──▶ nginx ──/api──▶ Spring Boot(메인 API) ──대화 요청──▶ FastAPI(AI)
브라우저(관리자) ─HTTPS─▶ nginx ──/admin─▶ 관리자 웹(React 정적 파일)

Spring Boot(배치) ──계획 생성──▶ FastAPI(AI)
Spring Boot(배치) ──푸시 발송──▶ FCM ──▶ 앱

메인 API · 배치 · FastAPI ──▶ PostgreSQL + pgvector
FastAPI ──▶ LLM API / TTS API / S3(mp3 업로드)
메인 API ──▶ 결제 API(인앱결제 영수증 검증)
Jenkins ──배포──▶ EC2 (GitLab 빌드·배포)
```

## 구성 요소

### EC2 내부 컨테이너

| 컨테이너 | 기술 | 역할 |
| --- | --- | --- |
| nginx | nginx | 리버스 프록시. `/api`는 메인 API, `/admin`은 관리자 웹 정적 파일 |
| 메인 API 서버 | Spring Boot | 회원·인증, 채팅(메시지 저장 후 FastAPI에 대화 요청), 구독·인앱결제 영수증 검증, 관리자 API. PostgreSQL 저장·조회 |
| 배치 서버 | Spring Boot + Spring Batch | 선제발화 계획 생성·저장, FastAPI에 메시지 생성 요청, FCM 푸시 발송 |
| AI 서비스 | FastAPI (Python) | LLM 호출(답변 생성), 장기기억 검색(pgvector), TTS 호출 후 mp3를 S3에 업로드 |
| DB | PostgreSQL + pgvector | 관계형 데이터(회원·대화·구독·신고 등)와 기억 임베딩을 한 DB에서 관리 |

관리자 웹(React)은 별도 서버 없이 빌드된 정적 파일을 nginx가 `/admin`으로 서빙한다.

### 외부 서비스

| 서비스 | 호출 주체 | 용도 |
| --- | --- | --- |
| LLM API | FastAPI | 캐릭터 페르소나 기반 답변 생성 |
| TTS API | FastAPI | 캐릭터별 음성 합성 |
| S3 | FastAPI (업로드), 앱 (URL 재생) | 음성 mp3 저장 |
| FCM | 배치 서버 | 선제발화 푸시 알림 |
| 결제 API | 메인 API | 인앱결제 영수증 검증 |
| Jenkins | - | GitLab 소스 빌드·EC2 배포 |

## 주요 흐름

1. 채팅: 앱 → nginx `/api` → 메인 API가 사용자 메시지를 저장 → FastAPI에 대화 요청 → FastAPI가 pgvector에서 관련 기억을 검색하고 LLM 호출 → 답변 저장·반환, 필요 시 TTS 합성 후 S3 업로드.
2. 선제발화: 배치 서버가 일정·기억을 바탕으로 계획을 생성·저장 → FastAPI에 메시지 생성 요청 → FCM으로 푸시 → 앱이 알림을 눌러 해당 대화로 이동.
3. 관리자: 브라우저 → nginx `/admin` 정적 파일 → 관리자 웹이 메인 API를 호출해 캐릭터·회원·대화·구독·신고 현황을 관리.

## 설계 규칙

- 모든 기능은 외부 IP 캐릭터를 추가할 수 있도록 확장 가능하게 만든다. 캐릭터 정보(이름·이미지·페르소나·음성 설정)는 코드에 하드코딩하지 않고 DB에서 관리하며, 관리자 웹에서 등록·수정한다. (CLAUDE.md 규칙)
- 모델 호출은 FastAPI 안에서 별도 연결부로 분리해 LLM·TTS 제공업체를 설정으로 바꿀 수 있게 한다.

## 아직 그림에 없거나 미확정인 것

- 입력·출력 안전 검사(금칙어·부적절 응답 필터)가 어느 컨테이너에 있는지 표시되지 않았다. 문자·음성·선제발화 세 경로에 같은 기준을 적용해야 하므로 FastAPI 안에 두는 안을 검토 중.
- 선제발화 메시지의 저장 경로. 배치 서버가 DB에 직접 쓰는지, 메인 API를 거치는지 미확정.
- 결제 수단. 그림은 인앱결제 검증으로 그려져 있으나 등급별 한도·시험 결제 범위는 미확정.
- 앱 배포 경로(APK 빌드·내부 배포)는 그림에 없다.

## 변경 이력

| 버전 | 일자 | 내용 |
| --- | --- | --- |
| v1 | 2026-10-19 | 최초 초안. 앱 확정 이후 구성: nginx · Spring Boot ×2 · FastAPI · PostgreSQL+pgvector, 외부 LLM/TTS/S3/FCM/결제 API, Jenkins 배포 |

구버전은 `archive/`에 md·png 한 쌍으로 보관한다. 새 버전을 만들 때는 현재 `architecture_latest.*`를 `archive/architecture_vN.*`로 옮긴 뒤 교체한다.
