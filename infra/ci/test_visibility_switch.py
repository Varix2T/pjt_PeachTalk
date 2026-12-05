from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
from switch_api_upstream import switch


class VisibilitySwitchTests(unittest.TestCase):
    def test_failed_public_check_cannot_restore_legacy_upstream(self):
        with tempfile.TemporaryDirectory() as directory:
            path=Path(directory)/'upstream.conf';path.write_text('server 127.0.0.1:18085;\n')
            with patch('switch_api_upstream.check_health',side_effect=[None,RuntimeError('public failed')]), patch('switch_api_upstream.subprocess.run') as run, self.assertRaises(RuntimeError):
                switch(path,'http://127.0.0.1:18084/api/health','https://fixture.invalid/api/health',['nginx'],rollback_allowed=False)
            self.assertIn('18084',path.read_text())
            self.assertEqual(run.call_count,2)

    def test_supported_previous_version_can_be_restored(self):
        with tempfile.TemporaryDirectory() as directory:
            path=Path(directory)/'upstream.conf';original='server 127.0.0.1:18085;\n';path.write_text(original)
            with patch('switch_api_upstream.check_health',side_effect=[None,RuntimeError('public failed')]), patch('switch_api_upstream.subprocess.run') as run, self.assertRaises(RuntimeError):
                switch(path,'http://127.0.0.1:18084/api/health','https://fixture.invalid/api/health',['nginx'])
            self.assertEqual(path.read_text(),original)
            self.assertEqual(run.call_count,4)

    def test_candidate_health_failure_never_changes_route(self):
        with tempfile.TemporaryDirectory() as directory:
            path=Path(directory)/'upstream.conf';original='server 127.0.0.1:18085;\n';path.write_text(original)
            with patch('switch_api_upstream.check_health',side_effect=RuntimeError('candidate failed')), patch('switch_api_upstream.subprocess.run') as run, self.assertRaises(RuntimeError):
                switch(path,'http://127.0.0.1:18084/api/health','https://fixture.invalid/api/health',['nginx'],rollback_allowed=False)
            self.assertEqual(path.read_text(),original)
            run.assert_not_called()
