-- BGM 파일은 비공개 S3에 저장한다. 캐릭터별 매핑은 운영 데이터로 등록한다.
-- 키 예: characters/{id}/bgm/{파일해시}.wav. 캐릭터 이름을 코드에 고정하지 않는다.
ALTER TABLE characters ADD COLUMN bgm_storage_key VARCHAR(512);
ALTER TABLE characters ADD CONSTRAINT ck_characters_bgm_key
    CHECK (bgm_storage_key IS NULL OR
           bgm_storage_key ~ ('^characters/' || id::text || '/bgm/[A-Za-z0-9_-]+[.]wav$'));
