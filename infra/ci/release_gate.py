"""Versioned SSH gate: approved bytes only, fixed read-only/deployment modes."""
import hashlib
import io
import json
import os
from pathlib import Path
import subprocess
import sys
import tarfile
import tempfile

SCRIPTS = ('deploy_services.py', 'deploy_backend.py', 'service_images.py', 'migration_compatibility.py', 'migration_sql.py',
           'rolling_services.py', 'switch_api_upstream.py', 'graceful_memory_worker.py', 'release_gate.py')
LIMIT = 2 * 1024 * 1024


def unpack(payload, hashes):
    if len(payload) > LIMIT:
        raise ValueError('Payload too large')
    result = {}
    with tarfile.open(fileobj=io.BytesIO(payload), mode='r:') as archive:
        for item in archive:
            if item.name == '.' and item.isdir():
                continue
            name = item.name.removeprefix('./')
            if not item.isfile() or name not in (*SCRIPTS, 'service-manifest.json') or name in result or not 0 < item.size <= LIMIT:
                raise ValueError('Unexpected payload member')
            result[name] = archive.extractfile(item).read()
    if set(result) != {*SCRIPTS, 'service-manifest.json'}:
        raise ValueError('Incomplete payload')
    for name in SCRIPTS:
        if hashlib.sha256(result[name]).hexdigest() != hashes[name]:
            raise ValueError('Unapproved script bytes')
    return result


def main(root):
    mode = {f'peachtalk-services-v2 {m}': m for m in ('check', 'deploy', 'verify-check', 'verify-deploy')}.get(os.environ.get('SSH_ORIGINAL_COMMAND'))
    if mode is None:
        raise ValueError('Command not approved')
    config = json.loads((root / 'approval.json').read_text())
    files = unpack(sys.stdin.buffer.read(LIMIT + 1), config['hashes'])
    for name in SCRIPTS:
        if hashlib.sha256((root / name).read_bytes()).hexdigest() != config['hashes'][name]:
            raise ValueError('Installed code changed')
    with tempfile.TemporaryDirectory(prefix='peachtalk-release-gate-') as directory:
        path = Path(directory) / 'service-manifest.json'
        path.write_bytes(files['service-manifest.json'])
        path.chmod(0o600)
        return subprocess.call(['sudo', '-n', '/usr/bin/python3', '-E', str(root / 'release_gate.py'),
                                '--execute', mode, str(path)])


def execute(root, mode, manifest):
    import fcntl
    import signal
    from rolling_services import deploy
    if os.geteuid() != 0 or mode not in ('check', 'deploy', 'verify-check', 'verify-deploy'):
        raise ValueError('Fixed privileged runner required')
    os.umask(0o077)
    def interrupted(*_):
        raise RuntimeError('Deployment interrupted')
    signal.signal(signal.SIGTERM, interrupted)
    signal.signal(signal.SIGINT, interrupted)
    verification = mode.startswith('verify-')
    config = json.loads((root / ('runtime-verification.json' if verification else 'runtime.json')).read_text())
    if verification and not config['root'].startswith('/srv/peachtalk/agent/work/verification/slots-v2-'):
        raise ValueError('Invalid verification root')
    with open(config['lock'], 'a') as lock:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        print(json.dumps(deploy(json.loads(Path(manifest).read_text()), mode.removeprefix('verify-'), config)))
    return 0


if __name__ == '__main__':
    try:
        root = Path(__file__).resolve().parent
        if len(sys.argv) == 4 and sys.argv[1] == '--execute':
            sys.exit(execute(root, sys.argv[2], sys.argv[3]))
        sys.exit(main(root))
    except Exception as error:
        print(json.dumps({'result': 'REJECTED', 'error_type': type(error).__name__, 'message': str(error)}))
        sys.exit(125)
