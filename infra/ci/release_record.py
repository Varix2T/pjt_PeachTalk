#!/usr/bin/env python3
"""Seal the commit that passed both service and admin deployment verification."""
import json
import os
from pathlib import Path
import re


def record(service, admin, sha, source_build, deployment_build):
    if not re.fullmatch('[0-9a-f]{40}', sha):
        raise ValueError('Invalid deployment revision')
    if not all(re.fullmatch('[1-9][0-9]*', n) for n in [source_build, deployment_build]):
        raise ValueError('Invalid build number')
    for result in [service, admin]:
        if result.get('result') != 'DEPLOY_PASSED' or result.get('source_sha') != sha:
            raise ValueError('Services and admin must both pass at the same revision')
    if service.get('producer_build') != source_build:
        raise ValueError('Deployment producer mismatch')
    return dict(source_sha=sha, dev_build=source_build, ec2_build=deployment_build,
                result='DEPLOY_PASSED', images=service['images'],
                admin_release=admin['release'], service_release=service['release'],
                apk_policy='manual-build-from-this-revision-after-ec2-ci-SUCCESS')


if __name__ == '__main__':
    if os.environ.get('JOB_NAME') != 'peachtalk-ec2-ci':
        raise SystemExit('Only ec2-ci records production releases')
    state = Path('.ci-state')
    data = record(json.loads((state / 'service-result.json').read_text()),
                  json.loads((state / 'admin-result.json').read_text()),
                  os.environ['ADMIN_CHECKOUT_SHA'], os.environ['ADMIN_SOURCE_BUILD'],
                  os.environ['BUILD_NUMBER'])
    (state / 'production-release.json').write_text(json.dumps(data, indent=2) + '\n')
