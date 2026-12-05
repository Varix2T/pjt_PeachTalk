import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest


class MountedWorkerEntryPointTest(unittest.TestCase):
    @unittest.skipIf(sys.platform == 'win32', 'asyncio Unix signal handlers')
    def test_absolute_entrypoint_imports_app_from_workdir(self):
        entry = Path(__file__).with_name('graceful_memory_worker.py').resolve()
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            package = root / 'app' / 'memory'
            package.mkdir(parents=True)
            (package / 'jobs.py').write_text('''
import sys
async def run_once(connection, **kwargs):
    assert kwargs['max_jobs'] == 1
    return 1
async def run_worker_loop(stop):
    module = sys.modules[__name__]
    assert await module.run_once(None, max_jobs=10) == 1
    stop.set()
    assert await module.run_once(None) == 0
    print('MOUNTED_WORKER_OK')
''')
            env = dict(os.environ)
            env.pop('PYTHONPATH', None)
            result = subprocess.run([sys.executable, str(entry)], cwd=root,
                                    env=env, capture_output=True, text=True, timeout=10)
            self.assertEqual(result.returncode, 0, result.stderr)
            self.assertIn('MOUNTED_WORKER_OK', result.stdout)
