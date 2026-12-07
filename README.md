# 피치톡 (PeachTalk)

> 버추얼 캐릭터가 팬과 나눈 대화를 기억하고, 자신의 말투로 대화를 이어가는 모바일 팬채팅 서비스입니다.

## 프로젝트 소개

팬은 좋아하는 캐릭터의 새 콘텐츠를 기다리거나 직접 말을 걸어야 다음 만남을 시작할 수 있습니다. 피치톡은 피치파이브의 캐릭터 ‘피치걸스’가 팬의 이야기를 기억하고 먼저 안부를 묻는 경험을 만들기 위해 기획했습니다. 캐릭터마다 다른 말투와 성격을 유지하면서, 전에 이야기한 취향이나 일정을 다음 대화에 이어 씁니다.

### 니아의 선제 메시지와 신곡 링크

니아가 먼저 보낸 알림을 누르면 대화방이 열립니다. 메시지의 ‘PV 보러 가기’를 누르면 피치걸스 유튜브 채널로 이동합니다.

<img src="docs/images/proactive-song.gif" alt="니아의 알림을 열고 신곡 링크를 눌러 피치걸스 유튜브 채널로 이동하는 모습" width="300">

### 캐릭터별 대사 재생 (TTS)

아래 GIF는 무음으로 재생됩니다.

| 니아 | 아야 | 코미 |
| :---: | :---: | :---: |
| <img src="docs/images/nia-tts.gif" alt="니아의 대사 재생 화면" width="230"> | <img src="docs/images/aya-tts.gif" alt="아야의 대사 재생 화면" width="230"> | <img src="docs/images/komi-tts.gif" alt="코미의 대사 재생 화면" width="230"> |

### 대화방 배경음악 설정

| 니아 | 코미 |
| :---: | :---: |
| <img src="docs/images/nia-bgm.gif" alt="니아 대화방의 소리 설정에서 배경음악을 켜는 모습" width="300"> | <img src="docs/images/komi-bgm-tts.gif" alt="코미 대화방에서 배경음악을 설정하고 음성 대사를 재생하는 모습" width="300"> |

### 대화 보상으로 받는 포토카드

코미와 나눈 대화가 일정 횟수에 도달하면 포토카드를 받습니다. 보상 화면에서 사진첩을 열어 지금까지 모은 카드도 확인할 수 있습니다.

<img src="docs/images/chat-photocard.gif" alt="코미와 대화한 뒤 포토카드를 받고 사진첩을 열어 보는 모습" width="300">

## 주요 기능

- **캐릭터별 대화** — 팬이 캐릭터를 선택해 메시지를 보내면 해당 캐릭터의 페르소나와 대화 맥락에 맞춰 답합니다.
- **장기기억과 선제 메시지** — 대화에서 얻은 기억을 다음 응답에 활용하고, 팬과 나눈 일정에 맞춰 캐릭터가 먼저 말을 걸 수 있습니다.
- **팬 활동과 구독** — 대화를 통해 모은 포토카드를 사진첩에서 확인하고 구독 플랜을 관리합니다.
- **운영자 웹** — 캐릭터와 회원, 구독 현황, 선제 메시지 발송 내역을 조회합니다. [시연 시나리오](exec/05-demo-scenario.md)

## 담당 역할

**김채원 · 인프라 구축 및 배포**

### 개발 PC에서 API와 AI 서비스를 함께 실행하는 환경

PostgreSQL·Redis와 두 서버를 Docker Compose로 묶고, 서비스별 포트와 시작 순서를 구성했습니다. 팀원이 같은 구성으로 실행할 수 있도록 AI와 메인 API의 상태 확인 경로를 문서화하고, 컨테이너 기동과 DB 연결을 검증했습니다. [로컬 인프라 구성](infra/README.md)

### 변경 사항의 빌드부터 서버 반영까지

Jenkins에서 테스트·이미지 빌드로 이어지는 절차와 EC2 배포 구성을 정리했습니다. 새 API·AI 조합을 먼저 기동해 확인하고 Nginx의 요청 대상을 전환하는 방식으로, 어떤 산출물이 서비스되고 있는지 추적할 수 있도록 했습니다. [배포 전환 과정](infra/docs/rolling-deployment.md) · [인프라 작업 기록](infra/Infra_dev_log)

## 기술 스택

| 영역 | 기술 | 사용 목적 |
| --- | --- | --- |
| 팬 앱·관리자 웹 | Expo SDK 57, React Native, React, Vite, TypeScript | 모바일 채팅과 알림, 브라우저 운영 화면 |
| API·배치 | Java 21, Spring Boot, Spring Batch | 인증, 메시지 저장, 구독, 선제 메시지 예약·발송 |
| 대화·기억 | Python 3.11, FastAPI, LLM, PostgreSQL·pgvector | 응답 생성, 기억 추출, 임베딩 검색 |
| 연동·운영 | Redis, FCM, S3, Docker Compose | 대화방 잠금, 푸시 알림, 이미지·음성 저장, 서비스 실행 |

## 아키텍처 특징

`팬 앱 → Spring API → FastAPI의 기억 검색·응답 생성 → Spring API의 메시지 저장 → 팬 앱`

- **답변 생성과 기억 저장의 시점을 나눴습니다.** 현재 응답에 필요한 기억은 요청 중에 검색합니다. 대화가 끝난 뒤 추출할 기억은 작업 큐에 넣고 워커가 임베딩과 저장을 맡습니다. 팬이 새 답변을 받기까지 기다리는 경로에서 후처리를 덜어냅니다.
- **대화방 단위로 메시지 순서를 지킵니다.** 팬이 답변을 기다리는 사이에 예약 메시지가 들어올 수 있습니다. 메인 API와 배치가 같은 Redis 대화방 잠금을 사용해 두 응답이 뒤섞이는 일을 막습니다. [아키텍처와 채팅 처리 흐름](docs/architecture/architecture_latest.md)

## 저장소 구조

```text
frontend/     Expo 기반 팬 앱
admin-web/    React 기반 운영자 화면
backend/      메인 API, 배치 서버와 공통 모듈
ai-service/   캐릭터 응답, 안전성 검사, 장기기억과 워커
infra/        Docker 구성과 배포 도구
exec/         환경 설정, DB 준비, 시연·검증 절차
docs/         요구명세, 아키텍처, 팀 역할표
```

[현재 요구명세서](docs/specs/spec_latest.md) · [팀 구성과 담당](docs/team.md) · [팀 협업 규칙](CONTRIBUTING.md)

<details>
<summary>팀 개발 환경과 협업 문서</summary>

#### 프로젝트 문서

- [현재 요구명세서](docs/specs/spec_latest.md)
- [현재 아키텍처](docs/architecture/architecture_latest.md)
- [팀 구성과 담당](docs/team.md)
- [Git과 Jira 협업 규칙](CONTRIBUTING.md)
- [인프라 Jira 스토리 참조 기준](infra/docs/jira-story-map.md)
- [페르소나 대화 평가 기준](ai-service/app/persona/EVALUATION.md)
- [공통 기억 사례의 페르소나 채점 기준](ai-service/docs/persona-memory-evaluation.md)

#### Codex 시작하기

1. 설정이 반영된 저장소를 받고, 각자 복제한 저장소 루트를 Codex 프로젝트로 엽니다.
2. 새 채팅에서 아래 적용 확인 요청을 실행합니다.
3. 개인 선호사항이 필요하면 루트에 `AGENTS.local.md`를 작성합니다.
4. Jira를 사용하려면 Atlassian을 설치하고 본인 계정으로 인증합니다.

| 파일 | 역할 |
| --- | --- |
| [AGENTS.md](AGENTS.md) | Codex가 읽는 프로젝트 맥락과 작업 규칙 |
| [update-docs 스킬](.agents/skills/update-docs/SKILL.md) | 문서 갱신 시 사용하는 전체 절차 |
| `AGENTS.local.md` | 개인 선호사항. Git 제외, 없으면 생략 |
| `.gitignore` | 개인 설정 파일의 Git 제외 규칙 |

Codex 지침과 스킬은 Claude 파일 없이 사용할 수 있습니다. Claude 사용자는 기존 `CLAUDE.md`와 `.claude/skills/update-docs/SKILL.md`를 계속 사용합니다. `SKILL.md`는 Claude에도 있던 파일이며, Codex용은 `.agents/skills/` 경로에 있습니다.

#### 개인 설정

`AGENTS.local.md`에 담당 분야, 설명 방식, 작업 환경 등 필요한 선호사항만 적습니다. 기존 파일은 덮어쓰지 않습니다.

```markdown
# 개인용 Codex 설정

<!-- 필요한 선호사항만 작성합니다. 인증키와 토큰은 적지 않습니다. -->
- 설명은 한국어로 간결하게 작성한다.
```

이 파일명은 Codex 내장 자동 탐색 이름이 아니라 `AGENTS.md`에서 직접 읽도록 지정한 저장소 관례입니다. `CLAUDE.local.md`는 Codex에서 자동 적용하지 않습니다. 모든 저장소에 적용할 개인 규칙은 사용자 홈의 `.codex/AGENTS.md`에 둘 수 있습니다.

`AGENTS.override.md`는 같은 폴더의 `AGENTS.md`를 대체하므로 개인 설정을 추가하는 용도로 만들지 않습니다.

Git 제외 여부는 다음 명령으로 확인합니다. 첫 명령은 제외 규칙을 출력하고, 둘째 명령은 개인 파일을 추적하지 않으면 출력이 없습니다. `.gitignore`는 AI의 읽기를 차단하지 않으며, 이미 추적된 파일의 추적을 해제하지도 않습니다.

```powershell
git check-ignore -v -- CLAUDE.local.md AGENTS.local.md
git ls-files -- CLAUDE.local.md AGENTS.local.md
```

#### 적용 확인

프로젝트 루트에서 새 채팅을 열고 다음처럼 요청합니다.

```text
파일을 수정하지 말고 AGENTS.md와 개인 설정을 읽어 적용 규칙을 요약해줘.
팀·아키텍처 문서 경로, dev 직접 push 금지, Jira 기준 진행 상황 판단,
문서 변경 전 사용자 확인 규칙을 설명해줘.
update-docs 스킬이 인식되는지 확인하고 갱신 절차만 설명해줘.
실제 문서 수정이나 archive 복사는 하지 마.
```

개인 선호사항이 반영되는지도 확인합니다. 설정을 바꾸면 새 채팅을 열거나 다시 읽도록 요청합니다. 스킬이 보이지 않으면 프로젝트 경로와 파일 위치를 확인하고 Codex를 재시작합니다. 스킬 본문은 작업에 필요할 때 읽으므로 매번 모두 자동 포함되지는 않습니다.

#### 문서 갱신

결정 사항이 바뀐 세션에서 다음처럼 요청합니다.

```text
$update-docs 이번 대화에서 확정된 결정 사항을 문서에 반영할 수 있게 정리해줘.
```

스킬은 변경 목록을 보여 주고 사용자 확인을 받습니다. 영향받는 현재 버전만 `archive/`에 복사하고 `_latest`의 본문·버전·날짜·변경 이력을 갱신합니다. 기존 보관 파일은 덮어쓰지 않으며 PNG 수정은 사람에게 안내합니다. 담당표 변경은 영향을 알리고 자동 커밋하지 않습니다. 제품 결정이 그대로인 도구 설정 변경만으로 명세서 버전을 올리지 않습니다.

#### Atlassian MCP

팀원마다 Atlassian 설치와 계정 인증이 필요하며, 저장소 파일로 인증이 공유되지는 않습니다. 사이트는 [SSAFY Jira](https://ssafy.atlassian.net), 프로젝트 키는 `S15P31C109`입니다.

```text
Atlassian 연결과 S15P31C109 프로젝트의 조회 권한을 확인해줘.
project = S15P31C109 AND assignee = currentUser()
위 JQL로 내 이슈를 조회하고 이슈는 변경하지 마.
```

사이트 접근과 실제 조회 성공을 확인합니다. 본인 이슈가 0개여도 연결 실패를 뜻하지 않습니다. 실패하면 인증 상태와 계정의 프로젝트 권한을 확인합니다. Jira 생성·수정·상태 변경은 사용자 요청과 내용 확인 후 진행합니다.

#### 설정 유지와 팀 공유

Codex 규칙은 `AGENTS.md`, 갱신 절차는 `.agents/skills/update-docs/SKILL.md`에서 관리합니다. 팀 공통 정책을 바꾸면 기존 Claude 대응 파일도 함께 검토합니다. 공용 프로젝트 문서와 협업 규칙은 위 링크를 기준으로 합니다.

이 README와 설정 파일은 `CONTRIBUTING.md`의 티켓·커밋·MR 절차로 공유합니다. 로컬 변경은 저장소에 반영하기 전까지 팀원에게 자동 전달되지 않습니다. 개인 파일과 인증 정보는 공유하지 않습니다.

2026-10-20 기준 현재 환경에서 스킬 발견, 참조 경로, 개인 파일 Git 제외와 대상 Jira 프로젝트의 조회를 확인했습니다. 새 팀원의 인증, 새 세션의 자동 지침 적용과 실제 문서 갱신 전체 동작은 각 환경에서 확인해야 합니다.

공식 문서: [프로젝트 지침 탐색](https://learn.chatgpt.com/docs/agent-configuration/agents-md), [스킬 탐색과 호출](https://learn.chatgpt.com/docs/build-skills).

</details>

## 실행 방법

기존 배포 서버는 운영이 종료됐습니다. 로그인하려면 앱을 직접 실행한 피치톡 서버에 연결하고, 해당 서버에 등록한 계정을 사용하세요.

1. **서버** — Docker Desktop을 실행한 뒤 아래 명령으로 PC에 서버를 띄웁니다. `http://localhost:8080/api/health`에서 기동 여부를 확인합니다.

   ```powershell
   git clone https://github.com/Varix2T/pjt_PeachTalk.git
   cd pjt_PeachTalk
   docker compose -f infra/compose.local.yaml up -d --build
   ```

2. **팬 앱** — `frontend/.env.example`을 `frontend/.env`로 복사하고 `EXPO_PUBLIC_API_BASE_URL`을 설정합니다. 같은 PC의 Android 에뮬레이터는 `http://10.0.2.2:8080/api`, 별도 서버에 연결하는 기기는 해당 서버의 HTTPS 주소(예: `https://peachtalk.example.com/api`)를 사용합니다. 신규 가입에는 약관·개인정보처리방침 URL과 버전도 설정합니다. Node.js 24와 에뮬레이터(Expo Go)를 준비한 뒤 `frontend/`에서 `npm ci`, `npm run android`를 실행합니다.
3. **관리자 웹** — `admin-web/`에서 `npm ci`, `npm run dev`를 실행하고 `http://localhost:5173/admin/`을 엽니다. 별도 서버를 쓰면 실행 전에 `admin-web/.env`에 `API_PROXY_TARGET`을 해당 서버의 기본 주소(예: `https://peachtalk.example.com`)로 지정합니다.

기본 채팅은 모의 응답을 사용합니다. 실제 AI 대화는 메인 API에 `AI_CLIENT=fastapi`, `AI_BASE_URL=http://ai:8000`을, AI 서비스에 개인 발급 `GMS_API_KEY`와 모델 설정을 적용해 다시 기동합니다. [서비스별 환경 설정](exec/02-configuration.md) · [팬 앱 설정](frontend/docs/README.md)

## 라이선스

해당 프로젝트는 SSAFY 기업연계 프로젝트로 [피치파이브](https://www.peachfive.co.kr/)의 IP를 활용하여 개발되었습니다.
