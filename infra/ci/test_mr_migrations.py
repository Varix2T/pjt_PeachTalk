import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
import check_mr_migrations as runner


class MRWebhookTests(unittest.TestCase):
    def setUp(self):
        self.directory=tempfile.TemporaryDirectory();self.addCleanup(self.directory.cleanup)
        self.root=Path(self.directory.name);self.output=self.root/'report.json'
        self.mr={'iid':7,'sha':'a'*40,'source_project_id':runner.PROJECT,'target_project_id':runner.PROJECT,'target_branch':'dev','state':'opened'}
        self.target='b'*40

    def api(self,path,data=None):
        if '/merge_requests/7' in path:return self.mr
        if '/repository/branches/' in path:return {'commit':{'id':self.target}}
        raise AssertionError(path)

    def execute(self, report=None):
        with patch.object(runner,'api',side_effect=self.api),patch.object(runner,'fetch') as fetch,patch.object(runner,'status') as status,patch.object(runner.checker,'git',return_value=self.target.encode()),patch.object(runner.checker,'inspect',return_value=report or {'result':'POLICY_PASSED','errors':[]}) as inspect:
            result=runner.run(self.root,7,'a'*40,self.output)
            return result,fetch.call_count,status.call_args_list,inspect.call_count

    def test_success_reports_only_event_sha(self):
        result,_,calls,count=self.execute()
        self.assertEqual((result,count),(0,1))
        self.assertEqual([c.args[:2] for c in calls],[('a'*40,'running'),('a'*40,'success')])

    def test_failed_policy_publishes_filename(self):
        result,_,calls,_=self.execute({'result':'REVIEW_REQUIRED','errors':[{'file':'db/V25__drop.sql','reason':'DROP unsupported'}]})
        self.assertEqual(result,1);self.assertEqual(calls[-1].args[1],'failed')
        self.assertIn('V25__drop.sql',calls[-1].args[2])

    def test_superseded_webhook_does_not_report_new_revision(self):
        self.mr['sha']='d'*40
        result,fetch,calls,count=self.execute()
        self.assertEqual((result,fetch,calls,count),(0,0,[],0))
        self.assertEqual(json.loads(self.output.read_text())['result'],'SKIPPED_STALE')

    def test_closed_mr_does_not_run(self):
        self.mr['state']='closed'
        self.assertEqual(self.execute()[1],0)

    def test_target_change_during_check_cancels_result(self):
        def api(path,data=None):
            if '/repository/branches/' in path:return {'commit':{'id':'c'*40}}
            return self.api(path,data)
        with patch.object(runner,'api',side_effect=api),patch.object(runner,'fetch'),patch.object(runner,'status') as status,patch.object(runner.checker,'git',return_value=self.target.encode()),patch.object(runner.checker,'inspect',return_value={'result':'POLICY_PASSED','errors':[]}):
            self.assertEqual(runner.run(self.root,7,'a'*40,self.output),1)
            self.assertEqual(status.call_args.args[1],'canceled')

    def test_wrong_target_or_project_rejected(self):
        for mismatch in ({'target_branch':'master'},{'source_project_id':1},{'target_project_id':1}):
            with patch.object(runner,'api',return_value=dict(self.mr,**mismatch)),self.assertRaises(ValueError):
                runner.run(self.root,7,'a'*40,self.output)

    def test_invalid_event_input_does_not_call_api(self):
        for iid,sha in [(0,'a'*40),(7,'dev'),(7,'a'*39)]:
            with patch.object(runner,'api') as api,self.assertRaises(ValueError):runner.run(self.root,iid,sha,self.output)
            api.assert_not_called()

    def test_fetch_failure_never_publishes_success(self):
        with patch.object(runner,'api',side_effect=self.api),patch.object(runner,'fetch',side_effect=ValueError('failed')),patch.object(runner,'status') as status:
            self.assertEqual(runner.run(self.root,7,'a'*40,self.output),1)
            self.assertEqual(status.call_args.args[1],'failed')
            self.assertEqual(json.loads(self.output.read_text())['result'],'COMPARISON_FAILED')


if __name__=='__main__':unittest.main()
