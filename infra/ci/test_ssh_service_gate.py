import hashlib
import io
import json
import os
from pathlib import Path
import tarfile
import tempfile
import unittest
from unittest.mock import patch

from ssh_service_gate import DATA, LIMIT, SCRIPTS, main, unpack


class GateTests(unittest.TestCase):
    def payload(self, extra=None, changed=False):
        out = io.BytesIO()
        with tarfile.open(fileobj=out, mode='w') as archive:
            for name in SCRIPTS + DATA:
                data = b'changed' if changed and name == SCRIPTS[0] else b'approved'
                entry = tarfile.TarInfo('./' + name)
                entry.size = len(data)
                archive.addfile(entry, io.BytesIO(data))
            if extra:
                archive.addfile(extra, io.BytesIO(b''))
        return out.getvalue()

    def setUp(self):
        self.hashes = {name: hashlib.sha256(b'approved').hexdigest() for name in SCRIPTS}

    def test_approved_payload(self):
        self.assertEqual(set(unpack(self.payload(), self.hashes)), set(SCRIPTS + DATA))

    def test_changed_code_rejected(self):
        with self.assertRaises(ValueError):
            unpack(self.payload(changed=True), self.hashes)

    def test_paths_duplicates_links_rejected(self):
        for name in ('../escape', '/tmp/escape', 'extra', './git-user'):
            with self.subTest(name=name), self.assertRaises(ValueError):
                unpack(self.payload(tarfile.TarInfo(name)), self.hashes)
        link = tarfile.TarInfo('./git-user')
        link.type = tarfile.SYMTYPE
        link.linkname = '/etc/passwd'
        with self.assertRaises(ValueError):
            unpack(self.payload(link), self.hashes)

    def test_oversize_rejected(self):
        with self.assertRaises(ValueError):
            unpack(b'x' * (LIMIT + 1), self.hashes)

    def test_unapproved_command_delegates_to_original_restriction(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            (root / 'gate-config.json').write_text(json.dumps({
                'command_sha256': hashlib.sha256(b'approved').hexdigest(),
                'legacy_command': '/usr/bin/python3 -I -c "raise SystemExit(125)"'}))
            with patch.dict(os.environ, {'SSH_ORIGINAL_COMMAND': 'id'}), \
                    patch('ssh_service_gate.os.execv', side_effect=SystemExit(125)) as execute:
                with self.assertRaises(SystemExit):
                    main(root)
                execute.assert_called_once_with('/usr/bin/python3',
                    ['/usr/bin/python3', '-I', '-c', 'raise SystemExit(125)'])


if __name__ == '__main__':
    unittest.main()
