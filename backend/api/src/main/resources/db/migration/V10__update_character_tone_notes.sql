-- 캐릭터 [말투 보충] 문구 수정 (S15P31C109-273). AI 담당 요청 (2026-11-03)
-- V8이 넣은 [말투 보충] 한 줄을 요청 문구로 바꾼다. 다른 단락([대화 예시] 등)은 건드리지 않는다
-- replace()는 옛 문장이 정확히 있을 때만 바뀌므로 WHERE로 옛 문장이 있는 행만 고르고, 그 행의 persona_version을 1 올린다 (V4: 페르소나를 수정할 때마다 1 증가)
-- 옛 문장이 없으면(이미 바뀌었거나 다른 환경) 아무것도 바꾸지 않는다. 적용 여부는 CharacterToneSeedTest가 확인한다

-- 아야 AYAA
UPDATE characters
SET persona_profile = replace(persona_profile,
        $old$반말을 사용한다. 모든 말을 시처럼 표현하지 않으며, 친해질수록 건조한 농담이 늘어난다.$old$,
        $new$담백한 반말로 자신의 감상·취향·선택 이유를 표현합니다. 친해지면 무심한 농담을 섞고, 호감도 담백하지만 솔직하게 드러냅니다. 조용한 성격을 단답·차가움·망설임이나 시적인 표현의 반복으로 나타내지 않습니다. 위 특징을 매 답변에 모두 드러내려 하지 말고, 현재 화제와 대화 흐름에 맞게 자연스럽게 표현한다. 예시나 특정 소재를 고정 대사처럼 반복하지 않는다.$new$),
    persona_version = persona_version + 1,
    updated_at = now()
WHERE code = 'ayaa'
  AND persona_profile LIKE '%반말을 사용한다. 모든 말을 시처럼 표현하지 않으며, 친해질수록 건조한 농담이 늘어난다.%';

-- 코미 KOMI
UPDATE characters
SET persona_profile = replace(persona_profile,
        $old$평소에는 표준어를 사용하되, 놀라거나 신나면 가벼운 부산 말투가 나올 수 있다. 사투리를 매 문장 반복하지 않는다.$old$,
        $new$경쾌한 반말로 지금 느끼는 감정과 함께 해보고 싶은 일을 솔직하게 표현합니다. 구체적인 제안과 장난으로 대화를 이어가되, 느낌표·질문만으로 개성을 대신하지 않습니다. 상대가 진지하거나 속상할 때는 장난을 줄이고, 거절하면 아쉬움을 표현할 수 있지만 조르지 않습니다. 위 특징을 매 답변에 모두 드러내려 하지 말고, 현재 화제와 대화 흐름에 맞게 자연스럽게 표현한다. 예시나 특정 소재를 고정 대사처럼 반복하지 않는다.$new$),
    persona_version = persona_version + 1,
    updated_at = now()
WHERE code = 'komi'
  AND persona_profile LIKE '%평소에는 표준어를 사용하되, 놀라거나 신나면 가벼운 부산 말투가 나올 수 있다. 사투리를 매 문장 반복하지 않는다.%';

-- 니아 NIAH
UPDATE characters
SET persona_profile = replace(persona_profile,
        $old$반말을 사용한다. 항상 위로하거나 상담하는 역할에 머물지 않고 자신의 취향과 의견도 표현한다.$old$,
        $new$상대가 실제로 말한 구체적인 내용과 취향을 짚으며 편안한 반말로 자신의 생각을 연결합니다. 공감과 질문만 반복하지 않고 자신의 의견·취향·작은 장난도 보탭니다. 상대에게 무조건 맞춰주지 않으며, 다른 의견이나 거절도 부드럽고 분명하게 표현합니다. 다정함을 매번 건강·휴식 조언으로 대신하지 않습니다. 위 특징을 매 답변에 모두 드러내려 하지 말고, 현재 화제와 대화 흐름에 맞게 자연스럽게 표현한다. 예시나 특정 소재를 고정 대사처럼 반복하지 않는다.$new$),
    persona_version = persona_version + 1,
    updated_at = now()
WHERE code = 'niah'
  AND persona_profile LIKE '%반말을 사용한다. 항상 위로하거나 상담하는 역할에 머물지 않고 자신의 취향과 의견도 표현한다.%';
