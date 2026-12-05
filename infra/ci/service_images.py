#!/usr/bin/env python3
"""Build immutable deployment inputs; never start production containers."""
import json
import os
from pathlib import Path
import re
import subprocess

SERVICES = {'backend': ('backend', 'backend'), 'ai': ('ai', 'ai-service'),
            'batch': ('batch', 'backend')}


def validate(manifest, sha, build):
    if (manifest.get('source_sha') != sha or not re.fullmatch(r'[0-9a-f]{40}', sha)
            or manifest.get('producer_job') != 'peachtalk-dev-ci'
            or manifest.get('producer_build') != str(build)
            or not re.fullmatch(r'[1-9][0-9]*', str(build))):
        raise ValueError('Service artifact producer/revision mismatch')
    images = manifest.get('images', {})
    if set(images) != set(SERVICES) or any(
            not re.fullmatch(r'sha256:[0-9a-f]{64}', value) for value in images.values()):
        raise ValueError('Three immutable service image IDs required')
    return images


def build_images():
    sha = subprocess.check_output(['git', 'rev-parse', 'HEAD'], text=True).strip()
    number = os.environ['BUILD_NUMBER']
    if os.environ.get('JOB_NAME') != 'peachtalk-dev-ci':
        raise ValueError('Only dev-ci may seal service images')
    images = {}
    for service, (dockerfile, context) in SERVICES.items():
        tag = f'peachtalk-ci/{service}:{sha}-{number}'
        subprocess.run(['docker', 'build', '--label', f'org.opencontainers.image.revision={sha}',
                        '--label', f'io.peachtalk.producer-build={number}',
                        '-f', f'infra/docker/{dockerfile}/Dockerfile', '-t', tag, context], check=True)
        info = json.loads(subprocess.check_output(['docker', 'image', 'inspect', tag]))[0]
        images[service] = info['Id']
    manifest = dict(source_sha=sha, producer_job='peachtalk-dev-ci', producer_build=number, images=images)
    validate(manifest, sha, number)
    Path('.ci-state/service-manifest.json').write_text(json.dumps(manifest, indent=2) + '\n')


if __name__ == '__main__':
    build_images()
