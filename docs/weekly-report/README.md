# 주간 KPT 가이드

팀원 각자가 한 주를 돌아보는 회고(KPT) 공간이다. 기술 결정이나 진행 상황의 기준이 아니다. 범위·담당은 `docs/specs/spec_latest.md`·`docs/team.md`, 진행 상황은 Jira를 본다.

## 위치와 형식

```text
docs/weekly-report/
├── README.md                 이 가이드
└── week-NN/
    ├── 윤성용-kpt.md
    ├── 오양호-kpt.md
    └── ...                   팀원 1명 = 파일 1개
```

- `NN`은 프로젝트 주차다. 3주차 스프린트면 `week-03`.
- 파일 이름은 `<이름>-kpt.md`. 각자 **자기 파일만** 만들고 수정한다.
- 비밀정보·개인정보·원본 데이터는 적지 않는다.

### KPT 형식

```markdown
# Week 03 KPT — 윤성용

- 기간: 2026-10-19 ~ 2026-10-23
- 담당 Jira: `S15P31C109-31`, `S15P31C109-32`

## Keep

- 이번 주에 잘 됐고 계속할 것

## Problem

- 막혔거나 아쉬웠던 것. 원인이 짐작되면 함께 적는다

## Try

- 다음 주에 바꿔 볼 것. 가능하면 확인할 수 있는 행동으로 적는다
```

세 절 모두 **구체적인 일**로 적는다. "열심히 했다"보다 "pytest를 먼저 쓰고 구현해서 되돌림이 없었다"처럼 쓴다.

## Jira 키 예외

KPT는 특정 작업의 산출물이 아니므로 **Jira 티켓을 만들지 않는다.** `CONTRIBUTING.md`의 브랜치·커밋·MR 형식에서 티켓 번호를 빼는 유일한 예외다.

| 항목 | 일반 작업 | KPT |
| --- | --- | --- |
| 브랜치 | `타입/티켓번호-영문작업명` | `study/week-NN` |
| 커밋 | `타입: 내용 [티켓번호]` | `docs: N주차 KPT 작성 (이름)` |
| MR 제목 | `[티켓번호] 내용` | `[Week NN] N주차 KPT` |

티켓이 없으므로 Jira·Mattermost 자동 알림은 오지 않는다. 금요일 병합 사실은 주차 담당이 Mattermost에 직접 알린다.

## 한 주 운영

KPT는 개인 브랜치·개인 MR을 만들지 않는다. 한 주 동안 **공동 브랜치 하나와 MR 하나**를 전원이 함께 쓴다.

| 요일 | 담당 | 할 일 |
| --- | --- | --- |
| 월 | 주차 담당 | 공동 브랜치 생성 → Draft MR |
| 화~금 | 전원 | 자기 KPT 작성·push |
| 금 | 주차 담당 | 전원 파일 확인 → Draft 해제 → 승인 → `dev` 병합 → 브랜치 삭제 → Mattermost 공지 |

주차 담당은 팀장이 맡거나 팀에서 정한 순서로 교대한다.

### 월요일: 주차 담당

최신 `dev`에서 공동 브랜치를 만들어 올린다.

```bash
git switch dev
git pull
git switch -c study/week-03
git push -u origin study/week-03
```

GitLab에서 Draft MR을 만든다.

```text
Source: study/week-03
Target: dev
제목: Draft: [Week 03] 3주차 KPT
```

본문은 Default 양식을 쓴다. 관련 Jira 항목에는 "없음 (KPT 예외)"라고 적고, 확인 결과에는 "금요일 병합 전 전원 파일 포함 여부 확인"이라고 적는다.

### 화~금: 전원

처음 참여할 때 원격 공동 브랜치를 받는다.

```bash
git fetch origin
git switch --track origin/study/week-03
```

이미 받았으면 이동한 뒤 최신 변경을 받는다.

```bash
git switch study/week-03
git pull --rebase origin study/week-03
```

자기 파일을 쓰고 커밋·push한다. push 직전에 한 번 더 받는다.

```bash
git add docs/weekly-report/week-03/윤성용-kpt.md
git commit -m "docs: 3주차 KPT 작성 (윤성용)"
git pull --rebase origin study/week-03
git push origin study/week-03
```

다른 사람이 먼저 push해서 거절되면(`non-fast-forward`) 강제로 올리지 않고 위의 `pull --rebase` → `push`를 다시 한다. 각자 파일이 달라 충돌은 거의 없지만, 생기면 다른 사람 파일을 임의로 고치지 말고 `git rebase --abort` 후 팀에 알린다.

### 금요일: 주차 담당

1. 최신 공동 브랜치를 받아 `docs/weekly-report/week-NN/`에 전원 파일이 있는지 확인한다. 빠진 사람에게 알린다.
2. MR의 Draft를 해제하고 리뷰어 1명을 지정한다.
3. 승인 후 `dev`에 병합하고 공동 브랜치를 삭제한다. (MR의 "Delete source branch")
4. Mattermost에 병합 사실을 알린다.

## 지킬 것

- 자기 `<이름>-kpt.md`만 수정한다. 다른 사람 파일을 정리하거나 덮어쓰지 않는다.
- 공동 브랜치에 force push하지 않는다. 이미 올린 커밋을 amend·rebase해서 다시 올리지 않는다.
- 금요일 병합 전에는 공동 브랜치를 삭제하지 않는다.
- `dev`에 직접 push하지 않는다. (보호 브랜치로 막혀 있다)
- KPT 예외를 다른 문서 작업에 확대하지 않는다. 명세·설계·가이드 변경은 티켓을 만든다.
