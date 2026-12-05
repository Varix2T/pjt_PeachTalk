import copy
import json
import os
import tempfile
import unittest
from pathlib import Path
from migration_compatibility import classify
from migration_sql import trees, verify_rows, contract_for
from migration_data_rehearsal import rehearse


class DataPolicyTests(unittest.TestCase):
    def test_postgres_strings_case_values_join_and_functions(self):
        sql = """UPDATE notes AS n SET body=CASE WHEN n.code='a' THEN replace(n.body,'old','new') ELSE n.body END || E'\\n' || v.body,
        revision=n.revision+1, updated_at=now()
        FROM (VALUES ('a',$tag$Unicode 한글; -- text$tag$)) v(code,body)
        WHERE n.code=v.code AND strpos(n.body,v.body)=0;"""
        self.assertEqual(classify(sql)[0]['columns'], ['body','revision','updated_at'])

    def test_ordinary_update_and_insert_not_version_specific(self):
        self.assertEqual(classify("UPDATE arbitrary_table SET label='new' WHERE id=42;")[0]['kind'], 'data_update')
        self.assertEqual(classify("INSERT INTO arbitrary_table(id,label) VALUES (42,'new');")[0]['kind'], 'data_insert')

    def test_syntax_error_is_not_a_policy_error(self):
        with self.assertRaisesRegex(ValueError, 'SQL_SYNTAX_ERROR'):
            classify('UPDATE notes SET WHERE;')

    def test_unsafe_commands_are_not_hidden_by_update(self):
        for sql in ["UPDATE notes SET body='x';", "UPDATE notes SET body='x' WHERE id=1; DROP TABLE members;",
                    "UPDATE notes SET body=pg_read_file('/etc/passwd') WHERE id=1;",
                    "UPDATE notes SET body=custom_function() WHERE id=1;",
                    "WITH d AS (DELETE FROM members RETURNING id) UPDATE notes SET body='x' WHERE id IN (SELECT id FROM d);",
                    "UPDATE public.flyway_schema_history SET success=true WHERE version='1';",
                    "UPDATE notes SET body='x' WHERE id IN (SELECT oid FROM pg_catalog.pg_class);",
                    "COPY notes TO PROGRAM 'id';", "DO $$ BEGIN END $$;"]:
            with self.subTest(sql=sql), self.assertRaises(ValueError): classify(sql)

    def test_missing_contract_never_approves_syntax(self):
        with tempfile.TemporaryDirectory() as directory, self.assertRaisesRegex(ValueError, 'DATA_REHEARSAL_REQUIRED'):
            contract_for("UPDATE notes SET body='x' WHERE id=1;", Path(directory)/'missing.json')

    def test_unrelated_rows_columns_missing_targets_and_noops_fail(self):
        before={'notes':[{'id':1,'body':'old','private':'keep'},{'id':2,'body':'control','private':'keep'}], 'members':[{'id':7}]}
        changes=classify("UPDATE notes SET body='new' WHERE id=1;")
        rules=[dict(table='notes',key={'id':1},operation='update',columns=['body'])]
        good=copy.deepcopy(before);good['notes'][0]['body']='new'
        verify_rows(before,good,rules,changes)
        bad=[]
        extra=copy.deepcopy(good);extra['notes'][1]['body']='oops';bad.append(extra)
        extra=copy.deepcopy(good);extra['notes'][0]['private']='oops';bad.append(extra)
        extra=copy.deepcopy(good);extra['members']=[];bad.append(extra)
        extra=copy.deepcopy(good);extra['notes'].pop(0);bad.append(extra)
        bad.append(before)
        for value in bad:
            with self.assertRaises(ValueError):verify_rows(before,value,rules,changes)
        with self.assertRaises(ValueError):verify_rows({'notes':[]},{'notes':[]},rules,changes)

    def test_nullable_addition_does_not_disguise_unrelated_rewrite(self):
        changes=classify("ALTER TABLE notes ADD COLUMN optional TEXT; UPDATE notes SET body='new' WHERE id=1;")
        before={'notes':[{'id':1,'body':'old'},{'id':2,'body':'control'}]}
        after={'notes':[{'id':1,'body':'new','optional':None},{'id':2,'body':'control','optional':None}]}
        rules=[dict(table='notes',key={'id':1},operation='update',columns=['body'])]
        verify_rows(before,after,rules,changes)
        after['notes'][1]['optional']='unapproved'
        with self.assertRaises(ValueError):verify_rows(before,after,rules,changes)

    def test_insert_preserves_existing_rows(self):
        changes=classify("INSERT INTO notes(id,body) VALUES (2,'new');")
        rule=dict(table='notes',key={'id':2},operation='insert',columns=['id','body'])
        verify_rows({'notes':[{'id':1,'body':'old'}]}, {'notes':[{'id':1,'body':'old'},{'id':2,'body':'new'}]},[rule],changes)


@unittest.skipUnless(os.environ.get('RUN_SQL_DOCKER_TESTS') == '1', 'explicit local Docker integration test')
class PostgreSQLDataTests(unittest.TestCase):
    baseline=["CREATE TABLE notes(id INT PRIMARY KEY, body TEXT NOT NULL); INSERT INTO notes VALUES (1,'old'),(2,'control');"]

    def contract(self):
        return {'scenarios':[dict(name='bounded-update',before=["SELECT body='old' FROM notes WHERE id=1;"],
            after=["SELECT body='new' FROM notes WHERE id=1;"],rules=[dict(table='notes',key={'id':1},operation='update',columns=['body'])])]}

    def test_update_executes_on_postgres_and_preserves_control(self):
        sql="UPDATE notes SET body='new' WHERE id=1;"
        self.assertEqual(rehearse(self.baseline,sql,classify(sql),self.contract())['result'],'PASSED')

    def test_insert_executes_on_postgres(self):
        sql="INSERT INTO notes(id,body) VALUES (3,'inserted');"
        case=dict(name='insert',before=['SELECT count(*)=2 FROM notes;'],after=["SELECT count(*)=1 FROM notes WHERE id=3 AND body='inserted';"],
                  rules=[dict(table='notes',key={'id':3},operation='insert',columns=['id','body'])])
        self.assertEqual(rehearse(self.baseline,sql,classify(sql),{'scenarios':[case]})['result'],'PASSED')

    def test_broad_update_fails_even_when_sql_is_valid(self):
        sql="UPDATE notes SET body='new' WHERE id IN (1,2);"
        with self.assertRaisesRegex(ValueError,'unrelated rows'):
            rehearse(self.baseline,sql,classify(sql),self.contract())

    def test_zero_target_and_wrong_value_fail(self):
        for sql in ["UPDATE notes SET body='new' WHERE id=99;", "UPDATE notes SET body='wrong' WHERE id=1;"]:
            with self.subTest(sql=sql), self.assertRaisesRegex(ValueError,'DATA_SCOPE_FAILED|DATA_ASSERTION_FAILED'):
                rehearse(self.baseline,sql,classify(sql),self.contract())


if __name__ == '__main__': unittest.main()
