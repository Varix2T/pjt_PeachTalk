import json
import io
import os
import stat
import tarfile
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import deploy_admin as deploy


class AdminDeploymentTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.dist = self.root / 'dist'
        (self.dist / 'assets').mkdir(parents=True)
        (self.dist / 'index.html').write_text('<script src="/admin/assets/new.js"></script>')
        (self.dist / 'assets/new.js').write_text('new')
        self.web = self.root / 'www'
        self.old = self.web / 'releases/old'
        (self.old / 'assets').mkdir(parents=True)
        (self.old / 'index.html').write_text('old')
        (self.old / 'assets/old.js').write_text('old')
        (self.web / 'admin').symlink_to(self.old, target_is_directory=True)
        self.patch = patch.object(deploy, 'DIST', self.dist)
        self.patch.start()
        self.addCleanup(self.patch.stop)
        self.sha = 'a' * 40
        self.manifest = {'source_sha': self.sha, 'files': deploy.inventory(self.dist)}

    def publish(self, head=None, check=None):
        return deploy.publish(self.manifest, self.web, head or (lambda: self.sha), check or (lambda *_: None))

    def test_publish_retains_old_assets(self):
        result = self.publish()
        self.assertEqual(result['result'], 'DEPLOY_PASSED')
        current = (self.web / 'admin').resolve()
        self.assertEqual((current / 'assets/old.js').read_text(), 'old')
        self.assertEqual((current / 'assets/new.js').read_text(), 'new')
        self.assertFalse((self.web / '.admin-pending.json').exists())

    def test_old_build_cannot_replace_latest(self):
        self.assertEqual(self.publish(head=lambda: 'b' * 40)['result'], 'SKIPPED_STALE')
        self.assertEqual((self.web / 'admin').resolve(), self.old)

    def test_dev_advancing_during_copy_skips_switch(self):
        heads = iter([self.sha, 'b' * 40])
        self.assertEqual(self.publish(head=lambda: next(heads))['result'], 'SKIPPED_STALE')
        self.assertEqual((self.web / 'admin').resolve(), self.old)

    def test_health_failure_restores_previous(self):
        def fail(*_):
            raise ValueError('HTTP hash mismatch')
        with self.assertRaises(ValueError):
            self.publish(check=fail)
        self.assertEqual((self.web / 'admin').resolve(), self.old)

    def test_tampered_build_never_publishes(self):
        (self.dist / 'assets/new.js').write_text('changed')
        with self.assertRaises(ValueError):
            self.publish()
        self.assertEqual((self.web / 'admin').resolve(), self.old)

    def test_missing_asset_never_publishes(self):
        (self.dist / 'index.html').write_text('<script src="/admin/assets/missing.js"></script>')
        self.manifest['files'] = deploy.inventory(self.dist)
        with self.assertRaises(ValueError):
            self.publish()

    def test_secret_file_rejected(self):
        (self.dist / '.env').write_text('not a real secret')
        with self.assertRaises(ValueError):
            deploy.inventory(self.dist)

    def test_symlink_rejected(self):
        (self.dist / 'assets/link.js').symlink_to(self.old / 'assets/old.js')
        with self.assertRaises(ValueError):
            deploy.inventory(self.dist)

    def test_interrupted_previous_deployment_recovers(self):
        broken = self.web / 'releases/interrupted'
        broken.mkdir()
        deploy.replace_link(self.web / 'admin', broken)
        (self.web / '.admin-pending.json').write_text(json.dumps({'previous': str(self.old)}))
        result = self.publish()
        self.assertEqual(result['previous'], str(self.old))

    def test_immutable_asset_collision_rejected(self):
        (self.old / 'assets/new.js').write_text('different old bytes')
        with self.assertRaises(ValueError):
            self.publish()
        self.assertEqual((self.web / 'admin').resolve(), self.old)

    def test_deploy_without_ec2_authorization_never_reads_manifest(self):
        with patch.dict('os.environ', {}, clear=True), patch.object(deploy, 'git') as git:
            with self.assertRaisesRegex(ValueError, 'Successful EC2 CI'):
                deploy.deploy()
            git.assert_not_called()
        self.assertEqual((self.web / 'admin').resolve(), self.old)

    def test_deploy_from_dev_ci_rejected(self):
        with patch.dict('os.environ', {'ADMIN_DEPLOY_AUTHORIZATION': 'ec2-ci-success',
                                       'JOB_NAME': 'peachtalk-dev-ci'}, clear=True):
            with self.assertRaisesRegex(ValueError, 'Job is not allowed'):
                deploy.deploy()
        self.assertEqual((self.web / 'admin').resolve(), self.old)

    def test_deploy_from_other_job_rejected(self):
        with patch.dict('os.environ', {'ADMIN_DEPLOY_AUTHORIZATION': 'ec2-ci-success',
                                       'JOB_NAME': 'other-ci'}, clear=True):
            with self.assertRaisesRegex(ValueError, 'Job is not allowed'):
                deploy.deploy()
        self.assertEqual((self.web / 'admin').resolve(), self.old)

    def artifact(self):
        incoming = self.root / 'incoming'
        incoming.mkdir()
        with tarfile.open(incoming / 'admin-dist.tar.gz', 'w:gz') as tar:
            tar.add(self.dist, arcname='.')
        manifest = dict(self.manifest, producer_job='peachtalk-dev-ci', producer_build='42',
                        archive_sha256=deploy.sha256(incoming / 'admin-dist.tar.gz'))
        deploy.write_json(incoming / 'admin-manifest.json', manifest)
        return incoming, self.root / 'restored'

    def test_restores_exact_built_bytes(self):
        incoming, destination = self.artifact()
        deploy.restore_artifact(incoming, destination, self.sha, '42')
        self.assertEqual(deploy.inventory(destination), self.manifest['files'])

    def test_copy_build_directory_selects_exact_producer(self):
        incoming, destination = self.artifact()
        copied = self.root / 'copied'
        (copied / '42').mkdir(parents=True)
        incoming.rename(copied / '42/.ci-state')
        build = deploy.source_build(copied)
        self.assertEqual(build, '42')
        deploy.restore_artifact(copied / build / '.ci-state', destination, self.sha, build)
        self.assertEqual(deploy.inventory(destination), self.manifest['files'])

    def test_restored_artifact_publishes_with_nginx_readable_permissions(self):
        incoming, destination = self.artifact()
        previous_umask = os.umask(0o077)
        try:
            manifest = deploy.restore_artifact(incoming, destination, self.sha, '42')
            self.assertEqual(stat.S_IMODE(destination.stat().st_mode), 0o700)

            def check_permissions(*_):
                release = (self.web / 'admin').resolve()
                for path in [release, *release.rglob('*')]:
                    if path.name == 'deployment.json':
                        continue  # Internal deployment metadata is not a web asset.
                    expected = 0o755 if path.is_dir() else 0o644
                    self.assertEqual(stat.S_IMODE(path.stat().st_mode), expected, str(path))

            with patch.object(deploy, 'DIST', destination):
                result = deploy.publish(manifest, self.web, lambda: self.sha, check_permissions)
            self.assertEqual(result['result'], 'DEPLOY_PASSED')
        finally:
            os.umask(previous_umask)

    def test_copy_build_directory_rejects_ambiguous_or_invalid_source(self):
        for names in [[], ['42', '43'], ['null'], ['../invalid'], ['0']]:
            with self.subTest(names=names), tempfile.TemporaryDirectory() as folder:
                root = Path(folder) / 'incoming'
                root.mkdir()
                for name in names:
                    (root / name).mkdir()
                with self.assertRaises(ValueError):
                    deploy.source_build(root)

    def test_copy_build_directory_rejects_link(self):
        root = self.root / 'copied'
        root.mkdir()
        (root / '42').symlink_to(self.dist, target_is_directory=True)
        with self.assertRaises(ValueError):
            deploy.source_build(root)

    def test_wrong_commit_or_build_never_restored(self):
        incoming, destination = self.artifact()
        for sha, build in [('b' * 40, '42'), (self.sha, '43'), (self.sha, '')]:
            with self.subTest(sha=sha, build=build), self.assertRaises(ValueError):
                deploy.restore_artifact(incoming, destination, sha, build)
            self.assertFalse(destination.exists())

    def test_corrupt_archive_never_restored(self):
        incoming, destination = self.artifact()
        (incoming / 'admin-dist.tar.gz').write_bytes(b'corrupt')
        with self.assertRaisesRegex(ValueError, 'archive hash'):
            deploy.restore_artifact(incoming, destination, self.sha, '42')
        self.assertFalse(destination.exists())

    def test_unsafe_archive_members_never_restored(self):
        incoming, destination = self.artifact()
        for name, kind in [('../escape', tarfile.REGTYPE), ('/escape', tarfile.REGTYPE),
                           ('assets/link', tarfile.SYMTYPE), ('assets/hard', tarfile.LNKTYPE),
                           ('assets/device', tarfile.CHRTYPE), ('index.html', tarfile.REGTYPE)]:
            with self.subTest(name=name):
                with tarfile.open(incoming / 'admin-dist.tar.gz', 'w:gz') as tar:
                    tar.add(self.dist, arcname='.')
                    member = tarfile.TarInfo(name)
                    member.type = kind
                    member.linkname = '../escape' if kind in (tarfile.SYMTYPE, tarfile.LNKTYPE) else ''
                    tar.addfile(member, io.BytesIO())
                manifest = json.loads((incoming / 'admin-manifest.json').read_text())
                manifest['archive_sha256'] = deploy.sha256(incoming / 'admin-dist.tar.gz')
                deploy.write_json(incoming / 'admin-manifest.json', manifest)
                with self.assertRaises(ValueError):
                    deploy.restore_artifact(incoming, destination, self.sha, '42')
                self.assertFalse(destination.exists())
        self.assertFalse((self.root / 'escape').exists())

    def test_extracted_hash_mismatch_never_restored(self):
        incoming, destination = self.artifact()
        manifest = json.loads((incoming / 'admin-manifest.json').read_text())
        manifest['files']['index.html'] = '0' * 64
        deploy.write_json(incoming / 'admin-manifest.json', manifest)
        with self.assertRaisesRegex(ValueError, 'Extracted artifact hash'):
            deploy.restore_artifact(incoming, destination, self.sha, '42')
        self.assertFalse(destination.exists())


if __name__ == '__main__':
    unittest.main()
