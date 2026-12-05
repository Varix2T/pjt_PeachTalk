-- psql template, PostgreSQL 17. Existing IDLE plan only. Default is ROLLBACK.
-- Required -v variables: member_id, character_id, conversation_id, plan_id,
-- expected_send_at, target_send_at. Timestamps must include a timezone offset.
-- Stop demo chat and coordinate Batch processing before a committed execution.
\set ON_ERROR_STOP on
BEGIN;
SET LOCAL lock_timeout = '3s';
SET LOCAL statement_timeout = '15s';
CREATE TEMP TABLE demo_proactive_input ON COMMIT DROP AS
SELECT :'member_id'::bigint AS member_id,
       :'character_id'::bigint AS character_id,
       :'conversation_id'::bigint AS conversation_id,
       :'plan_id'::bigint AS plan_id,
       :'expected_send_at'::timestamptz AS expected_send_at,
       :'target_send_at'::timestamptz AS target_send_at;

SELECT p.id,p.conversation_id,p.send_at,p.status,p.trigger_type,p.sent_message_id
FROM public.proactive_plans p JOIN demo_proactive_input i ON p.id=i.plan_id
FOR UPDATE OF p;

DO $$
DECLARE changed integer;
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM demo_proactive_input
        WHERE target_send_at>now()+interval '1 minute' AND target_send_at<now()+interval '1 day'
    ) THEN RAISE EXCEPTION 'Choose a demo timestamp between one minute and one day ahead'; END IF;
    UPDATE public.proactive_plans p SET send_at=i.target_send_at
    FROM demo_proactive_input i, public.conversations c
    WHERE p.id=i.plan_id AND p.conversation_id=i.conversation_id
      AND c.id=p.conversation_id AND c.member_id=i.member_id AND c.character_id=i.character_id
      AND p.status='PLANNED' AND p.trigger_type='IDLE' AND p.sent_message_id IS NULL
      AND p.send_at=i.expected_send_at;
    GET DIAGNOSTICS changed = ROW_COUNT;
    IF changed<>1 THEN RAISE EXCEPTION 'Plan missing, changed, or outside demo scope: % rows',changed; END IF;
END $$;
SELECT p.id,p.conversation_id,p.send_at,p.status,p.trigger_type
FROM public.proactive_plans p JOIN demo_proactive_input i ON p.id=i.plan_id;
ROLLBACK;
-- After COMMIT, Batch may send the message. A later SQL rollback cannot recall a push.
-- Never reset SENT/CANCELED/SKIPPED to PLANNED. Restore time only on unchanged PLANNED rows.
