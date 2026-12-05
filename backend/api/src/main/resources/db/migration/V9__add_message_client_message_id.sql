-- 같은 메시지 재시도 시 중복 저장 방지 (S15P31C109-216, 설계: backend/docs/chat-duplicate-request.md 2절)
-- 앱이 보낸 clientMessageId를 USER 메시지에만 저장한다. ASSISTANT 메시지·최초 메시지·이 컬럼 전 메시지는 NULL
-- 대화방 단위 고유: 다른 대화방이 같은 값을 써도 충돌하지 않고, NULL끼리는 고유 인덱스에 걸리지 않는다
ALTER TABLE messages ADD COLUMN client_message_id VARCHAR(100);

CREATE UNIQUE INDEX ux_messages_conversation_client_message
    ON messages (conversation_id, client_message_id);
