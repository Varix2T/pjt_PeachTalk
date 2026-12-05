# 피치톡 (S15P31C109)

## 폴더 구조

```
S15P31C109/
├── CLAUDE.md
├── CONTRIBUTING.md                    # Git·Jira 협업 규칙 (브랜치·커밋·MR 형식)
├── .gitlab/
│   └── merge_request_templates/
│       └── Default.md                 # MR 작성 시 사용하는 기본 양식
└── docs/
    ├── specs/                         # 프로젝트 명세서
    │   ├── spec_latest.md             # ★ 현재 기준 명세서 (항상 이것만 참고)
    │   └── archive/                   # 구버전 명세서 보관 폴더 (요청 시에만 읽을 것)
    ├── architecture/                  # 시스템 아키텍처
    │   ├── architecture_latest.md     # ★ 현재 아키텍처 설명 + 변경 이력
    │   ├── architecture_latest.png    # 위 md와 같은 버전의 다이어그램
    │   ├── chat-flow_latest.png       # 채팅 한 번의 처리 흐름 다이어그램 (md와 같은 버전)
    │   └── archive/                   # 구버전 아키텍처 보관 폴더 (md/png 한 쌍씩, 요청 시에만 읽을 것)
    ├── mockup/                        # 프론트 화면 목업 이미지 (팀원 작성). UI 작업 시에만 참고, 수정 금지
    ├── memory/                        # 장기기억 설계도(설명용 그림). 설계 기준은 ai-service/docs/memory-strategy.md
    ├── weekly-report/                 # 주간 KPT. week-NN/<이름>-kpt.md. Jira 키 예외, 규칙은 docs/weekly-report/README.md
    └── team.md                        # 팀원, 분야별 역할, 기능별 담당
```

## 프로젝트 컨텍스트
@docs/team.md
@docs/architecture/architecture_latest.md

## 규칙
- IMPORTANT: 모든 기능은 향후 외부 IP 캐릭터를 추가할 수 있도록 확장 가능한 형태로 설계·구현할 것. 캐릭터 정보를 코드에 하드코딩하지 말 것.
- IMPORTANT: `dev` 브랜치에 직접 push하지 말 것.
- 브랜치 생성, 커밋, MR 작성 전에는 반드시 `CONTRIBUTING.md`를 읽고 그 형식을 따를 것.
- 목업 이미지와 명세서 내용이 다르면 명세서를 기준으로 하고, 차이점을 사용자에게 알릴 것.
- 폴더 구조에 없는 파일·폴더는 따로 설명하지 않았지만, 필요하면 직접 열어 보거나 사용자에게 물어봐도 된다. 단, 사용자가 요청하지 않은 수정·삭제·이동은 하지 말 것.
- 작업 중 결정 사항이 바뀌어 명세서(`docs/specs/`)나 아키텍처(`docs/architecture/`)와 달라지면, 무엇이 다른지 사용자에게 알리고 문서 갱신을 제안할 것. 사용자 승인 없이 직접 수정하지 말 것.

## 할 일과 진행 상황 파악
- **무엇을 만들어야 하는지**(범위·기능·담당)는 `docs/specs/spec_latest.md`와 `docs/team.md`를 기준으로 판단한다.
- **어디까지 했는지**(완료·진행 중·남은 일)는 Jira 백로그를 기준으로 판단한다. 문서나 코드만 보고 진행 상황을 추측하지 말 것.
  - Jira: https://ssafy.atlassian.net, 프로젝트 키 `S15P31C109`. Atlassian MCP가 연결되어 있으면 JQL로 조회한다.
    - 전체 현황: `project = S15P31C109 ORDER BY created ASC`
    - 사용자 본인 이슈: `project = S15P31C109 AND assignee = currentUser()`
  - 상태는 `해야 할 일` → `진행 중` → `완료`. 이슈 타입은 `에픽`(기능군)과 `스토리`(작업 단위). 제목은 `[영역] 내용` 형식 (예: `[Infra]`, `[FE]`, `[AI]`, `[가드레일]`, `[장기기억]`, `[페르소나]`, `[기획]`).
  - Atlassian MCP가 연결되어 있지 않으면 진행 상황을 추측하지 말고 사용자에게 연결이 필요하다고 알린다.
- Jira 이슈 생성·수정·상태 변경은 사용자가 요청하고 내용을 확인한 뒤에만 한다. 이슈 활동은 Mattermost 알림과 연동되어 있으므로 여러 개를 만들 때는 묶음 단위로 확인받는다.
- 스토리를 만들 때는 스토리 포인트(`customfield_10031`)와 우선순위를 반드시 채운다. 포인트는 난이도 어림짐작으로 상 3 · 중 2 · 하 1. 값은 생성 전에 사용자에게 제안해 확인받는다.
