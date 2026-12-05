"""Pinned API/AI slots; persistent data services are never recreated.

Configuration comes from a root-owned gate installation, never the SSH packet.
Rendered Compose and DB backups stay private on the deployment host.
"""
import copy
import hashlib
import json
import os
from pathlib import Path
import re
import signal
import subprocess
import tempfile
import time

import deploy_backend as b
import deploy_services as common
from service_images import validate
from switch_api_upstream import switch, replace_include


def atomic_json(path, value):
    path = Path(path)
    with tempfile.NamedTemporaryFile(dir=path.parent, delete=False) as out:
        temporary = Path(out.name)
        out.write((json.dumps(value, indent=2) + '\n').encode())
        out.flush()
        os.fsync(out.fileno())
    os.replace(temporary, path)


def service_from(container):
    source = common.compose_source(container)
    name = container['Config']['Labels']['com.docker.compose.service']
    return source, name


def snapshot(container, name, image):
    source, old = service_from(container)
    # Normalize names after the first blue/green transition.
    source['services'][name] = source['services'][old]
    return common.isolated_config(source, [name], {name: image})


def pair_config(api, ai, images, slot, port):
    api_name, ai_name = 'api-' + slot, 'ai-' + slot
    result = snapshot(api, api_name, images['backend'])
    other = snapshot(ai, ai_name, images['ai'])
    result['services'].update(other['services'])
    result['networks'].update(other['networks'])
    for key, value in other['secrets'].items():
        if key in result['secrets'] and result['secrets'][key] != value:
            raise ValueError('Conflicting secret definitions')
        result['secrets'][key] = value
    for name, service in result['services'].items():
        service.pop('container_name', None)
        service.pop('ports', None)
        service.pop('hostname', None)
        for network in service.get('networks', {}).values():
            if isinstance(network, dict):
                network.pop('aliases', None)
    result['services'][api_name]['ports'] = [f'127.0.0.1:{port}:8080']
    result['services'][api_name].setdefault('environment', {})['AI_BASE_URL'] = f'http://{ai_name}:8000'
    result['services'][api_name]['environment']['SERVER_SHUTDOWN'] = 'graceful'
    result['services'][api_name]['environment']['SPRING_LIFECYCLE_TIMEOUT_PER_SHUTDOWN_PHASE'] = '90s'
    result['services'][api_name]['environment']['SPRING_TASK_EXECUTION_SHUTDOWN_AWAIT_TERMINATION'] = 'true'
    result['services'][api_name]['environment']['SPRING_TASK_EXECUTION_SHUTDOWN_AWAIT_TERMINATION_PERIOD'] = '180s'
    # HTTP slots must not both execute payment schedules. A single non-routed
    # maintenance instance retains the original scheduling configuration.
    result['services'][api_name]['environment']['RENEWAL_ENABLED'] = 'false'
    result['services'][api_name]['environment']['FIRST_PAYMENT_RECOVERY_ENABLED'] = 'false'
    result['services'][ai_name].setdefault('environment', {})['MEMORY_WORKER_ENABLED'] = 'false'
    return result


def running_jobs():
    sql = "SELECT count(*) FROM ai.memory_jobs WHERE status='running'"
    return int(b.docker('exec', '-e', 'PGOPTIONS=-c default_transaction_read_only=on -c statement_timeout=5000',
                        b.DB, 'psql', '-XAt', '-v', 'ON_ERROR_STOP=1', '-U', 'peachtalk_admin', '-d', 'peachtalk', '-c', sql))


def stop_workers(ids, timeout=300):
    """Never SIGKILL an in-flight job. Bootstrap legacy workers only while idle.

    Legacy claim_next commits the RUNNING state before executing a job. Freeze
    consumers and recheck that state to close the idle-check/next-claim race.
    Uncommitted claims roll back on exit. If busy, unfreeze without terminating.
    """
    configs = [b.inspect(i) for i in ids]
    managed = all('graceful_memory_worker.py' in ' '.join(c['Config'].get('Cmd') or []) for c in configs)
    deadline = time.monotonic() + timeout
    if not managed:
        while True:
            paused = []
            try:
                for ident in ids:
                    b.docker('pause', ident)
                    paused.append(ident)
                idle = running_jobs() == 0
                if idle:
                    # Legacy Python PID 1 ignores default TERM. SIGINT invokes
                    # asyncio/Python shutdown. Only use this after freezing all
                    # consumers and proving there is no committed RUNNING job.
                    for ident in ids:
                        b.docker('update', '--restart', 'no', ident)
                        frozen = b.inspect(ident)
                        pid = frozen['State']['Pid']
                        if not frozen['State']['Paused'] or not isinstance(pid, int) or pid <= 1:
                            raise RuntimeError('Worker pause/PID changed during idle handoff')
                        # Docker rejects kill() on a paused container. Queue the
                        # normal Python interrupt against its verified host PID.
                        os.kill(pid, signal.SIGINT)
            finally:
                for ident in paused:
                    b.docker('unpause', ident)
            if idle:
                break
            if time.monotonic() >= deadline:
                raise RuntimeError('Legacy workers remain busy; no worker was terminated')
            time.sleep(2)
    else:
        for ident in ids:
            b.docker('update', '--restart', 'no', ident)
            b.docker('kill', '--signal', 'TERM', ident)
    # Poll instead of docker stop(timeout), which escalates to SIGKILL.
    common.wait_until(lambda: all(not b.inspect(i)['State']['Running'] for i in ids), timeout)
    allowed = (0,) if managed else (0, 130)
    if any(b.inspect(i)['State']['ExitCode'] not in allowed for i in ids):
        raise RuntimeError('Worker did not exit cleanly')
    return 'GRACEFUL' if managed else 'LEGACY_IDLE_HANDOFF'


def ai_healthy(name):
    b.docker('exec', name, 'python', '-c',
        "import json,urllib.request; r=json.load(urllib.request.urlopen('http://127.0.0.1:8000/health/db',timeout=5)); assert r['status']=='ok' and r['ai_schema'] and r['pgvector']")
    return True


def migration_heads(image):
    code = "from alembic.config import Config; from alembic.script import ScriptDirectory; import json; print(json.dumps(sorted(ScriptDirectory.from_config(Config('alembic.ini')).get_heads())))"
    return json.loads(b.docker('run', '--rm', '--network', 'none', '--entrypoint', 'python', image, '-c', code))


def image_migrations(image):
    candidate = b.docker('create', '--network', 'none', '--entrypoint', '/bin/true', image).strip()
    try:
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / 'app.jar'
            b.docker('cp', candidate + ':/app/app.jar', str(path))
            return b.migrations(path)
    finally:
        b.docker('rm', candidate)


def require_compatibility(root, manifest, before, ai_before, pending, target_heads, auto_context=None, bootstrap_sha=None):
    if auto_context is None and not pending and target_heads == sorted(ai_before.splitlines()):
        return 'UNCHANGED_SCHEMA'
    # A successful empty test DB is insufficient: approval binds the exact
    # starting histories and candidate images tested with both application versions.
    path = root / 'approvals' / (manifest['source_sha'] + '.json')
    refresh = not path.is_file()
    if path.is_file() and auto_context is not None:
        from migration_compatibility import POLICY
        saved = json.loads(path.read_text())
        if saved.get('policy'):
            evidence = Path(saved.get('evidence', ''))
            if not evidence.is_file() or hashlib.sha256(evidence.read_bytes()).hexdigest() != saved.get('evidence_sha256'):
                raise ValueError('Compatibility evidence missing or changed')
            refresh = any(saved.get(k) != v for k,v in {
                'policy': POLICY, 'images': manifest['images'], 'old_images': auto_context['old_images'],
                'flyway_before': before, 'alembic_before': ai_before, 'target_alembic': target_heads}.items())
    if refresh and auto_context is not None:
        from migration_compatibility import rehearse
        fixture_root = root / 'compatibility'
        fixture_root.mkdir(mode=0o700, exist_ok=True)
        proof = rehearse(fixture_root, manifest, before, ai_before, pending, target_heads, **auto_context)
        # Rehearsal must not approve a different release or a failed probe.
        if (proof.get('result') != 'PASSED' or proof.get('images') != manifest['images']
                or proof.get('old_images') != auto_context['old_images']
                or not proof.get('old_and_new_requests_passed') or not proof.get('rollback_passed')
                or proof.get('candidate_visibility_preserved') is not True
                or proof.get('candidate_batch_visibility_preserved') is not True):
            raise ValueError('Compatibility rehearsal did not produce valid evidence')
        if b.history() != before or common.ai_revision() != ai_before:
            raise ValueError('Production migration history changed during rehearsal')
        path.parent.mkdir(mode=0o700, exist_ok=True)
        atomic_json(path, proof)
    if not path.is_file():
        raise ValueError('MIGRATION_COMPATIBILITY_REQUIRED: review old/new compatibility before changing the live schema')
    proof = json.loads(path.read_text())
    expected = {'images': manifest['images'], 'flyway_before': before, 'alembic_before': ai_before,
                'target_alembic': target_heads, 'old_and_new_requests_passed': True, 'rollback_passed': True}
    if any(proof.get(k) != v for k, v in expected.items()) or not proof.get('evidence'):
        raise ValueError('Migration compatibility approval does not match this release')
    if proof.get('policy'):
        if auto_context is None or proof.get('old_images') != auto_context['old_images']:
            raise ValueError('Compatibility evidence refers to a different running release')
        evidence = Path(proof['evidence'])
        if not evidence.is_file() or hashlib.sha256(evidence.read_bytes()).hexdigest() != proof.get('evidence_sha256'):
            raise ValueError('Compatibility evidence missing or changed')
    if auto_context is not None:
        if proof.get('candidate_visibility_preserved') is not True or proof.get('candidate_batch_visibility_preserved') is not True:
            raise ValueError('Candidate must preserve character visibility in API and Batch')
        if proof.get('rollback_capability_preserved') is not True:
            if manifest['source_sha'] != bootstrap_sha:
                raise ValueError('ROLLBACK_CAPABILITY_REQUIRED: first visibility release needs explicit fail-closed bootstrap policy')
            return 'APPROVED_VISIBILITY_BOOTSTRAP_FAIL_CLOSED'
    return 'APPROVED_EXPAND_MIGRATION'


def fail_closed(include, config, containers):
    """Never reconnect a legacy API/Batch after first visibility cutover fails."""
    errors=[]
    try:
        replace_include(include, b'server 127.0.0.1:1 down;\n')
        b.run(*config['nginx'], '-t')
        b.run(*config['nginx'], '-s', 'reload')
    except Exception as error:
        errors.append(type(error).__name__)
    # Stop both generations even if nginx reload failed: no hidden-data exposure.
    for container in dict.fromkeys(c for c in containers if c):
        try: b.docker('stop','--time','120',container)
        except Exception as error: errors.append(type(error).__name__)
    if errors: raise RuntimeError('Fail-closed recovery needs operator inspection: '+','.join(errors))


def deploy(manifest, mode, config):
    if mode not in ('check', 'deploy'):
        raise ValueError('Invalid deployment mode')
    started = time.monotonic()
    root = Path(config['root'])
    b.DB = config['db']
    names = dict(config['names'])
    state_path = root / 'active.json'
    state = json.loads(state_path.read_text()) if state_path.exists() else None
    if (root / 'pending.json').exists():
        raise ValueError('Incomplete prior deployment: inspect pending.json before a new deployment')
    if state:
        names.update(backend=state['backend'], ai=state['ai'])
    original = {key: b.inspect(value) for key, value in names.items()}
    old_maintenance = b.inspect(state['maintenance']) if state and state.get('maintenance') else None
    protected = {name: b.inspect(name)['Id'] for name in config['protected']}
    images = validate(manifest, manifest['source_sha'], manifest['producer_build'])
    for image in images.values():
        info = json.loads(b.docker('image', 'inspect', image))[0]
        labels = info['Config'].get('Labels') or {}
        if (info['Id'] != image or labels.get('org.opencontainers.image.revision') != manifest['source_sha']
                or labels.get('io.peachtalk.producer-build') != str(manifest['producer_build'])):
            raise ValueError('Image identity/source/producer mismatch')
    current_port = state['port'] if state else config['initial_port']
    local_health = f'http://127.0.0.1:{current_port}/api/health'
    if not b.healthy(local_health) or not b.healthy(config['public_health']) or not ai_healthy(names['ai']):
        raise ValueError('Current service health failed')
    before, ai_before = b.history(), common.ai_revision()
    migrations = image_migrations(images['backend'])
    pending = b.check_history(migrations, before)
    heads = migration_heads(images['ai'])
    auto_context = None
    if config.get('automatic_nullable_migrations') is True:
        auto_context = dict(old_images={key: original[key]['Image'] for key in ('backend', 'ai', 'batch')},
                            db_image=b.inspect(b.DB)['Image'],
                            redis_image=b.inspect(config['compatibility_redis'])['Image'])
    compatibility = require_compatibility(root, manifest, before, ai_before, pending, heads, auto_context,
                                          config.get('visibility_bootstrap_source_sha'))
    slot = 'green' if state and state['slot'] == 'blue' else 'blue'
    port = config['ports'][slot]
    project = config['project_prefix'] + '-' + slot
    api_service, ai_service = 'api-' + slot, 'ai-' + slot
    pair = pair_config(original['backend'], original['ai'], images, slot, port)
    worker_project = original['ai-worker']['Config']['Labels']['com.docker.compose.project']
    worker_ids = b.docker('ps', '-q', '--filter', f'label=com.docker.compose.project={worker_project}',
                         '--filter', 'label=com.docker.compose.service=ai-worker').split()
    if len(worker_ids) != config['workers']:
        raise ValueError('Unexpected running worker count')
    evidence = dict(source_sha=manifest['source_sha'], producer_build=manifest['producer_build'],
                    images=images, pending_flyway=pending, schema_compatibility=compatibility,
                    deployment_protocol='api-ai-slots-v2')
    if mode == 'check':
        return dict(evidence, result='CHECK_PASSED', next_slot=slot)
    if not root.is_dir() or not Path(config['upstream']).is_file():
        raise ValueError('Approved slot layout/Nginx upstream is not installed')
    include = Path(config['upstream'])
    old_upstream = include.read_bytes()
    if old_upstream.decode().strip() != f'server 127.0.0.1:{current_port};':
        raise ValueError('Nginx upstream disagrees with recorded active release')
    # A retired slot may be reclaimed only once old nginx workers have drained.
    common.wait_until(lambda: 'worker process is shutting down' not in b.run('ps', '-eo', 'args'), 120)
    release = Path(tempfile.mkdtemp(prefix=manifest['source_sha'][:12] + '-', dir=root))
    pair_file = release / 'pair.json'
    common.save(pair_file, pair)
    worker = snapshot(original['ai-worker'], 'ai-worker', images['ai'])
    ws = worker['services']['ai-worker']
    ws['deploy']['replicas'] = config['workers']
    ws['command'] = ['python', '/opt/peachtalk/graceful_memory_worker.py']
    ws.setdefault('volumes', []).append({'type': 'bind', 'source': str(Path(__file__).with_name('graceful_memory_worker.py')),
                                       'target': '/opt/peachtalk/graceful_memory_worker.py', 'read_only': True,
                                       'bind': {'create_host_path': False}})
    worker_file = release / 'worker.json'
    common.save(worker_file, worker)
    batch_project = original['batch']['Config']['Labels']['com.docker.compose.project']
    batch = snapshot(original['batch'], 'batch', images['batch'])
    batch['services']['batch'].setdefault('environment', {})['AI_BASE_URL'] = f'http://{ai_service}:8000'
    batch_file = release / 'batch.json'
    common.save(batch_file, batch)
    maintenance = snapshot(old_maintenance or original['backend'], 'api-maintenance', images['backend'])
    ms = maintenance['services']['api-maintenance']
    ms.pop('container_name', None)
    ms.pop('ports', None)
    ms.setdefault('environment', {})['AI_BASE_URL'] = f'http://{ai_service}:8000'
    for net in ms.get('networks', {}).values():
        if isinstance(net, dict):
            net.pop('aliases', None)
    maintenance_file = release / 'maintenance.json'
    maintenance_project = config['project_prefix'] + '-maintenance'
    common.save(maintenance_file, maintenance)
    for file, proj in [(pair_file, project), (worker_file, worker_project), (batch_file, batch_project),
                       (maintenance_file, maintenance_project)]:
        common.compose(file, proj, 'config', '--quiet')
    # Snapshots make image rollback independent of a newer git checkout.
    previous_worker, previous_batch = release / 'previous-worker.json', release / 'previous-batch.json'
    previous_worker_config = snapshot(original['ai-worker'], 'ai-worker', original['ai-worker']['Image'])
    previous_worker_config['services']['ai-worker']['deploy']['replicas'] = config['workers']
    common.save(previous_worker, previous_worker_config)
    common.save(previous_batch, snapshot(original['batch'], 'batch', original['batch']['Image']))
    previous_maintenance = release / 'previous-maintenance.json'
    if old_maintenance:
        common.save(previous_maintenance, snapshot(old_maintenance, 'api-maintenance', old_maintenance['Image']))
    common.save(release / 'manifest.json', evidence)
    with (release / 'database.dump').open('xb') as output:
        b.docker('exec', '-e', 'PGOPTIONS=-c default_transaction_read_only=on -c lock_timeout=5000', b.DB,
                 'pg_dump', '-U', 'peachtalk_admin', '-d', 'peachtalk', '-Fc', output=output)
    with (release / 'database.dump').open('rb') as input_file:
        subprocess.run(['sudo', '-n', 'docker', 'exec', '-i', b.DB, 'pg_restore', '-l'], stdin=input_file,
                       stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, check=True)
    with (release / 'database.dump').open('rb') as input_file:
        (release / 'database.dump.sha256').write_text(hashlib.file_digest(input_file, 'sha256').hexdigest() + '\n')
    atomic_json(root / 'pending.json', dict(evidence, release=str(release), previous=state,
                                           previous_upstream=old_upstream.decode()))
    consumers_changed = False
    switched = False
    maintenance_changed = False
    exposure_possible = False
    candidate_api = None
    maintenance_id = None
    try:
        if any(b.inspect(names[n])['Id'] != c['Id'] for n, c in original.items()):
            raise ValueError('Running release changed after preflight')
        # Keep API/AI serving. Only background consumers drain before migration.
        common.wait_until(lambda: common.batch_running_jobs() == 0, 180)
        consumers_changed = True
        b.docker('stop', '--time', '-1', names['batch'])
        if common.batch_running_jobs():
            raise ValueError('Batch did not finish its current execution')
        evidence['worker_shutdown'] = stop_workers(worker_ids)
        if heads != sorted(ai_before.splitlines()):
            common.compose(pair_file, project, 'run', '--rm', '--no-deps', '-T', ai_service,
                           'python', '-m', 'alembic', 'upgrade', 'head')
        common.compose(pair_file, project, 'up', '-d', '--no-deps', '--no-build', '--pull', 'never', ai_service)
        candidate_ai = common.compose(pair_file, project, 'ps', '-q', ai_service).strip()
        common.wait_until(lambda: ai_healthy(candidate_ai))
        common.compose(pair_file, project, 'up', '-d', '--no-deps', '--no-build', '--pull', 'never', api_service)
        candidate_api = common.compose(pair_file, project, 'ps', '-q', api_service).strip()
        candidate_health = f'http://127.0.0.1:{port}/api/health'
        common.wait_until(lambda: b.healthy(candidate_health))
        b.check_history(migrations, b.history(), complete=True)
        if sorted(common.ai_revision().splitlines()) != heads:
            raise ValueError('Alembic revision mismatch')
        if not b.healthy(local_health) or not ai_healthy(names['ai']):
            raise ValueError('Previous version incompatible after migration; refuse cutover')
        # Persist the boundary before reload: even a crash or failed public-health
        # check must never silently reconnect a version without visibility support.
        exposure_possible = True
        if compatibility == 'APPROVED_VISIBILITY_BOOTSTRAP_FAIL_CLOSED':
            atomic_json(root/'visibility-cutover.json',dict(source_sha=manifest['source_sha'],
                        images=images,release=str(release),legacy_rollback_allowed=False))
        switch(include, candidate_health, config['public_health'], config['nginx'],
               rollback_allowed=compatibility != 'APPROVED_VISIBILITY_BOOTSTRAP_FAIL_CLOSED')
        switched = True
        common.wait_until(lambda: 'worker process is shutting down' not in b.run('ps', '-eo', 'args'), 120)
        # Retire the old HTTP process before enabling its singleton schedules.
        # Keep containers/configuration for rollback; do not remove data volumes.
        b.docker('stop', '--time', '-1', names['backend'])
        if old_maintenance:
            b.docker('stop', '--time', '-1', old_maintenance['Id'])
        maintenance_changed = True
        common.compose(maintenance_file, maintenance_project, 'up', '-d', '--no-deps', '--no-build', '--pull', 'never', 'api-maintenance')
        maintenance_id = common.compose(maintenance_file, maintenance_project, 'ps', '-q', 'api-maintenance').strip()
        def maintenance_ready():
            c = b.inspect(maintenance_id)
            return c['State']['Running'] and c['RestartCount'] == 0 and 'Started ' in b.docker('logs', '--since', c['State']['StartedAt'], c['Id'])
        common.wait_until(maintenance_ready)
        common.compose(worker_file, worker_project, 'up', '-d', '--no-deps', '--no-build', '--pull', 'never',
                       '--scale', f'ai-worker={config["workers"]}', 'ai-worker')
        def workers_ready():
            ids = common.compose(worker_file, worker_project, 'ps', '-q', 'ai-worker').split()
            return len(ids) == config['workers'] and all((c := b.inspect(i))['State']['Running']
                and c['Image'] == images['ai'] and c['RestartCount'] == 0 for i in ids)
        common.wait_until(workers_ready)
        common.compose(batch_file, batch_project, 'up', '-d', '--no-deps', '--no-build', '--pull', 'never', 'batch')
        def batch_ready():
            c = b.inspect(names['batch'])
            return c['State']['Running'] and c['RestartCount'] == 0 and 'Started ' in b.docker('logs', '--since', c['State']['StartedAt'], c['Id'])
        common.wait_until(batch_ready)
        b.docker('stop', '--time', '-1', names['ai'])
        if protected != {name: b.inspect(name)['Id'] for name in protected}:
            raise ValueError('Protected infrastructure changed')
        if not b.healthy(config['public_health']):
            raise ValueError('Final public health failed')
        active = dict(slot=slot, port=port, backend=candidate_api, ai=candidate_ai, maintenance=maintenance_id, release=str(release),
                      source_sha=manifest['source_sha'], producer_build=manifest['producer_build'])
        evidence.update(result='DEPLOY_PASSED', slot=slot, release=str(release),
                        elapsed_seconds=round(time.monotonic() - started, 3), old_pair_retained='STOPPED_FOR_ROLLBACK')
        common.save(release / 'result.json', evidence)
        atomic_json(state_path, active)
        (root / 'pending.json').unlink()
        return evidence
    except BaseException as error:
        evidence.update(result='DEPLOY_FAILED', release=str(release), error_type=type(error).__name__,
                        error=str(error))
        if compatibility == 'APPROVED_VISIBILITY_BOOTSTRAP_FAIL_CLOSED' and exposure_possible:
            try:
                fail_closed(include,config,[names['backend'],candidate_api,names['batch'],
                                           old_maintenance['Id'] if old_maintenance else None,maintenance_id])
                evidence['rollback']='LEGACY_ROLLBACK_BLOCKED_SERVICE_CLOSED'
            except BaseException:
                evidence['rollback']='FAIL_CLOSED_MANUAL_INSPECTION_REQUIRED'
            common.save(release/'result.json',evidence)
            # Keep pending.json: recovery is deliberate, never a silent old-version restart.
            raise RuntimeError(f'Cutover failed; {evidence["rollback"]}; private evidence {release}') from None
        try:
            # Never restore a production DB automatically. Compatibility approval
            # covers application rollback against the expanded schema.
            if maintenance_changed:
                common.compose(maintenance_file, maintenance_project, 'stop', '-t', '-1', 'api-maintenance')
            b.docker('start', names['ai'], names['backend'])
            common.wait_until(lambda: b.healthy(local_health) and ai_healthy(names['ai']))
            replace_include(include, old_upstream)
            b.run(*config['nginx'], '-t')
            b.run(*config['nginx'], '-s', 'reload')
            common.wait_until(lambda: b.healthy(config['public_health']) and ai_healthy(names['ai']))
            # Drain candidate nginx requests before stopping the failed pair.
            common.wait_until(lambda: 'worker process is shutting down' not in b.run('ps', '-eo', 'args'), 120)
            common.compose(pair_file, project, 'stop', '-t', '120', api_service, ai_service)
            if consumers_changed:
                current_ids = common.compose(worker_file, worker_project, 'ps', '-q', 'ai-worker').split()
                if current_ids:
                    stop_workers(current_ids)
                common.compose(previous_worker, worker_project, 'up', '-d', '--no-deps', '--no-build', '--pull', 'never',
                               '--scale', f'ai-worker={config["workers"]}', 'ai-worker')
                common.compose(previous_batch, batch_project, 'up', '-d', '--no-deps', '--no-build', '--pull', 'never', 'batch')
            if old_maintenance and maintenance_changed:
                common.compose(previous_maintenance, maintenance_project, 'up', '-d', '--no-deps', '--no-build', '--pull', 'never', 'api-maintenance')
            if state is None:
                state_path.unlink(missing_ok=True)
            else:
                atomic_json(state_path, state)
            evidence['rollback'] = 'PREVIOUS_PAIR_RESTORED'
            (root / 'pending.json').unlink()
        except BaseException:
            evidence['rollback'] = 'MANUAL_RECOVERY_REQUIRED'
        common.save(release / 'result.json', evidence)
        raise RuntimeError(f'Cutover failed; {evidence["rollback"]}; private evidence {release}') from None
