#!/usr/bin/env python3
"""Run with sudo after reviewing the bundle; preserve unrelated authorized keys."""
import hashlib
import json
import os
from pathlib import Path
import re
import shlex
import shutil
import tempfile

ROOT = Path('/opt/peachtalk/service-deploy-gate-v1')
KEYS = Path('/home/ubuntu/.ssh/authorized_keys')
SCRIPTS = ('deploy_services.py', 'deploy_backend.py', 'service_images.py')


def install(source):
    if os.geteuid() != 0 or ROOT.exists():
        raise ValueError('Requires root and a new installation directory')
    original = KEYS.read_text()
    lines = original.splitlines(keepends=True)
    matches = [i for i, line in enumerate(lines) if line.startswith('restrict,command=')]
    if len(matches) != 1:
        raise ValueError('Expected one restricted deployment key; inspect manually')
    index = matches[0]
    line = lines[index]
    key_start = re.search(r' (?:ssh-ed25519|ssh-rsa) ', line)
    if not key_start:
        raise ValueError('Unsupported key format')
    options = shlex.split(line[:key_start.start()])
    if len(options) != 1 or not options[0].startswith('restrict,command='):
        raise ValueError('Unexpected key restrictions')
    legacy = options[0].split('command=', 1)[1]
    commands = [arg for arg in shlex.split((source / 'service_deploy.sh').read_text())
                if arg.startswith('set -eu; umask 077;')]
    if len(commands) != 1:
        raise ValueError('Expected one approved service command')
    # Git's Linux checkout uses LF; Windows working copies may contain CRLF.
    approved = {n: (source / n).read_bytes().replace(b'\r\n', b'\n') for n in SCRIPTS}
    config = {'command_sha256': hashlib.sha256(commands[0].encode()).hexdigest(),
              'legacy_command': legacy,
              'script_sha256': {n: hashlib.sha256(approved[n]).hexdigest() for n in SCRIPTS}}
    ROOT.mkdir(parents=True, mode=0o755)
    for name in (*SCRIPTS, 'ssh_service_gate.py'):
        (ROOT / name).write_bytes((source / name).read_bytes().replace(b'\r\n', b'\n'))
        (ROOT / name).chmod(0o644)
    (ROOT / 'gate-config.json').write_text(json.dumps(config, indent=2) + '\n')
    (ROOT / 'gate-config.json').chmod(0o644)
    shutil.copy2(KEYS, ROOT / 'authorized_keys.before')
    (ROOT / 'authorized_keys.before').chmod(0o600)
    lines[index] = ('restrict,command="/usr/bin/python3 -I ' + str(ROOT / 'ssh_service_gate.py')
                    + '"' + line[key_start.start():])
    info = KEYS.stat()
    with tempfile.NamedTemporaryFile(mode='w', dir=KEYS.parent, delete=False) as temporary:
        temporary.write(''.join(lines))
        name = temporary.name
    os.chown(name, info.st_uid, info.st_gid)
    os.chmod(name, info.st_mode & 0o777)
    # Detect edits made by another operator before the atomic key-file replacement.
    if KEYS.read_text() != original:
        os.unlink(name)
        raise ValueError('authorized_keys changed during installation')
    os.replace(name, KEYS)
    print('GATE_INSTALLED: restrict preserved, legacy command preserved, unrelated keys preserved')


if __name__ == '__main__':
    install(Path(__file__).resolve().parent)
