# 처음 실행하는 팀원을 위한 캐릭터 CLI 안내

- 대상: Windows PowerShell에서 터미널 대화를 처음 실행하는 팀원
- 실행기: app.persona.gms_cli
- 공유 브랜치: feat/S15P31C109-136-cli-initiative
- 상세 옵션·오류·범위: [팀 공용 GMS 페르소나 CLI](persona-gms-cli-guide.md)

가드레일 연결은 `feat/S15P31C109-211-add-guardrail-persona` 작업 코드에 포함된다. 아래 136번 공유 브랜치 받기 예시는 기존 CLI 기준이며, 가드레일을 확인하려면 211번 코드가 포함된 브랜치/커밋을 사용한다.

CLI는 터미널에 글을 입력해 캐릭터와 대화하는 방식이다. 이 실행은 터미널에서 GMS 모델에 직접 요청한다. 별도 웹 서버·DB를 실행하지 않는다. 캐릭터 설정은 개발용 로컬 프로필을 읽고 대화 이력은 현재 프로세스 메모리에만 유지한다.

## 1. 준비할 것

- Git과 uv가 설치되어 있어야 한다. 아래 명령이 인식되지 않으면 팀에 설치 지원을 요청한다.
- 본인 GMS 키와 모델 사용 권한이 필요하다. 아래 모델은 기존 확인 조합이며 모든 키의 권한을 보장하지 않는다.
- 저장소를 받을 권한과 인터넷 연결이 필요하다.

```powershell
git --version
```

```powershell
uv --version
```

## 2. 기존 개발 폴더를 건드리지 않고 코드 받기

원하는 상위 폴더의 PowerShell에서 실행한다. PeachTalk-cli 폴더가 이미 있다면 새 이름을 선택한다. 이 명령은 현재 공유 브랜치를 받으며, dev에 병합된 상태를 뜻하지 않는다.

```powershell
git clone --branch feat/S15P31C109-136-cli-initiative --single-branch https://lab.ssafy.com/s15-final/S15P31C109.git PeachTalk-cli
```

```powershell
Set-Location .\PeachTalk-cli\ai-service
```

이미 이 브랜치를 받은 전용 폴더라면 다시 clone할 필요는 없다. 다른 미커밋 작업이 있는 폴더에서 임의로 브랜치를 바꾸거나 덮어쓰지 않는다.

## 3. Python 환경과 라이브러리 설치

ai-service 폴더에서 순서대로 실행한다. 오류가 나면 다음 단계로 넘어가지 않는다. uv가 필요한 Python을 내려받을 때 시간이 걸릴 수 있다.

```powershell
uv venv --python 3.11.9 --seed .venv
```

```powershell
.\.venv\Scripts\python.exe -m pip install -r requirements.txt
```

이후 실행에는 가상환경 활성화가 필요 없다. 이미 만든 .venv가 있으면 재생성하지 않는다.

## 4. 본인 GMS 키 설정

.env가 없을 때만 예시를 복사한다. 기존 파일은 덮어쓰지 않는다.

```powershell
if (-not (Test-Path -LiteralPath .env)) { Copy-Item -LiteralPath persona.env.example -Destination .env }
```

```powershell
notepad .env
```

메모장에서 아래 항목을 확인하고 GMS_API_KEY에 본인 키를 입력한 뒤 저장한다. URL에는 curl 명령 전체가 아닌 주소만 쓴다.

```dotenv
GMS_API_KEY=본인_키
GMS_CHAT_URL=https://gms.ssafy.io/gmsapi/api.openai.com/v1/responses
GMS_MODEL=gpt-5.6-luna
GMS_PROTOCOL=responses
GMS_TIMEOUT_SECONDS=25
GMS_TEXT_VERBOSITY=low
```

211번 연동 코드에서는 [가드레일 설정](persona-gms-cli-guide.md#가드레일-설정--211번-연동-코드부터-필수)의 GUARDRAIL_MODEL과 GUARDRAIL_CHAT_COMPLETIONS_URL도 필요하다. 설정 누락 시 모델 호출 전에 안내 후 종료한다. 정상 사용자 대화는 입력 검사·답변 생성·출력 검사로 총 3회 호출하며, 시작 인사·선제발화는 생성·출력 검사로 2회 호출한다.

.env는 Git 제외 파일이다. 키를 소스·채팅·캡처에 올리지 않는다. 시작 인사와 선제발화를 포함해 실제 호출은 본인 사용량을 소모한다.

## 5. 도움말 확인 후 첫 대화

도움말은 모델을 호출하지 않는다.

```powershell
.\.venv\Scripts\python.exe -m app.persona.gms_cli --help
```

```powershell
.\.venv\Scripts\python.exe -m app.persona.gms_cli --character komi
```

시작 화면에서 prompt_mode=current와 prompt_version=persona-v7를 확인한다. 코미의 시작 인사가 나오면 나: 뒤에 입력하고 Enter를 누른다. 예를 들어 “너 보려고 들어왔어”, “응, 무슨 얘기인데?”처럼 실제로 주고받아 본다. 특정 답변이 항상 나오는 것은 아니다.

아야는 --character ayaa, 니아는 --character niah로 바꾼다. 캐릭터를 바꾸려면 /quit 후 새 명령으로 실행한다.

## 6. 대화 중 쓸 명령

| 입력 | 동작 |
| --- | --- |
| /pause | 자동 선제발화 중지 |
| /resume | 자동 선제발화 재개 |
| /reset | 메모리 대화 이력 초기화. 기본 모드에서는 새 인사 호출 |
| /quit | 종료 |

기본으로 60초 무입력 시 한 번 선제발화한다. Windows 실제 대화형 터미널에서 지원하며, 작성 중인 초안이 있으면 발화하지 않는다. 요청을 이미 시작한 뒤 입력하면 요청 종료 후 입력을 처리한다. 사용자 입력 우선 취소는 후속 개선 항목이다.

코드나 .env를 바꾸면 /quit 후 다시 실행한다. /reset은 코드 재로딩 명령이 아니다.

사용자가 보낼 때만 답하게 하려면 아래처럼 실행한다.

```powershell
.\.venv\Scripts\python.exe -m app.persona.gms_cli --character komi --no-opening --idle-seconds 0
```

## 7. 문제가 생겼을 때

| 증상 | 먼저 확인할 것 |
| --- | --- |
| No module named ... | ai-service 위치인지, requirements.txt 설치가 성공했는지 확인 |
| 설정 오류·401·403 | .env 저장 여부와 본인 키·모델 권한 확인 |
| 502 Bad Gateway | GMS/상위 공급자 경로의 오류 응답. 원인을 프롬프트로 단정하지 말고 시각·오류 코드 기록 후 잠시 뒤 재시도 |
| CLI_RESPONSE_DELAYED | 첫 출력까지 5초 이상 걸리는 안내. 요청은 아직 진행 중 |
| 60초 발화가 안 나옴 | 실제 Windows 터미널인지, /pause 상태나 작성 중인 초안이 있는지 확인 |

오류 공유 시 키를 보내지 않는다. 실행 시각·명령 옵션·재현 입력·오류 코드와 비밀값을 가린 로그를 전달한다. 실패 요청과 미완료 답변은 이력에 추가하지 않는다.

## 8. 지금 확인할 수 있는 범위

페르소나·세계관·팬 관계·지문 없는 대화·최근 이력 연결·CLI 선제발화를 확인할 수 있다. 211번 코드에는 입력·출력 가드레일이 연결되며 차단 또는 검사 실패 시 해당 턴을 표시·저장하지 않고 안내한다. 상세 가드레일 정책·구현·검증은 우희연 담당이다. 이 연결만으로 탐지 정확도나 실제 장기기억·운영 서비스 연결을 검증했다고 판단하지 않는다.
