# 피치톡 시스템 아키텍처 (현재 기준: v3, 2026-10-21)

다이어그램:
- `architecture_latest.png` — 시스템 전체 구성 (v3, 2026-10-21)
- `chat-flow_latest.png` — 채팅 한 번의 처리 흐름 (v3, 2026-10-21). 메인 API 8단계 · FastAPI 6단계 · 스키마별 읽기·쓰기 · 정상/차단 분기

## 한눈에 보기

AWS EC2 한 대에 Docker Compose로 컨테이너 5개를 올린다. 클라이언트는 팬용 React Native 앱과 관리자용 브라우저 두 가지이며, 모든 요청은 nginx를 거친다.

```
RN 앱(팬) ──HTTPS──▶ nginx ──/api──▶ Spring Boot(메인 API) ──대화 요청──▶ FastAPI(AI)
브라우저(관리자) ─HTTPS─▶ nginx ──/admin─▶ 관리자 웹(React 정적 파일)

Spring Boot(배치) ──계획 생성──▶ FastAPI(AI)
Spring Boot(배치) ──푸시 발송──▶ FCM ──▶ 앱

메인 API · 배치 ──▶ PostgreSQL(public 스키마)
FastAPI ──▶ PostgreSQL(ai 스키마, pgvector)
FastAPI ──▶ SSAFY GMS(LLM 중계) / TTS API / S3(mp3 업로드)
메인 API ──▶ 결제 API(인앱결제 영수증 검증)
Jenkins ──배포──▶ EC2 (GitLab 빌드·배포)
```

## 구성 요소

### EC2 내부 컨테이너

| 컨테이너 | 기술 | 역할 |
| --- | --- | --- |
| nginx | nginx | 리버스 프록시. `/api`는 메인 API, `/admin`은 관리자 웹 정적 파일 |
| 메인 API 서버 | Spring Boot | 회원·인증, 채팅(서비스 이용 정책 검증 → 메시지 저장 → 페르소나·최근 대화 이력을 담아 FastAPI에 대화 요청 → 답변 저장 또는 차단 결과로 메시지 상태 변경), 구독·인앱결제 영수증 검증, 관리자 API. `public` 스키마 저장·조회 |
| 배치 서버 | Spring Boot + Spring Batch | 선제발화 계획 생성·저장, FastAPI에 메시지 생성 요청, FCM 푸시 발송 |
| AI 서비스 | FastAPI (Python) | 요청으로 받은 페르소나·대화 이력으로 답변 생성(SSAFY GMS 경유 LLM 호출), AI 입력·출력 안전성 검사와 차단 여부 판단, 장기기억 검색·추출·저장(`ai` 스키마, pgvector), TTS 호출 후 mp3를 S3에 업로드. `public` 스키마는 읽지 않는다 |
| DB | PostgreSQL + pgvector | `public` 스키마(회원·캐릭터·대화·구독·신고 등, 메인 API 소유)와 `ai` 스키마(장기기억·임베딩, FastAPI 소유)를 한 DB에서 관리 |

관리자 웹(React)은 별도 서버 없이 빌드된 정적 파일을 nginx가 `/admin`으로 서빙한다.

### 외부 서비스

| 서비스 | 호출 주체 | 용도 |
| --- | --- | --- |
| SSAFY GMS (LLM 중계) | FastAPI | 캐릭터 페르소나 기반 답변 생성. GMS를 거쳐 LLM 모델(예: Opus 5.5) 호출 |
| TTS API | FastAPI | 캐릭터별 음성 합성 |
| S3 | FastAPI (업로드), 앱 (URL 재생) | 음성 mp3 저장 |
| FCM | 배치 서버 | 선제발화 푸시 알림 |
| 결제 API | 메인 API | 인앱결제 영수증 검증 |
| Jenkins | - | GitLab 소스 빌드·EC2 배포 |

## 주요 흐름

1. 채팅 (그림: `chat-flow_latest.png`): 앱 → nginx `/api` → 메인 API가 토큰으로 사용자 확인 → 서비스 이용 정책 검증(플랜 권한·메시지 길이 등) → 같은 대화에서 답변 생성 중이면 거절 → 사용자 메시지 저장 → 최근 N턴 대화 이력과 캐릭터 페르소나를 `public`에서 조회 → FastAPI에 대화 요청(사용자 ID·캐릭터 ID·현재 메시지·대화 이력·페르소나를 요청에 담아 전달) → FastAPI가 AI 입력 안전성 검사 → `ai` 스키마에서 관련 기억 검색 → 프롬프트 조립 → SSAFY GMS 경유 LLM 호출 → AI 출력 안전성 검사 → 답변 또는 차단 판단을 반환 (기억 추출·저장은 응답 후 비동기로 처리) → 메인 API가 정상 답변이면 AI 메시지를 저장하고, 차단이면 사용자 메시지 상태를 차단으로 변경 → 앱에 응답. TTS 합성·S3 업로드는 이 흐름에 포함하지 않으며 나중에 별도로 붙인다.
2. 선제발화: 배치 서버가 일정·기억을 바탕으로 계획을 생성·저장 → FastAPI에 메시지 생성 요청 → FCM으로 푸시 → 앱이 알림을 눌러 해당 대화로 이동.
3. 관리자: 브라우저 → nginx `/admin` 정적 파일 → 관리자 웹이 메인 API를 호출해 캐릭터·회원·대화·구독·신고 현황을 관리.

## 설계 규칙

- 모든 기능은 외부 IP 캐릭터를 추가할 수 있도록 확장 가능하게 만든다. 캐릭터 정보(이름·이미지·페르소나·음성 설정)는 코드에 하드코딩하지 않고 DB에서 관리하며, 관리자 웹에서 등록·수정한다. (CLAUDE.md 규칙)
- 모델 호출은 FastAPI 안에서 별도 연결부로 분리해 LLM·TTS 제공업체를 설정으로 바꿀 수 있게 한다.
- 메인 API와 FastAPI가 같은 DB를 쓰지만 스키마로 소유를 나눈다. `public`은 메인 API·배치 서버만 읽고 쓰며, FastAPI는 `ai` 스키마만 읽고 쓴다. FastAPI가 필요한 `public` 데이터(페르소나·대화 이력 등)는 메인 API가 요청에 담아 전달한다. 결합도를 낮추고 책임을 분리하기 위한 규칙이다.
- 검증 책임 분리: 서비스 이용 정책 검증(사용자 플랜 권한, 메시지 길이 등)은 메인 API가, AI 입력·출력 안전성 검증(부적절한 AI 요청, 프롬프트 공격, 부적절한 응답)은 FastAPI가 맡는다. 차단 여부는 FastAPI가 판단하고, 메인 API는 그 결과를 받아 메시지 상태를 변경한다.

### 테이블별 읽기·쓰기 주체

| 데이터 | 쓰기(등록·수정) | 읽기 |
| --- | --- | --- |
| 캐릭터·페르소나 | 메인 API(관리자 API 경유) | 메인 API (FastAPI에는 요청으로 전달) |
| 회원·구독·결제 | 메인 API | 메인 API |
| 대화 메시지 | 메인 API(사용자 메시지·AI 답변·차단 상태 모두) | 메인 API (FastAPI에는 요청으로 전달) |
| 장기기억·임베딩(`ai` 스키마, pgvector) | FastAPI | FastAPI |
| 선제발화 계획 | 배치 서버 | 배치 서버 (저장 경로는 미확정, 아래 참고) |

## 아직 그림에 없거나 미확정인 것

- 메인 API ↔ FastAPI 대화 요청·응답 JSON 계약(페르소나·대화 이력·현재 메시지를 담는 구조, 답변·차단 판단을 돌려주는 구조). 이 계약이 정해져야 FastAPI 쪽이 가짜 JSON으로 먼저 작업할 수 있다.
- 금칙어 검사가 서비스 이용 정책(메인 API)과 AI 안전성 검사(FastAPI) 중 어느 쪽인지.
- 선제발화 메시지의 저장 경로. 배치 서버가 DB에 직접 쓰는지, 메인 API를 거치는지 미확정.
- 결제 수단. 그림은 인앱결제 검증으로 그려져 있으나 등급별 한도·시험 결제 범위는 미확정.
- 앱 배포 경로(APK 빌드·내부 배포)는 그림에 없다.

## 변경 이력

| 버전 | 일자 | 내용 |
| --- | --- | --- |
| v1 | 2026-10-19 | 최초 초안. 앱 확정 이후 구성: nginx · Spring Boot ×2 · FastAPI · PostgreSQL+pgvector, 외부 LLM/TTS/S3/FCM/결제 API, Jenkins 배포 |
| v2 | 2026-10-20 | 캐릭터 페르소나는 FastAPI가 DB에서 직접 조회(메인 API는 ID와 입력값만 전달). 테이블별 읽기·쓰기 주체 표 추가. 그림은 v1 그대로(FastAPI→DB 화살표 라벨에 "페르소나 조회" 추가 필요) |
| v3 | 2026-10-21 | v2를 뒤집어 FastAPI는 `public`을 읽지 않고 `ai` 스키마만 사용. 페르소나·대화 이력은 메인 API가 요청에 담아 전달. 검증 책임 분리(이용 정책은 메인 API, AI 안전성·차단 판단은 FastAPI, 상태 변경은 메인 API). AI 답변 저장은 메인 API. 기억 추출·저장은 응답 후 비동기. LLM 호출은 SSAFY GMS 경유. 채팅 흐름에서 TTS 제외. 채팅 흐름 그림 `chat-flow_latest.png` 추가. 전체 구성 그림도 v3로 다시 그림(DB를 public·ai 스키마로 분리, 메인 API→FastAPI 요청 내용 표기, SSAFY GMS·AI 모델 표기, TTS·S3는 후속으로 점선) |

구버전은 `archive/`에 md·png 한 쌍으로 보관한다. 새 버전을 만들 때는 현재 `architecture_latest.*`를 `archive/architecture_vN.*`로 옮긴 뒤 교체한다. 채팅 흐름 그림이 바뀌면 `chat-flow_latest.png`를 `archive/chat-flow_vN.png`로 같은 방식으로 보관한다.
