-- psql template, PostgreSQL 17. Default is ROLLBACK; never run unattended.
-- Required -v variables: member_id, character_id, conversation_id, expected_count.
-- Example shape: psql <connection> -v member_id=<ID> -v character_id=<ID>
--   -v conversation_id=<ID> -v expected_count=<CURRENT_COUNT> -f prepare-photocard.sql
-- Missing variables cause a syntax error and ON_ERROR_STOP prevents any commit.
\set ON_ERROR_STOP on
BEGIN;
SET LOCAL lock_timeout = '3s';
SET LOCAL statement_timeout = '15s';
CREATE TEMP TABLE demo_photocard_input ON COMMIT DROP AS
SELECT :'member_id'::bigint AS member_id,
       :'character_id'::bigint AS character_id,
       :'conversation_id'::bigint AS conversation_id,
       :'expected_count'::integer AS expected_count;

-- Record this original row privately before applying a committed copy.
SELECT p.* FROM public.photocard_progress p
JOIN demo_photocard_input i USING (member_id, character_id)
FOR UPDATE OF p;

DO $$
DECLARE changed integer;
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM public.conversations c JOIN demo_photocard_input i
        ON c.id=i.conversation_id AND c.member_id=i.member_id AND c.character_id=i.character_id
    ) THEN RAISE EXCEPTION 'Demo conversation ownership mismatch'; END IF;
    IF NOT EXISTS (
        SELECT 1 FROM public.photocard_grade_rates r JOIN demo_photocard_input i
        ON r.character_id=i.character_id
        GROUP BY r.character_id HAVING SUM(r.rate_percent)=100
    ) THEN RAISE EXCEPTION 'Grade rates must total 100'; END IF;
    IF NOT EXISTS (
        SELECT 1 FROM public.photocards p JOIN demo_photocard_input i ON p.character_id=i.character_id
        JOIN public.photocard_grade_rates r ON r.character_id=p.character_id AND r.grade_code=p.grade_code
        WHERE r.rate_percent>0 AND NOT EXISTS (
            SELECT 1 FROM public.member_photocards mp WHERE mp.member_id=i.member_id AND mp.photocard_id=p.id
        )
    ) THEN RAISE EXCEPTION 'No unowned card with positive configured rate'; END IF;
    UPDATE public.photocard_progress p SET message_count=47
    FROM demo_photocard_input i
    WHERE p.member_id=i.member_id AND p.character_id=i.character_id AND p.message_count=i.expected_count;
    GET DIAGNOSTICS changed = ROW_COUNT;
    IF changed<>1 THEN RAISE EXCEPTION 'Expected exactly one existing progress row, got %', changed; END IF;
END $$;
SELECT p.* FROM public.photocard_progress p JOIN demo_photocard_input i USING (member_id,character_id);
ROLLBACK;
-- Change only the final ROLLBACK to COMMIT in a reviewed execution copy after rehearsal.
-- After commit, do not restore the original count if subsequent chat/card activity occurred.
