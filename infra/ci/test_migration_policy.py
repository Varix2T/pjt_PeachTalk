import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from check_migration_policy import inspect, FLYWAY, ALEMBIC


class MRPolicyTests(unittest.TestCase):
    def setUp(self):
        self.directory=tempfile.TemporaryDirectory()
        self.addCleanup(self.directory.cleanup)
        self.repo=Path(self.directory.name)
        self.git('init','-q')
        self.git('config','user.name','Policy test')
        self.git('config','user.email','policy@example.invalid')
        self.write(FLYWAY+'V1__base.sql','CREATE TABLE members(id BIGINT PRIMARY KEY);\nCREATE TABLE messages(id BIGINT PRIMARY KEY);')
        self.write(ALEMBIC+'0001_base.py','# baseline')
        self.base=self.commit()

    def git(self,*args):
        return subprocess.check_output(['git','-C',str(self.repo),*args],stderr=subprocess.DEVNULL).decode().strip()

    def write(self,path,text):
        p=self.repo/path;p.parent.mkdir(parents=True,exist_ok=True);p.write_text(text,encoding='utf-8')

    def commit(self):
        self.git('add','-A');self.git('commit','-qm','fixture');return self.git('rev-parse','HEAD')

    def check(self,target=None): return inspect(self.repo,target or self.base,self.commit())

    def test_data_update_requires_execution_and_contract(self):
        self.write(FLYWAY+'V2__data.sql',"UPDATE members SET id=2 WHERE id=1;")
        report=self.check()
        self.assertEqual(report['result'],'REVIEW_REQUIRED')
        self.assertIn('DATA_REHEARSAL_REQUIRED',report['errors'][0]['reason'])

    def test_candidate_contract_cannot_execute_shell_or_write_history(self):
        import hashlib
        from check_migration_policy import CONTRACTS
        statement="UPDATE members SET id=2 WHERE id=1;"
        digest=hashlib.sha256(statement.encode()).hexdigest()
        self.write(FLYWAY+'V2__data.sql',statement)
        contract=dict(version=1,sql_sha256=digest,scenarios=[dict(name='unsafe',fixture_sql="COPY members TO PROGRAM 'id';",
            before=['SELECT true;'],after=['SELECT true;'],rules=[dict(table='members',key={'id':1},operation='update',columns=['id'])])])
        self.write(CONTRACTS+digest+'.json',json.dumps(contract))
        self.assertEqual(self.check()['result'],'REVIEW_REQUIRED')

    def test_no_migration_change_passes(self):
        self.write('README.md','docs')
        self.assertEqual(self.check()['result'],'POLICY_PASSED')

    def test_supported_table_column_and_multiple_files_pass(self):
        self.write(FLYWAY+'V2__events.sql','CREATE TABLE events(id BIGINT PRIMARY KEY, member_id BIGINT REFERENCES members(id));')
        self.write(FLYWAY+'V3__reference.sql','ALTER TABLE messages ADD COLUMN event_id BIGINT REFERENCES events(id); CREATE INDEX events_member ON events(member_id);')
        report=self.check()
        self.assertEqual(report['result'],'POLICY_PASSED',report)
        self.assertEqual(len(report['checked']),2)

    def test_unsupported_sql_reports_exact_file(self):
        path=FLYWAY+'V2__drop.sql';self.write(path,'ALTER TABLE members DROP COLUMN id;')
        report=self.check()
        self.assertEqual(report['result'],'REVIEW_REQUIRED')
        self.assertEqual(report['errors'][0]['file'],path)

    def test_existing_migration_edit_is_rejected(self):
        self.write(FLYWAY+'V1__base.sql','CREATE TABLE members(id INTEGER);')
        self.assertIn('checksum',self.check()['errors'][0]['reason'])

    def test_existing_migration_deletion_is_rejected(self):
        (self.repo/(FLYWAY+'V1__base.sql')).unlink()
        self.assertIn('deletion',self.check()['errors'][0]['reason'])

    def test_rename_is_rejected(self):
        (self.repo/(FLYWAY+'V1__base.sql')).rename(self.repo/(FLYWAY+'V1__renamed.sql'))
        self.assertEqual(self.check()['result'],'REVIEW_REQUIRED')

    def test_duplicate_normalized_version_is_rejected(self):
        self.write(FLYWAY+'V2__a.sql','CREATE TABLE a(id BIGINT);')
        self.write(FLYWAY+'V2_0__b.sql','CREATE TABLE b(id BIGINT);')
        self.assertTrue(any('collides' in e['reason'] for e in self.check()['errors']))

    def test_old_version_is_rejected(self):
        self.write(FLYWAY+'V0__a.sql','CREATE TABLE a(id BIGINT);')
        self.assertIn('newer',self.check()['errors'][0]['reason'])

    def test_repeatable_and_nested_migration_are_rejected(self):
        self.write(FLYWAY+'R__a.sql','CREATE TABLE a(id BIGINT);')
        self.write(FLYWAY+'nested/V2__a.sql','CREATE TABLE b(id BIGINT);')
        self.assertEqual(len(self.check()['errors']),2)

    def test_alembic_change_is_rejected_before_deployment(self):
        self.write(ALEMBIC+'0002_new.py','raise Exception("must never execute")')
        self.assertIn('Alembic',self.check()['errors'][0]['reason'])

    def test_target_advanced_detects_version_collision(self):
        self.write(FLYWAY+'V2__target.sql','CREATE TABLE target_table(id BIGINT);')
        target=self.commit()
        self.git('checkout','-q',self.base)
        self.write(FLYWAY+'V2__source.sql','CREATE TABLE source_table(id BIGINT);')
        self.assertIn('collides',self.check(target)['errors'][0]['reason'])

    def test_unchanged_migration_already_merged_is_not_reapproved(self):
        self.write(FLYWAY+'V2__a.sql','CREATE TABLE a(id BIGINT);')
        target=self.commit()
        self.git('checkout','-q',self.base)
        self.write(FLYWAY+'V2__a.sql','CREATE TABLE a(id BIGINT);')
        self.write('README.md','different source commit')
        report=self.check(target)
        self.assertEqual(report['result'],'POLICY_PASSED')
        self.assertEqual(report['checked'][0]['result'],'ALREADY_IN_TARGET')

    def test_unavailable_base_and_non_sha_fail_closed(self):
        for target in ('dev','f'*40):
            with self.assertRaises(ValueError):inspect(self.repo,target,self.base)

    def test_mr_python_code_is_never_executed(self):
        self.write('infra/ci/migration_compatibility.py','raise Exception("untrusted")')
        self.write(FLYWAY+'V2__safe.sql','ALTER TABLE members ADD COLUMN nickname TEXT;')
        self.assertEqual(self.check()['result'],'POLICY_PASSED')

    def test_constraint_existing_data_rejected_using_shared_policy(self):
        self.write(FLYWAY+'V2__unique.sql','CREATE UNIQUE INDEX only_one ON members(id);')
        self.assertIn('unique index',self.check()['errors'][0]['reason'])

    def test_command_line_failure_writes_actionable_report(self):
        self.write(FLYWAY+'V2__drop.sql','DROP TABLE members;')
        head=self.commit();output=self.repo/'report.json'
        script=Path(__file__).with_name('check_migration_policy.py')
        result=subprocess.run([sys.executable,str(script),'--repo',str(self.repo),'--target',self.base,'--head',head,'--output',str(output)],capture_output=True,text=True)
        self.assertEqual(result.returncode,1)
        self.assertIn('V2__drop.sql',result.stdout)
        self.assertEqual(json.loads(output.read_text())['result'],'REVIEW_REQUIRED')


if __name__=='__main__':unittest.main()
