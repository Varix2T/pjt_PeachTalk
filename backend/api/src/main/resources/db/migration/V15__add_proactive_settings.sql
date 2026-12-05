-- 선제발화 간격·수신 설정 (S15P31C109-278, 설계: backend/docs/proactive-message.md 3절)

-- 캐릭터별 N~M시간: 마지막 대화(또는 마지막 선제발화 시도) 뒤 이 범위에서 랜덤으로 말을 건다.
-- 수다스러운 캐릭터는 짧게. 값은 관리자 API에서 바꾸며 코드에 두지 않는다. 기본값은 기존 캐릭터 3명에게 그대로 적용된다
ALTER TABLE characters
    ADD COLUMN proactive_min_hours INTEGER NOT NULL DEFAULT 2,
    ADD COLUMN proactive_max_hours INTEGER NOT NULL DEFAULT 6,
    ADD CONSTRAINT ck_characters_proactive_hours
        CHECK (proactive_min_hours >= 1 AND proactive_max_hours >= proactive_min_hours);

-- 회원의 선제발화 수신 여부. 끄면 스캔 대상에서 빠진다 (앱 설정 화면은 후속)
ALTER TABLE members
    ADD COLUMN proactive_enabled BOOLEAN NOT NULL DEFAULT TRUE;
