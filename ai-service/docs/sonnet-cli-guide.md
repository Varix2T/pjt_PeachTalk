# GMS Sonnet 4.6 CLI 비교 실행

이 문서는 CLI 비교 실행용이다. 앱·백엔드 API와 장기기억은 연결하지 않는다. 211번 코드부터 입력·출력 가드레일을 연결하며, 검사 모델 설정은 Persona 생성 모델과 별개다.

## 설정

ai-service 폴더의 개인 .env에 기존 GMS_API_KEY를 유지한다. 실제 키는 커밋하거나 공유하지 않는다.
기존 GPT의 GMS_CHAT_URL/GMS_MODEL/GMS_PROTOCOL 및 GPT 전용 생성 옵션은 주석으로 보존하고, 다음 설정을 활성화한다. persona-sonnet.env.example에도 같은 키 없는 예시가 있다.

```dotenv
GMS_CHAT_URL=https://gms.ssafy.io/gmsapi/api.anthropic.com/v1/messages
GMS_MODEL=claude-sonnet-4-6
GMS_PROTOCOL=anthropic
GMS_MAX_OUTPUT_TOKENS=1024
GMS_TIMEOUT_SECONDS=25
```

환경변수가 .env보다 우선한다. 설정을 변경하면 실행 중인 CLI를 /quit으로 종료한 뒤 다시 실행한다.

211번 연동 코드에서는 [가드레일 설정](persona-gms-cli-guide.md#가드레일-설정--211번-연동-코드부터-필수)을 함께 적용한다. 검사 모델은 기존 GMS_API_KEY와 별도 GUARDRAIL_MODEL/GUARDRAIL_CHAT_COMPLETIONS_URL을 사용한다. Persona가 Sonnet이어도 가드레일은 Chat Completions 연결을 유지한다. 표시되는 토큰 수는 Persona 생성 사용량이며 검사 사용량은 포함하지 않는다.

## 실행

ai-service 폴더의 PowerShell에서 기존 가상환경을 사용한다.

```powershell
.\.venv\Scripts\python.exe -m app.persona.gms_cli --character niah
```

코미는 --character komi, 아야는 --character ayaa를 사용한다. /pause와 /resume으로 무입력 발화를 중지·재개한다. 기본 간격은 60초이며 Windows 대화형 터미널에서 지원한다. --idle-seconds 0이면 /resume만으로 켜지지 않으므로 양수 옵션으로 다시 실행한다.

## GPT와 비교할 때

페르소나·공통 대화 규칙·프롬프트 조립·이력 범위·출력 정제는 유지한다. 모델명 외에 인증 헤더(x-api-key), Anthropic 버전(2023-06-01), 요청/응답 규격이 바뀐다. system/developer 지침은 최상위 system에 전달하며, 자동 발화 이벤트는 요청에만 임시 user 역할의 실행 트리거를 추가하고 실제 대화 이력에는 저장하지 않는다.

사용자 예시대로 출력 상한 1024를 적용했다. 기존 GPT 경로는 해당 상한을 보내지 않으므로 완전히 같은 생성 조건은 아니다. Anthropic 답변은 완료 후 한 번에 표시한다. 모델명·이력·입력·출력 토큰·시간·차감량을 함께 기록한다.

기존 GPT 공급자는 유지한다. GPT로 돌아가려면 위 Claude 항목을 주석 처리하고 이전 GPT 설정을 복원한다. 새 프로세스는 이전 프로세스의 메모리 이력을 자동 이어받지 않는다.

## 검증 범위

2026-10-28: 어댑터·GPT 회귀·CLI 타이머/이력 자동 검사 52개 통과. 이는 실제 모델 대화 52건이 아니다. 실제 GMS 호출은 니아 인사 1회 성공했으며 응답 모델은 claude-sonnet-4-6이었다. 페르소나 품질이나 장기기억·공격 방어 성능은 별도 평가가 필요하다.

계약 참고: https://platform.claude.com/docs/en/api/messages/create
