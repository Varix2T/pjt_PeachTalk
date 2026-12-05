# GMS 호출·설정 모듈

관련 Jira: S15P31C109-38. GMS 통신·연결 재사용·스트리밍 기반만 제공한다.

## 범위

- app/persona/gms.py: Chat Completions/Responses 호출, 완료 응답 검증, 토큰 사용량 반환, SSE 스트리밍.
- app/persona/runtime.py: 모델·전체 URL·프로토콜·제한 시간·선택 생성 옵션 설정.
- app/persona/gms_errors.py: 호출 설정 누락·모델 거절·잘린 출력·미완료 스트림 분류.
- persona.env.example: 비밀 값이 없는 설정 예시. 실제 키는 Git 제외 .env 또는 서버 환경변수에 둔다.

GMS 통신 모듈과 실행 안내는 CLI 개발 환경을 대상으로 한다. CLI 실행은 persona-gms-cli-guide.md를 참고한다. 서비스 API·로그인·DB ID 매핑이나 공용 서버 라우터는 정의·수정하지 않는다.

## 호출

ai-service 폴더에서 requirements.txt를 설치하고 환경설정 후 호출한다. 기존 .env를 예시로 덮어쓰지 않는다. GMS_BASE_URL과 별도로 GMS_CHAT_URL에 전체 호출 주소가 필요하다.

```python
from app.persona.gms import GmsReplyGenerator
from app.persona.runtime import get_persona_runtime

generator = GmsReplyGenerator(get_persona_runtime())
# async 함수 내부에서 실행
async with generator.connection():
    result = await generator.generate_result(messages)
    print(result.text)
```

messages는 호출자가 조립한 system/user/assistant 메시지 목록이다. CONVERSATION RULES와 캐릭터 프로필은 이 모듈이 자동으로 추가하지 않는다. 프롬프트 조립과 통신은 별도 책임이다.

Responses 스트리밍은 stream_result(messages, on_text)로 받는다. 부분 텍스트는 완료 전에 도착하므로 그대로 서비스 최종 응답·대화 이력에 저장해서는 안 된다. 완료된 ModelResult를 확인한 뒤 호출자가 처리한다. 자동 재시도는 하지 않는다.

외부 AsyncClient를 전달하면 소유한 호출자가 종료해야 한다. connection()으로 자체 클라이언트를 만들면 해당 범위에서 재사용하고 종료한다. capture_diagnostics는 기본 false이며 true일 때만 예외에 원문 진단을 보관한다. 원문 공유 전 별도 비밀정보 검토가 필요하다.

## 검증

```powershell
python -m pytest tests/test_gms_client.py -q
```

합성 HTTP/SSE로 통신·연결 수명·옵션·완료 판정을 확인한다. 실제 GMS 품질·속도나 운영 서비스 통합 완료를 증명하는 검사는 아니다.
