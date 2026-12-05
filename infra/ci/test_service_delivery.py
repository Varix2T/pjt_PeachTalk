import copy
from contextlib import ExitStack
import json
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).parent))
from service_images import validate
from release_record import record
if sys.platform == 'win32':
    import types
    sys.modules.setdefault('fcntl', types.SimpleNamespace())
import deploy_services as deploy


class DeliveryChecks(unittest.TestCase):
    def setUp(self):
        self.sha = 'a' * 40
        self.manifest = dict(source_sha=self.sha, producer_job='peachtalk-dev-ci', producer_build='140',
                             images={n: 'sha256:' + 'b' * 64 for n in ['backend', 'ai', 'batch']})

    def test_manifest_rejects_wrong_revision_producer_and_mutable_tags(self):
        validate(self.manifest, self.sha, '140')
        for field, value in [('source_sha', 'c' * 40), ('producer_job', 'other'), ('producer_build', '139'),
                             ('images', {'backend': 'latest'})]:
            with self.subTest(field=field), self.assertRaises(ValueError):
                validate(dict(self.manifest, **{field: value}), self.sha, '140')

    def test_freeze_preserves_settings_and_externalizes_networks(self):
        source = dict(services={'ai-worker': dict(image='old', environment={'SETTING': 'preserved'},
            volumes=[{'source': '/secure/ai.env', 'target': '/app/.env', 'read_only': True}],
            networks={'data': None}, depends_on={'db': {}}, deploy={'replicas': 10},
            command=['python', '-m', 'app.memory.jobs'])}, networks={'data': {'name': 'prod_data', 'internal': True}})
        original = copy.deepcopy(source)
        result = deploy.isolated_config(source, ['ai-worker'], {'ai-worker': 'new'})
        self.assertEqual(source, original)
        worker = result['services']['ai-worker']
        self.assertEqual(worker['environment'], source['services']['ai-worker']['environment'])
        self.assertEqual(worker['volumes'], source['services']['ai-worker']['volumes'])
        self.assertEqual(worker['deploy']['replicas'], 10)
        self.assertNotIn('depends_on', worker)
        self.assertEqual(result['networks']['data'], {'external': True, 'name': 'prod_data'})

    def test_worker_fixed_name_rejected(self):
        with self.assertRaises(ValueError):
            deploy.isolated_config({'services': {'ai-worker': {'container_name': 'worker'}}}, ['ai-worker'], {'ai-worker': 'x'})

    def test_compose_snapshot_does_not_reinterpret_literal_dollar(self):
        self.assertEqual(deploy.escape_interpolation({'environment': {'VALUE': 'literal${NOT_ENV}'}}),
                         {'environment': {'VALUE': 'literal$${NOT_ENV}'}})

    def test_invalid_manifest_stops_before_inspecting_or_mutating_docker(self):
        with patch.object(deploy, 'latest_sha', return_value='c' * 40), patch.object(deploy.backend, 'docker') as docker:
            with self.assertRaises(ValueError):
                deploy.deploy(self.manifest, 'check')
            docker.assert_not_called()

    def exercise_deployment(self, failure=False, schema_changed=False, advanced=False):
        """Simulate the entire mutation sequence without touching Docker/DB."""
        with tempfile.TemporaryDirectory() as folder, ExitStack() as mocks:
            root = Path(folder)
            services = {name: {'image': 'old-' + name, 'networks': {'application': None},
                              'environment': {'PUSH_CLIENT': 'fcm'}} for name in deploy.NAMES}
            source = {'services': services, 'networks': {'application': {'name': 'prod_application'}}}
            running = {name: {'Image': 'old-' + name, 'Id': name, 'Config': {'Labels': {}},
                             'State': {'Running': True, 'StartedAt': 'now'}, 'RestartCount': 0}
                       for name in list(deploy.NAMES.values()) + deploy.PROTECTED}
            for service, name in deploy.NAMES.items():
                running[name]['Image'] = 'old-' + service
            calls = []
            def compose(path, project, *args):
                calls.append((path.name, args))
                if failure and path.name == 'candidate-prod.json' and args[0] == 'up':
                    raise RuntimeError('injected startup failure')
                if args[0] == 'up':
                    config = json.loads(path.read_text())
                    for service in args:
                        if service in config['services']:
                            running[deploy.NAMES[service]]['Image'] = config['services'][service]['image']
                return ''
            def docker(*args, **kwargs):
                if args[:2] == ('image', 'inspect'):
                    return json.dumps([{'Id': args[2], 'Config': {'Labels': {
                        'org.opencontainers.image.revision': self.sha, 'io.peachtalk.producer-build': '140'}}}])
                if args[0] == 'create': return 'disposable-candidate'
                if args[0] == 'logs': return 'Started BatchApplication'
                return ''
            for name, value in [('ROOT', root), ('compose_source', lambda _: copy.deepcopy(source)),
                                ('compose', compose), ('latest_sha', lambda: 'c'*40 if advanced and calls else self.sha),
                                ('workers_healthy', lambda _: True), ('ai_health', lambda: True),
                                ('batch_running_jobs', lambda: 0), ('memory_active_jobs', lambda: 0),
                                ('wait_until', lambda check, seconds=150: self.assertTrue(check())),
                                ('ai_revision', lambda: 'head')]:
                mocks.enter_context(patch.object(deploy, name, value))
            mocks.enter_context(patch.object(deploy.backend, 'inspect', side_effect=lambda name: copy.deepcopy(running[name])))
            mocks.enter_context(patch.object(deploy.backend, 'docker', side_effect=docker))
            mocks.enter_context(patch.object(deploy.backend, 'healthy', return_value=True))
            history = [[{'version': '1'}], [{'version': '2'}] if schema_changed else [{'version': '1'}]]
            mocks.enter_context(patch.object(deploy.backend, 'history', side_effect=history))
            mocks.enter_context(patch.object(deploy.backend, 'migrations', return_value=[]))
            mocks.enter_context(patch.object(deploy.backend, 'check_history', return_value=[]))
            mocks.enter_context(patch.object(deploy.subprocess, 'run'))
            if failure:
                with self.assertRaises(RuntimeError): deploy.deploy(self.manifest, 'deploy')
            else:
                self.assertEqual(deploy.deploy(self.manifest, 'deploy')['result'], 'DEPLOY_PASSED')
            results = list(root.glob('*/result.json'))
            return json.loads(results[0].read_text()), calls

    def test_full_sequence_preserves_worker_count_and_finishes_with_batch(self):
        result, calls = self.exercise_deployment()
        self.assertEqual(result['workers'], 10)
        ups = [c for c in calls if c[1][0] == 'up']
        self.assertEqual(ups[-1][0], 'candidate-batch.json')
        self.assertTrue(any('ai-worker=10' in args for _, args in ups))

    def test_startup_failure_rolls_back_images_only_with_unchanged_schema(self):
        result, _ = self.exercise_deployment(failure=True)
        self.assertEqual(result['rollback'], 'PREVIOUS_IMAGES_RESTORED')
        result, calls = self.exercise_deployment(failure=True, schema_changed=True)
        self.assertEqual(result['rollback'], 'SCHEMA_CHANGED_MANUAL_RECOVERY_REQUIRED')
        self.assertFalse(any(name.startswith('previous') for name, _ in calls))

    def test_advanced_dev_does_not_interrupt_admitted_release(self):
        result, calls = self.exercise_deployment(advanced=True)
        self.assertEqual(result['result'], 'DEPLOY_PASSED')
        self.assertTrue(any(args[0] == 'up' for _, args in calls))

    def test_manual_apk_record_requires_both_deployments_at_same_revision(self):
        service = dict(self.manifest, result='DEPLOY_PASSED', release='/private/services')
        admin = dict(result='DEPLOY_PASSED', source_sha=self.sha, release='/www/admin-release')
        self.assertEqual(record(service, admin, self.sha, '140', '30')['source_sha'], self.sha)
        for bad in [dict(admin, result='DEPLOY_FAILED'), dict(admin, source_sha='c'*40)]:
            with self.assertRaises(ValueError): record(service, bad, self.sha, '140', '30')
        with self.assertRaises(ValueError): record(service, admin, self.sha, '139', '30')


if __name__ == '__main__':
    unittest.main()
