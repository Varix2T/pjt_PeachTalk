import unittest
import json
import hashlib
import tempfile
from pathlib import Path
from unittest.mock import patch
from migration_compatibility import POLICY, classify, validate_additions, verify_catalog
from rolling_services import require_compatibility, fail_closed


class MigrationPolicyTests(unittest.TestCase):
    def test_nullable_additions(self):
        for datatype in ('TIMESTAMPTZ','TEXT','BOOLEAN','BIGINT','INTEGER','DATE','VARCHAR(128)'):
            with self.subTest(datatype=datatype):
                self.assertEqual(classify('-- reviewed\nALTER TABLE public.characters ADD COLUMN optional_field '+datatype+';'), [{'kind':'column','table':'characters','name':'optional_field'}])

    def test_unsafe_or_unrecognised_sql_requires_review(self):
        for sql in (
            'ALTER TABLE characters DROP COLUMN name;',
            'ALTER TABLE characters RENAME COLUMN name TO label;',
            'ALTER TABLE characters ADD COLUMN field TEXT NOT NULL;',
            "ALTER TABLE characters ADD COLUMN field TEXT DEFAULT 'value';",
            'ALTER TABLE characters ADD COLUMN field TEXT UNIQUE;',
            'ALTER TABLE characters ADD COLUMN field TEXT; DELETE FROM characters;',
            'ALTER TABLE ai.characters ADD COLUMN field TEXT;',
            'ALTER TABLE characters ADD COLUMN field TEXT GENERATED ALWAYS AS (name) STORED;',
            'UPDATE characters SET name=\'x\';',
        ):
            with self.subTest(sql=sql), self.assertRaises(ValueError): classify(sql)

    def test_postgres_comments_are_not_executable_statements(self):
        self.assertEqual(classify('ALTER TABLE characters ADD COLUMN field TEXT; /* harmless */'),
                         [{'kind':'column','table':'characters','name':'field'}])
        with self.assertRaises(ValueError):
            classify('ALTER TABLE characters ADD COLUMN field TEXT; /* harmless */ DROP TABLE members;')

    def test_tables_foreign_keys_checks_indexes_and_multiple_columns(self):
        changes = classify("""
        CREATE TABLE events (
          id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
          owner_id BIGINT NOT NULL REFERENCES members(id),
          body TEXT NOT NULL, status VARCHAR(20) NOT NULL DEFAULT 'PENDING',
          created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
          link TEXT, label TEXT,
          CONSTRAINT state CHECK (status IN ('PENDING','SENT')),
          CONSTRAINT link_pair CHECK ((link IS NULL) = (label IS NULL)),
          CONSTRAINT secure CHECK (link IS NULL OR link LIKE 'https://%'),
          UNIQUE (owner_id, id));
        CREATE INDEX event_owner ON events(owner_id, created_at);
        CREATE UNIQUE INDEX event_identity ON events(id);
        ALTER TABLE messages ADD COLUMN event_id BIGINT REFERENCES events(id), ADD COLUMN metadata JSONB;
        """)
        validate_additions(changes, ['members','messages'])
        self.assertEqual([c['kind'] for c in changes], ['table','index','index','column','column'])

    def test_literals_do_not_turn_into_sql_or_comments(self):
        self.assertEqual(len(classify("CREATE TABLE notes (body TEXT DEFAULT 'it''s; -- not SQL');")),1)

    def test_executable_and_destructive_forms_are_rejected(self):
        for statement in (
            'CREATE TABLE t AS SELECT * FROM members;',
            "CREATE TABLE t (v TEXT DEFAULT evil());",
            'CREATE TABLE t (v TEXT, CHECK (evil(v)));',
            'CREATE TABLE t (v TEXT, CHECK (v::text IS NULL));',
            'CREATE TABLE t (LIKE members INCLUDING ALL);',
            'CREATE TABLE t (id BIGINT REFERENCES members(id) ON DELETE CASCADE);',
            'CREATE INDEX x ON members (lower(email));',
            'CREATE INDEX x ON members (email) WHERE evil();',
            'CREATE TABLE ai.t (id BIGINT);',
            'CREATE TABLE t (id BIGINT); DROP TABLE members;',
            'DO $$BEGIN END$$;',
            'ALTER TABLE messages ADD COLUMN id BIGINT REFERENCES events(id) ON DELETE CASCADE;',
        ):
            with self.subTest(statement=statement), self.assertRaises(ValueError): classify(statement)

    def test_existing_unique_indexes_and_table_replacement_require_review(self):
        for statement in ('CREATE UNIQUE INDEX u ON members(email);','CREATE TABLE members(id BIGINT);','ALTER TABLE missing ADD COLUMN x TEXT;'):
            with self.subTest(statement=statement), self.assertRaises(ValueError):
                validate_additions(classify(statement), ['members'])

    def test_catalog_rejects_changed_or_removed_existing_definitions(self):
        before={'column:t.x':'old','constraint:t.pk':'definition'}
        verify_catalog(before, dict(before, **{'column:t.y':'new'}))
        for after in ({'column:t.x':'old'},dict(before, **{'column:t.x':'changed'})):
            with self.assertRaises(RuntimeError): verify_catalog(before,after)

    def test_overlapping_pending_data_contracts_stop_before_resources(self):
        from migration_compatibility import rehearse
        statement="UPDATE notes SET body='new' WHERE id=1;"
        contract=dict(version=1,sql_sha256=hashlib.sha256(statement.encode()).hexdigest(),scenarios=[dict(
            name='single-update',before=["SELECT count(*)=1 FROM notes WHERE id=1;"],
            after=["SELECT body='new' FROM notes WHERE id=1;"],
            rules=[dict(table='notes',key={'id':1},operation='update',columns=['body'])])])
        candidates=[(dict(data_contract=contract),statement)]*2
        with patch('migration_compatibility.candidate_sql',return_value=candidates), patch('migration_compatibility.b.docker') as docker:
            with self.assertRaisesRegex(ValueError,'DATA_BATCH_REHEARSAL_REQUIRED'):
                rehearse(Path('/unused'),{'images':{'backend':'candidate'}},[],'',['25','26'],[],{},'db','redis')
            docker.assert_not_called()

    def test_unchanged_schema_needs_no_approval(self):
        self.assertEqual(require_compatibility(Path('/unused'), {}, [], '0005', [], ['0005']), 'UNCHANGED_SCHEMA')

    def test_no_automatic_context_preserves_manual_gate(self):
        with tempfile.TemporaryDirectory() as directory, self.assertRaisesRegex(ValueError, 'MIGRATION_COMPATIBILITY_REQUIRED'):
            require_compatibility(Path(directory), {'source_sha':'a'*40}, [], '0005', ['23'], ['0005'])

    def test_cached_approval_refreshes_after_history_images_or_policy_change(self):
        manifest={'source_sha':'a'*40,'images':{'backend':'new'}}
        context={'old_images':{'backend':'old'},'db_image':'db','redis_image':'redis'}
        for mismatch in ({'flyway_before':['previous']},{'old_images':{'backend':'older'}},{'policy':'nullable-column-rehearsal-v1'}):
            with self.subTest(mismatch=mismatch), tempfile.TemporaryDirectory() as directory:
                root=Path(directory); evidence=root/'evidence.json';evidence.write_text('{}')
                proof=dict(policy=POLICY,images=manifest['images'],old_images=context['old_images'],flyway_before=[],alembic_before='0005',target_alembic=['0005'],result='PASSED',old_and_new_requests_passed=True,rollback_passed=True,candidate_visibility_preserved=True,candidate_batch_visibility_preserved=True,rollback_capability_preserved=True,evidence=str(evidence),evidence_sha256=hashlib.sha256(evidence.read_bytes()).hexdigest())
                approval=root/'approvals';approval.mkdir();path=approval/(manifest['source_sha']+'.json')
                path.write_text(json.dumps(dict(proof,**mismatch)))
                with patch('migration_compatibility.rehearse',return_value=proof) as run, patch('rolling_services.b.history',return_value=[]),patch('rolling_services.common.ai_revision',return_value='0005'):
                    self.assertEqual(require_compatibility(root,manifest,[],'0005',[],['0005'],context),'APPROVED_EXPAND_MIGRATION')
                    run.assert_called_once()
                    require_compatibility(root,manifest,[],'0005',[],['0005'],context)
                    run.assert_called_once()

    def test_tampered_cached_evidence_is_not_silently_replaced(self):
        with tempfile.TemporaryDirectory() as directory:
            root=Path(directory);(root/'approvals').mkdir()
            (root/'approvals'/('a'*40+'.json')).write_text(json.dumps({'policy':POLICY,'evidence':str(root/'missing')}))
            with patch('migration_compatibility.rehearse') as run, self.assertRaisesRegex(ValueError,'missing or changed'):
                require_compatibility(root,{'source_sha':'a'*40},[],'0005',[],['0005'],{'old_images':{}})
            run.assert_not_called()

    def test_failed_rehearsal_never_writes_approval(self):
        manifest={'source_sha':'a'*40,'images':{'backend':'new'}}
        context={'old_images':{'backend':'old'},'db_image':'db','redis_image':'redis'}
        with tempfile.TemporaryDirectory() as directory:
            root=Path(directory)
            for result in ('FAILED','BLOCKED_ROLLBACK_CAPABILITY'):
                with patch('migration_compatibility.rehearse', return_value={'result':result}), self.assertRaises(ValueError):
                    require_compatibility(root,manifest,[],'0005',['23'],['0005'],context)
            self.assertFalse((root/'approvals').exists())

    def test_changed_production_history_never_writes_approval(self):
        manifest={'source_sha':'a'*40,'images':{'backend':'new'}}
        context={'old_images':{'backend':'old'},'db_image':'db','redis_image':'redis'}
        proof=dict(result='PASSED',images=manifest['images'],old_images=context['old_images'],old_and_new_requests_passed=True,rollback_passed=True,candidate_visibility_preserved=True,candidate_batch_visibility_preserved=True)
        with tempfile.TemporaryDirectory() as directory:
            root=Path(directory)
            with patch('migration_compatibility.rehearse', return_value=proof), patch('rolling_services.b.history',return_value=['changed']), self.assertRaisesRegex(ValueError,'history changed'):
                require_compatibility(root,manifest,[],'0005',['23'],['0005'],context)
            self.assertFalse((root/'approvals').exists())

    def test_fail_closed_never_starts_legacy_and_blocks_nginx(self):
        with patch('rolling_services.replace_include') as replace, patch('rolling_services.b.run'), patch('rolling_services.b.docker') as docker:
            fail_closed(Path('/test/upstream'),{'nginx':['nginx']},['old-api','new-api','batch','old-api'])
            self.assertIn(b'down;',replace.call_args.args[1])
            self.assertEqual([c.args for c in docker.call_args_list],[('stop','--time','120','old-api'),('stop','--time','120','new-api'),('stop','--time','120','batch')])

    def test_failed_nginx_reload_still_stops_every_api_and_batch(self):
        with patch('rolling_services.replace_include'), patch('rolling_services.b.run',side_effect=RuntimeError('reload failed')), patch('rolling_services.b.docker') as docker, self.assertRaises(RuntimeError):
            fail_closed(Path('/test/upstream'),{'nginx':['nginx']},['old-api','new-api','batch'])
        self.assertEqual(docker.call_count,3)

    def test_unknown_visibility_candidate_cannot_use_manual_approval(self):
        manifest={'source_sha':'a'*40,'images':{'backend':'new'}}
        proof=dict(images=manifest['images'],flyway_before=[],alembic_before='0005',target_alembic=['0005'],old_and_new_requests_passed=True,rollback_passed=True,evidence='manual')
        with tempfile.TemporaryDirectory() as directory:
            p=Path(directory)/'approvals';p.mkdir();(p/(manifest['source_sha']+'.json')).write_text(json.dumps(proof))
            with self.assertRaisesRegex(ValueError,'Candidate must preserve'):
                require_compatibility(Path(directory),manifest,[],'0005',['23'],['0005'],{'old_images':{}},manifest['source_sha'])

    def test_initial_release_requires_exact_bootstrap_source(self):
        manifest={'source_sha':'a'*40,'images':{'backend':'new'}}
        proof=dict(images=manifest['images'],flyway_before=[],alembic_before='0005',target_alembic=['0005'],old_and_new_requests_passed=True,rollback_passed=True,evidence='manual',candidate_visibility_preserved=True,candidate_batch_visibility_preserved=True,rollback_capability_preserved=False)
        with tempfile.TemporaryDirectory() as directory:
            p=Path(directory)/'approvals';p.mkdir();(p/(manifest['source_sha']+'.json')).write_text(json.dumps(proof))
            with self.assertRaisesRegex(ValueError,'ROLLBACK_CAPABILITY_REQUIRED'):
                require_compatibility(Path(directory),manifest,[],'0005',['23'],['0005'],{'old_images':{}},'b'*40)
            self.assertEqual(require_compatibility(Path(directory),manifest,[],'0005',['23'],['0005'],{'old_images':{}},'a'*40),'APPROVED_VISIBILITY_BOOTSTRAP_FAIL_CLOSED')


if __name__ == '__main__': unittest.main()
