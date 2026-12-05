#!/usr/bin/env python3
"""Run as ubuntu on the deployment host. Keep rendered configuration private."""
import argparse
import copy
import fcntl
import hashlib
import json
import os
from pathlib import Path
import subprocess
import tempfile
import time

import deploy_backend as backend
from service_images import validate

ROOT = Path('/srv/peachtalk/deploy/automatic')
NAMES = {'backend': 'peachtalk-prod-backend-1', 'ai': 'peachtalk-prod-ai-1',
         'ai-worker': 'peachtalk-prod-ai-worker-1', 'batch': 'peachtalk-batch-batch-1'}
PROTECTED = ['peachtalk-prod-db-1', 'peachtalk-prod-redis-1', 'peachtalk-jenkins-jenkins-1']


def save(path, data):
    path.write_text(json.dumps(data, indent=2) + '\n')
    path.chmod(0o600)


def compose_source(container):
    labels = container['Config']['Labels']
    command = ['sudo', '-n', 'docker', 'compose', '-p', labels['com.docker.compose.project']]
    env = labels.get('com.docker.compose.project.environment_file')
    if env:
        if ',' in env or not Path(env).is_absolute():
            raise ValueError('Ambiguous Compose environment file')
        command += ['--env-file', env]
    for path in labels['com.docker.compose.project.config_files'].split(','):
        if not Path(path).is_absolute():
            raise ValueError('Compose source must be absolute')
        command += ['-f', path]
    return json.loads(backend.run(*command, 'config', '--format', 'json'))


def isolated_config(source, services, images):
    """Freeze effective service settings, referencing existing networks externally."""
    result = {'services': {}, 'networks': {}, 'secrets': copy.deepcopy(source.get('secrets', {}))}
    for name in services:
        service = copy.deepcopy(source['services'][name])
        service['image'] = images[name]
        service.pop('depends_on', None)
        service.pop('profiles', None)
        service.pop('build', None)
        service['pull_policy'] = 'never'
        # Allow application shutdown hooks time to finish before Docker sends SIGKILL.
        service['stop_grace_period'] = '300s'
        if name == 'ai-worker':
            if service.get('container_name'):
                raise ValueError('Worker cannot have a fixed container name')
            service.setdefault('deploy', {})['replicas'] = 10
        result['services'][name] = service
        for network in service.get('networks', {}):
            result['networks'][network] = {'external': True, 'name': source['networks'][network]['name']}
    return escape_interpolation(result)


def escape_interpolation(value):
    # `compose config` returned already expanded values. Re-reading the snapshot
    # must not expand a literal dollar in a password, command, or setting again.
    if isinstance(value, str):
        return value.replace('$', '$$')
    if isinstance(value, list):
        return [escape_interpolation(item) for item in value]
    if isinstance(value, dict):
        return {key: escape_interpolation(item) for key, item in value.items()}
    return value


def compose(path, project, *args):
    return backend.run('sudo', '-n', 'docker', 'compose', '-p', project, '-f', str(path), *args)


def batch_running_jobs():
    sql = "SELECT count(*) FROM batch.batch_job_execution WHERE end_time IS NULL AND status IN ('STARTING','STARTED','STOPPING')"
    return int(backend.docker('exec', '-e', 'PGOPTIONS=-c default_transaction_read_only=on -c statement_timeout=10000',
                              backend.DB, 'psql', '-XAt', '-U', 'peachtalk_admin', '-d', 'peachtalk', '-c', sql).strip())


def memory_active_jobs():
    sql = "SELECT count(*) FROM ai.memory_jobs WHERE status IN ('registered','queued','running') OR (status='retry' AND next_retry_at<=now())"
    return int(backend.docker('exec', '-e', 'PGOPTIONS=-c default_transaction_read_only=on -c statement_timeout=10000',
                              backend.DB, 'psql', '-XAt', '-U', 'peachtalk_admin', '-d', 'peachtalk', '-c', sql).strip())


def wait_until(check, seconds=150):
    end = time.monotonic() + seconds
    while time.monotonic() < end:
        try:
            if check():
                return
        except (RuntimeError, ValueError, OSError):
            pass
        time.sleep(3)
    raise RuntimeError('Service verification timed out')


def ai_health():
    code = "import json,urllib.request; r=json.load(urllib.request.urlopen('http://127.0.0.1:8000/health/db',timeout=5)); assert r['status']=='ok' and r['ai_schema'] and r['pgvector']"
    backend.docker('exec', NAMES['ai'], 'python', '-c', code)
    return True


def workers_healthy(image):
    ids = backend.docker('ps', '-q', '--filter', 'label=com.docker.compose.project=peachtalk-prod',
                         '--filter', 'label=com.docker.compose.service=ai-worker').split()
    if len(ids) != 10:
        return False
    return all((c := backend.inspect(i))['Image'] == image and c['State']['Running']
               and c['RestartCount'] == 0 for i in ids)


def ai_revision():
    return backend.docker('exec', '-e', 'PGOPTIONS=-c default_transaction_read_only=on -c statement_timeout=10000',
                          backend.DB, 'psql', '-XAt', '-U', 'peachtalk_admin', '-d', 'peachtalk',
                          '-c', 'SELECT version_num FROM ai.alembic_version ORDER BY version_num').strip()


def latest_sha():
    value = backend.run('git', 'ls-remote', 'https://lab.ssafy.com/s15-final/S15P31C109.git',
                        'refs/heads/dev').split()[0]
    import re
    if not re.fullmatch('[0-9a-f]{40}', value):
        raise ValueError('Verified current dev SHA missing')
    return value


def deploy(manifest, mode):
    sha, number = manifest['source_sha'], manifest['producer_build']
    images = validate(manifest, sha if mode == 'deploy' else latest_sha(), number)
    for service, image in images.items():
        info = json.loads(backend.docker('image', 'inspect', image))[0]
        labels = info['Config'].get('Labels', {})
        if (info['Id'] != image or labels.get('org.opencontainers.image.revision') != sha
                or labels.get('io.peachtalk.producer-build') != number):
            raise ValueError('Local image identity/producer mismatch')
    original = {name: backend.inspect(container) for name, container in NAMES.items()}
    protected = {name: backend.inspect(name)['Id'] for name in PROTECTED}
    ai_source = compose_source(original['ai'])
    prod_source = copy.deepcopy(ai_source)
    api_source = compose_source(original['backend'])
    # API may have been deployed with a different override stack from AI.
    prod_source['services']['backend'] = api_source['services']['backend']
    prod_source.setdefault('secrets', {}).update(api_source.get('secrets', {}))
    batch_source = compose_source(original['batch'])
    if batch_source['services']['batch'].get('environment', {}).get('PUSH_CLIENT') != 'fcm':
        raise ValueError('Expected existing Batch FCM configuration')
    if not workers_healthy(original['ai-worker']['Image']):
        raise ValueError('Expected ten healthy existing workers')
    if not all(backend.healthy(url) for url in backend.HEALTH) or not ai_health():
        raise ValueError('Pre-deployment health failed')
    before = backend.history()
    ai_before = ai_revision()
    candidate = backend.docker('create', '--network', 'none', '--entrypoint', '/bin/true', images['backend']).strip()
    try:
        with tempfile.TemporaryDirectory() as tmp:
            jar = Path(tmp) / 'api.jar'
            backend.docker('cp', candidate + ':/app/app.jar', str(jar))
            migrations = backend.migrations(jar)
    finally:
        backend.docker('rm', candidate)
    pending = backend.check_history(migrations, before)
    evidence = dict(source_sha=sha, producer_build=number, images=images, pending_flyway=pending)
    if mode == 'check':
        return dict(evidence, result='CHECK_PASSED')
    ROOT.mkdir(mode=0o700, parents=True, exist_ok=True)
    release = Path(tempfile.mkdtemp(prefix=f'{sha[:12]}-', dir=ROOT))
    old_images = {name: value['Image'] for name, value in original.items()}
    new_images = dict(images, **{'ai-worker': images['ai']})
    for prefix, selected in [('previous', old_images), ('candidate', new_images)]:
        save(release / f'{prefix}-prod.json', isolated_config(prod_source, ['backend', 'ai', 'ai-worker'], selected))
        save(release / f'{prefix}-batch.json', isolated_config(batch_source, ['batch'], selected))
    save(release / 'manifest.json', evidence)
    for name in ['prod', 'batch']:
        compose(release / f'candidate-{name}.json', 'peachtalk-' + name, 'config', '--quiet')
    with (release / 'database.dump').open('xb') as out:
        backend.docker('exec', '-e', 'PGOPTIONS=-c default_transaction_read_only=on -c lock_timeout=5000',
                       backend.DB, 'pg_dump', '-U', 'peachtalk_admin', '-d', 'peachtalk', '-Fc', output=out)
    with (release / 'database.dump').open('rb') as inp:
        subprocess.run(['sudo', '-n', 'docker', 'exec', '-i', backend.DB, 'pg_restore', '-l'],
                       stdin=inp, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, check=True)
    with (release / 'database.dump').open('rb') as inp:
        digest = hashlib.file_digest(inp, 'sha256').hexdigest()
    (release / 'database.dump.sha256').write_text(digest + '  database.dump\n')
    save(release / 'history-before.json', {'flyway': before, 'alembic': ai_before})
    prod, batch = release / 'candidate-prod.json', release / 'candidate-batch.json'
    changed = False
    try:
        wait_until(lambda: batch_running_jobs() == 0, 180)
        if any(backend.inspect(NAMES[n])['Id'] != c['Id'] for n, c in original.items()):
            raise ValueError('Deployment input changed during preflight')
        for name, source in [('ai', ai_source), ('backend', api_source), ('batch', batch_source)]:
            if compose_source(original[name]) != source:
                raise ValueError('Compose settings changed during preflight')
        # Graceful stop, then verify that no interrupted Batch execution remains.
        changed = True
        backend.docker('stop', '--time', '300', NAMES['batch'])
        if batch_running_jobs():
            raise RuntimeError('Batch was not idle after graceful stop; inspect execution state')
        compose(prod, 'peachtalk-prod', 'stop', '-t', '300', 'backend', 'ai')
        wait_until(lambda: memory_active_jobs() == 0, 180)
        compose(prod, 'peachtalk-prod', 'stop', '-t', '300', 'ai-worker')
        if memory_active_jobs():
            raise RuntimeError('Memory work became active while stopping workers')
        compose(prod, 'peachtalk-prod', 'run', '--rm', '--no-deps', '-T', 'ai', 'python', '-m', 'alembic', 'upgrade', 'head')
        compose(prod, 'peachtalk-prod', 'up', '-d', '--no-deps', '--no-build', '--pull', 'never', 'ai')
        wait_until(ai_health)
        compose(prod, 'peachtalk-prod', 'up', '-d', '--no-deps', '--no-build', '--pull', 'never', 'backend')
        wait_until(lambda: all(backend.healthy(url) for url in backend.HEALTH))
        backend.check_history(migrations, backend.history(), complete=True)
        compose(prod, 'peachtalk-prod', 'up', '-d', '--no-deps', '--no-build', '--pull', 'never', '--scale', 'ai-worker=10', 'ai-worker')
        wait_until(lambda: workers_healthy(images['ai']))
        compose(batch, 'peachtalk-batch', 'up', '-d', '--no-deps', '--no-build', '--pull', 'never', 'batch')
        def batch_ready():
            c = backend.inspect(NAMES['batch'])
            logs = backend.docker('logs', '--since', c['State']['StartedAt'], NAMES['batch'])
            return c['State']['Running'] and c['RestartCount'] == 0 and 'Started ' in logs
        wait_until(batch_ready)
        for name, image in new_images.items():
            if backend.inspect(NAMES[name])['Image'] != image:
                raise ValueError('Running image mismatch')
        if protected != {name: backend.inspect(name)['Id'] for name in PROTECTED}:
            raise ValueError('Protected infrastructure changed')
        evidence.update(result='DEPLOY_PASSED', release=str(release), workers=10)
        save(release / 'result.json', evidence)
        return evidence
    except Exception:
        # DB is never restored automatically. Schema changes make blind image rollback unsafe.
        evidence.update(result='DEPLOY_FAILED', release=str(release), services_changed=changed)
        try:
            schema_unchanged = changed and backend.history() == before and ai_revision() == ai_before
        except Exception:
            schema_unchanged = False
        if schema_unchanged:
            try:
                compose(release / 'previous-prod.json', 'peachtalk-prod', 'up', '-d', '--no-deps', '--no-build',
                        '--pull', 'never', '--scale', 'ai-worker=10', 'ai', 'backend', 'ai-worker')
                wait_until(lambda: all(backend.healthy(url) for url in backend.HEALTH) and ai_health())
                compose(release / 'previous-batch.json', 'peachtalk-batch', 'up', '-d', '--no-deps', '--no-build', '--pull', 'never', 'batch')
                evidence['rollback'] = 'PREVIOUS_IMAGES_RESTORED'
            except Exception:
                evidence['rollback'] = 'FAILED_MANUAL_RECOVERY_REQUIRED'
        elif changed:
            evidence['rollback'] = 'SCHEMA_CHANGED_MANUAL_RECOVERY_REQUIRED'
        save(release / 'result.json', evidence)
        raise RuntimeError(f'Service deployment failed; inspect private release {release}; no automatic DB restore') from None


if __name__ == '__main__':
    import sys

    if sys.argv[1:2] == ['isolated-switch']:
        from deploy_candidate import deploy_candidate

        isolated = argparse.ArgumentParser(description='Verify API/AI cutover with an isolated Compose stack')
        isolated.add_argument('compose_file', type=Path)
        isolated.add_argument('project')
        isolated.add_argument('include', type=Path)
        isolated.add_argument('ai_health')
        isolated.add_argument('api_health')
        isolated.add_argument('public_health')
        isolated.add_argument('nginx', nargs='+')
        elapsed = deploy_candidate(**vars(isolated.parse_args(sys.argv[2:])))
        print(json.dumps({'result': 'SWITCH_PASSED', 'elapsed_seconds': elapsed}))
        sys.exit(0)

    parser = argparse.ArgumentParser()
    parser.add_argument('manifest')
    parser.add_argument('--mode', choices=['check', 'deploy'], default='check')
    args = parser.parse_args()
    os.umask(0o077)
    # Share the existing backend deployment lock; do not create a competing lock.
    with open('/var/tmp/peachtalk-backend-deploy.lock', 'a') as lock:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        try:
            print(json.dumps(deploy(json.loads(Path(args.manifest).read_text()), args.mode)))
        except Exception as error:
            print(json.dumps({'result': 'FAILED', 'error': str(error)}))
            raise SystemExit(1)
