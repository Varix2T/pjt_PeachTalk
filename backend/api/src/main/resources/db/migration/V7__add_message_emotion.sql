-- AI 답변의 캐릭터 표정(감정). FastAPI /chat의 answer.emotion을 저장한다 (S15P31C109-243)
-- 사용자 메시지·최초 메시지·이 컬럼 전에 저장된 메시지는 NULL
-- 허용값은 MessageEmotion enum 한 곳에서만 검사한다 (감정 종류가 늘어도 마이그레이션이 필요 없도록 CHECK를 걸지 않음)
ALTER TABLE messages ADD COLUMN emotion VARCHAR(20);
