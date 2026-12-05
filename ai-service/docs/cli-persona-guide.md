# CLI 페르소나 대화 — S15P31C109-38

GMS 호출·설정·공통 지침·캐릭터 프로필·기본 CLI·오류 진단은 38번으로 통합했다. 시작 인사·60초 선제발화는 136번으로 구분한다.

캐릭터 프로필은 Git에 포함된 prompt.py에서 읽는다. 다른 팀원도 저장소를 받으면 같은 프로필을 사용하며, 별도의 본인 GMS 키만 설정한다. 개인 PC 전용 파일이나 운영 DB 조회가 아니다.

Python 내부 필드는 snake_case다. 운영 HTTP JSON은 제공된 별도 계약의 userId, characterId, createdAt 등 camelCase를 따른다. CLI 내부 character_id는 문자열 선택 키이며 숫자 운영 characterId와 같은 계약이 아니다.

```powershell
.\.venv\Scripts\python.exe -m app.persona.gms_cli --character komi
```

/reset은 이력 초기화, /quit은 종료다. 공통 규칙은 conversation_rules.py, 캐릭터별 말투·예시는 prompt.py에 있다. 프롬프트 추적 버전은 persona-v6이며 DB persona.version과 별개다.

김신정은 1차 프롬프트 공격 대응을 반영했다. 상세 가드레일 정책·구현·검증은 우희연 담당이다.

# TODO: 백엔드 계약·연결 준비 후 진행

- HTTP 입력·출력 매핑은 이번 CLI 구현에 포함하지 않는다.
- Spring이 DB에서 전달한 프로필에 캐릭터별 말투·세계관을 어떻게 더할지 담당자와 확인한다.
- CLI gms_ms를 FastAPI 전체 처리 latencyMs로 그대로 사용하지 않는다. 서버 구간 계측과 camelCase JSON 변환은 실제 연결 시 구현한다.
- 공급자가 반환한 실제 모델·토큰 수를 사용하며 예시 모델명이나 추정 사용량을 고정하지 않는다.
