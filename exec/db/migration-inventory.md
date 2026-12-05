# 기준 마이그레이션 파일 목록

기준 커밋: `5bfa87cb8162f3106517322fef8f968908f6527c`. 2026-11-18 읽기 전용 조회: 운영 Flyway V25 / Alembic 0005. 운영 이력은 적용 완료 상태이며, 제출용 DB 준비·덤프 작업은 보류 중이다.

## Flyway

- `backend/api/src/main/resources/db/migration/V1__create_member_tables.sql`
- `backend/api/src/main/resources/db/migration/V2__create_subscription_tables.sql`
- `backend/api/src/main/resources/db/migration/V3__insert_plan_seed.sql`
- `backend/api/src/main/resources/db/migration/V4__create_chat_tables.sql`
- `backend/api/src/main/resources/db/migration/V5__add_character_groups_and_public_fields.sql`
- `backend/api/src/main/resources/db/migration/V6__add_billing_tables.sql`
- `backend/api/src/main/resources/db/migration/V7__add_message_emotion.sql`
- `backend/api/src/main/resources/db/migration/V8__add_peachgirls_worldview_settings.sql`
- `backend/api/src/main/resources/db/migration/V9__add_message_client_message_id.sql`
- `backend/api/src/main/resources/db/migration/V10__update_character_tone_notes.sql`
- `backend/api/src/main/resources/db/migration/V11__update_character_tone_notes_v2.sql`
- `backend/api/src/main/resources/db/migration/V12__allow_cardless_canceled_contract.sql`
- `backend/api/src/main/resources/db/migration/V13__create_usage_charges.sql`
- `backend/api/src/main/resources/db/migration/V14__create_proactive_plans.sql`
- `backend/api/src/main/resources/db/migration/V15__add_proactive_settings.sql`
- `backend/api/src/main/resources/db/migration/V16__add_push_tokens.sql`
- `backend/api/src/main/resources/db/migration/V17__add_tts_voice.sql`
- `backend/api/src/main/resources/db/migration/V18__add_proactive_schedule_plans.sql`
- `backend/api/src/main/resources/db/migration/V19__create_character_images.sql`
- `backend/api/src/main/resources/db/migration/V20__add_character_bgm.sql`
- `backend/api/src/main/resources/db/migration/V21__add_payment_refunds.sql`
- `backend/api/src/main/resources/db/migration/V22__create_photocard_tables.sql`
- `backend/api/src/main/resources/db/migration/V23__add_character_hidden_at.sql`
- `backend/api/src/main/resources/db/migration/V24__create_character_events.sql`
- `backend/api/src/main/resources/db/migration/V25__refine_peachgirls_chat_reactions.sql`

## Alembic

- `ai-service/alembic/versions/0001_enable_pgvector.py`
- `ai-service/alembic/versions/0002_create_memory_tables.py`
- `ai-service/alembic/versions/0003_memory_version_state_and_event_date.py`
- `ai-service/alembic/versions/0004_memory_embedding_columns.py`
- `ai-service/alembic/versions/0005_memory_jobs.py`

시연 데이터 조정 SQL은 스키마 마이그레이션에 추가하지 않는다.
