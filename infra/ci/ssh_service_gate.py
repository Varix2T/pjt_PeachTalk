#!/usr/bin/env python3
"""Forced-command gateway. Install with reviewed scripts in a root-owned directory."""
import hashlib
import io
import json
import os
from pathlib import Path
import shlex
import subprocess
import sys
import tarfile
import tempfile

LIMIT = 1024 * 1024
SCRIPTS = ('deploy_services.py', 'deploy_backend.py', 'service_images.py')
DATA = ('service-manifest.json', 'git-user', 'git-password')


def unpack(payload, hashes):
    if len(payload) > LIMIT:
        raise ValueError('Payload too large')
    files = {}
    with tarfile.open(fileobj=io.BytesIO(payload), mode='r:') as archive:
        for entry in archive:
            if entry.name == '.' and entry.isdir():
                continue
            name = entry.name.removeprefix('./')
            if (not entry.isfile() or name not in SCRIPTS + DATA
                    or name in files or entry.size > LIMIT or entry.size < 0):
                raise ValueError('Unexpected archive member')
            files[name] = archive.extractfile(entry).read()
    if set(files) != set(SCRIPTS + DATA):
        raise ValueError('Incomplete payload')
    for name in SCRIPTS:
        if hashlib.sha256(files[name]).hexdigest() != hashes[name]:
            raise ValueError('Unapproved deployment script')
    if any(not files[name] or len(files[name]) > 16384 for name in DATA):
        raise ValueError('Invalid deployment input')
    return files


def main(root):
    config = json.loads((root / 'gate-config.json').read_text())
    command = os.environ.get('SSH_ORIGINAL_COMMAND', '')
    if hashlib.sha256(command.encode()).hexdigest() != config['command_sha256']:
        # Original forced command remains the authority for every legacy request.
        args = shlex.split(config['legacy_command'])
        os.execv(args[0], args)
    files = unpack(sys.stdin.buffer.read(LIMIT + 1), config['script_sha256'])
    for name in SCRIPTS:
        if hashlib.sha256((root / name).read_bytes()).hexdigest() != config['script_sha256'][name]:
            raise ValueError('Installed script changed')
    # Never extract supplied code or execute the caller's shell string.
    os.umask(0o077)
    with tempfile.TemporaryDirectory(prefix='peachtalk-service-gate-') as temporary:
        work = Path(temporary)
        for name in DATA:
            (work / name).write_bytes(files[name])
        (work / 'askpass').write_text(
            '#!/bin/sh\ncase "$1" in *Username*) cat "$(dirname "$0")/git-user";; '
            '*) cat "$(dirname "$0")/git-password";; esac\n')
        (work / 'askpass').chmod(0o700)
        env = dict(os.environ, GIT_ASKPASS=str(work / 'askpass'), GIT_TERMINAL_PROMPT='0')
        env.pop('PYTHONPATH', None)
        env.pop('PYTHONHOME', None)
        # -E ignores Python environment; script path fixes imports to the installed directory.
        return subprocess.run(['/usr/bin/python3', '-E', str(root / 'deploy_services.py'),
                               str(work / 'service-manifest.json'), '--mode', 'deploy'],
                              cwd=work, env=env).returncode


if __name__ == '__main__':
    try:
        sys.exit(main(Path(__file__).resolve().parent))
    except Exception:
        print(json.dumps({'result': 'FAILED', 'error': 'SSH deployment gate rejected request'}))
        sys.exit(125)
