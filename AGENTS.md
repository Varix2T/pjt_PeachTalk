# 피치톡 Codex 프로젝트 지침 (S15P31C109)

## 폴더 구조

```
S15P31C109/
├── AGENTS.md                         # Codex 프로젝트 지침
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
    │   └── archive/                   # 구버전 아키텍처 보관 폴더 (md/png 한 쌍씩, 요청 시에만 읽을 것)
    ├── mockup/                        # 프론트 화면 목업 이미지 (팀원 작성). UI 작업 시에만 참고, 수정 금지
    ├── weekly-report/                 # 주간 KPT. week-NN/<이름>-kpt.md. Jira 키 예외, 규칙은 docs/weekly-report/README.md
    └── team.md                        # 팀원, 분야별 역할, 기능별 담당
```

## 프로젝트 컨텍스트
작업 시작 시 다음 파일을 직접 열어 읽는다.
- `docs/team.md`
- `docs/architecture/architecture_latest.md`

기능 범위·요구사항을 판단할 때는 `docs/specs/spec_latest.md`를 읽는다. 모든 경로는 저장소 루트 기준이다.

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

## Codex 문서 갱신 스킬

- 문서 갱신 요청에는 `.agents/skills/update-docs/SKILL.md`의 `update-docs` 스킬을 사용한다. `$update-docs` 또는 이름을 명시해 호출한다.
- 스킬은 Codex용 파일에 전체 절차를 포함한다. Claude 파일을 읽을 필요는 없다.
- 세션 종료만으로 문서를 자동 변경하지 않는다. 실행 시 변경 사항을 먼저 정리하고 사용자 확인을 받는다.
- MR 작성 전 `.gitlab/merge_request_templates/Default.md`를 읽어 사용한다.

## 개인용 설정

- 공통 규칙을 읽은 뒤 루트 `AGENTS.local.md`가 있으면 직접 열어 개인 선호사항으로 참고한다. 없으면 건너뛴다. Git 제외 파일이므로 존재 여부를 직접 확인한다.
- `AGENTS.local.md`는 Codex 내장 파일명이 아닌 이 저장소의 관례다. 개인 선호사항으로 팀 협업 규칙이나 현재 사용자 요청을 무효화하지 않는다.
- 새 팀원은 개인 설정이 필요할 때 루트에 `AGENTS.local.md`를 만들고 담당 분야·답변 방식·작업 환경 등 필요한 선호사항만 작성한다. 기존 개인 파일은 덮어쓰지 않는다.
- `CLAUDE.local.md`는 Claude 전용이며 자동으로 읽거나 복사하지 않는다.
- 같은 폴더의 `AGENTS.override.md`는 `AGENTS.md`를 대체하므로 개인 설정 추가 목적으로 만들지 않는다.

## 설정 운영

- 팀원용 설정과 적용 확인 방법은 루트 `README.md`를 참고한다.
- Codex 지침은 이 파일, Codex 문서 갱신 절차는 `.agents/skills/update-docs/SKILL.md`에서 관리한다.
- 기존 Claude 설정은 유지한다. 두 도구에 공통 협업 정책 변경이 필요하면 대응하는 파일도 함께 검토하고 차이를 알린다.
