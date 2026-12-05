-- 캐릭터 숨김 (S15P31C109-404)
-- 관리자가 캐릭터를 숨기면 앱 목록·상세와 새 대화·선제발화에서 빠진다. 데이터는 지우지 않는다
-- (대화·메시지·사진·포토카드·S3 파일·ai 스키마 기억은 그대로 남고, 숨김을 풀면 다시 이어진다)
-- NULL = 공개, 값 = 숨긴 시각. 기존 캐릭터는 모두 공개(NULL) 그대로 둔다
-- 코드 고유 제약(characters_code_key)은 그대로 둔다: 숨긴 캐릭터의 코드는 다시 쓸 수 없다
ALTER TABLE characters ADD COLUMN hidden_at TIMESTAMPTZ;
