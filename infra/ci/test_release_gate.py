import hashlib
import io
from pathlib import Path
import tarfile
import unittest

from release_gate import SCRIPTS, unpack


class ReleaseGateTests(unittest.TestCase):
    def setUp(self):
        self.files = {n: Path(__file__).with_name(n).read_bytes() for n in SCRIPTS}
        self.hashes = {n: hashlib.sha256(v).hexdigest() for n, v in self.files.items()}
        self.files['service-manifest.json'] = b'{}'

    def packet(self, files):
        result = io.BytesIO()
        with tarfile.open(fileobj=result, mode='w:') as tar:
            for n, data in files.items():
                entry = tarfile.TarInfo(n)
                entry.size = len(data)
                tar.addfile(entry, io.BytesIO(data))
        return result.getvalue()

    def test_exact_approved_transport(self):
        self.assertEqual(unpack(self.packet(self.files), self.hashes), self.files)

    def test_tampering_missing_and_extra_files_rejected(self):
        cases = [dict(self.files, **{'rolling_services.py': b'changed'}),
                 {k: v for k, v in self.files.items() if k != 'release_gate.py'},
                 dict(self.files, **{'../unexpected': b'extra'})]
        for case in cases:
            with self.subTest(files=list(case)), self.assertRaises(ValueError):
                unpack(self.packet(case), self.hashes)

    def test_symlink_rejected(self):
        result = io.BytesIO()
        with tarfile.open(fileobj=result, mode='w:') as tar:
            entry = tarfile.TarInfo('service-manifest.json')
            entry.type = tarfile.SYMTYPE
            entry.linkname = '/etc/passwd'
            tar.addfile(entry)
        with self.assertRaises(ValueError):
            unpack(result.getvalue(), self.hashes)
