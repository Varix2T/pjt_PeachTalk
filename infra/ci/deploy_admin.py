"""Same-host Jenkins admin static deployment; no DB/API/nginx mutations."""
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import signal
import subprocess
import sys
import tarfile
import tempfile
import urllib.error
import urllib.request
from html.parser import HTMLParser

ROOT = Path('/srv/peachtalk/www')
URL = 'https://k15c109.p.ssafy.io'
REPO = 'https://lab.ssafy.com/s15-final/S15P31C109.git'
STATE = Path('.ci-state')
DIST = Path('admin-web/dist')


def git(*args):
    result = subprocess.run(['git', *args], capture_output=True, text=True, timeout=30)
    if result.returncode:
        raise RuntimeError('Git source verification failed')
    return result.stdout.strip()


def sha256(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def inventory(directory):
    files = {}
    for path in sorted(directory.rglob('*')):
        if path.is_symlink():
            raise ValueError('Symlinks are not allowed in the build')
        if path.is_file():
            name = path.relative_to(directory).as_posix()
            if name != 'index.html' and not re.fullmatch(r'assets/[A-Za-z0-9_./-]+', name):
                raise ValueError('Unexpected build file: ' + name)
            files[name] = sha256(path)
    if 'index.html' not in files or not any(n.endswith('.js') for n in files):
        raise ValueError('Missing index.html or JavaScript')
    return files


class Assets(HTMLParser):
    def __init__(self):
        super().__init__()
        self.paths = []

    def handle_starttag(self, tag, attrs):
        attrs = dict(attrs)
        value = attrs.get('src') if tag == 'script' else attrs.get('href') if tag == 'link' else None
        if value and value.startswith('/admin/assets/'):
            self.paths.append(value.removeprefix('/admin/'))


def referenced_assets(directory, files):
    parser = Assets()
    parser.feed((directory / 'index.html').read_text())
    if not parser.paths or any(p not in files for p in parser.paths):
        raise ValueError('Invalid index asset references')
    return parser.paths


def write_json(path, value):
    temp = path.with_name(path.name + '.tmp')
    temp.write_text(json.dumps(value, indent=2) + '\n')
    os.replace(temp, path)


def prepare():
    sha = git('rev-parse', 'HEAD')
    if sha != (STATE / 'source-sha.txt').read_text().strip():
        raise ValueError('Build SHA differs from checkout')
    if git('status', '--porcelain', '--untracked-files=no', '--', 'admin-web'):
        raise ValueError('Admin sources changed during build')
    files = inventory(DIST)
    referenced_assets(DIST, files)
    manifest = {'source_sha': sha, 'files': files}
    write_json(STATE / 'admin-manifest.json', manifest)
    return manifest


def latest_sha():
    output = git('ls-remote', REPO, 'refs/heads/dev').split()
    if len(output) != 2 or not re.fullmatch('[0-9a-f]{40}', output[0]):
        raise ValueError('Cannot identify remote dev')
    return output[0]


def seal():
    manifest = json.loads((STATE / 'admin-manifest.json').read_text())
    build = os.environ.get('BUILD_NUMBER', '')
    if not build.isdigit() or os.environ.get('JOB_NAME') != 'peachtalk-dev-ci':
        raise ValueError('Only dev-ci can seal deployable artifacts')
    manifest.update(producer_job='peachtalk-dev-ci', producer_build=build,
                    archive_sha256=sha256(STATE / 'admin-dist.tar.gz'))
    write_json(STATE / 'admin-manifest.json', manifest)


def restore_artifact(incoming, destination, expected_sha, build):
    manifest = json.loads((incoming / 'admin-manifest.json').read_text())
    if (manifest.get('producer_job') != 'peachtalk-dev-ci'
            or not build or not build.isdigit()
            or manifest.get('producer_build') != build):
        raise ValueError('Artifact producer mismatch; run the updated dev-ci first')
    if manifest.get('source_sha') != expected_sha:
        raise ValueError('Artifact SHA differs from checkout; wait for successful dev-ci on latest dev')
    archive = incoming / 'admin-dist.tar.gz'
    if sha256(archive) != manifest.get('archive_sha256'):
        raise ValueError('Artifact archive hash mismatch')
    if destination.exists():
        raise ValueError('Artifact destination must not exist')
    destination.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=destination.parent) as directory:
        temporary = Path(directory) / 'dist'
        temporary.mkdir()
        seen = set()
        total = 0
        with tarfile.open(archive, 'r:gz') as tar:
            for member in tar:
                name = member.name.removeprefix('./')
                parts = name.split('/')
                if member.isdir() and (name in ('', '.', 'assets') or
                        (re.fullmatch(r'assets/[A-Za-z0-9_./-]+', name)
                         and not any(part in ('', '.', '..') for part in parts))):
                    continue
                if (not member.isfile() or name.startswith('/')
                        or any(part in ('', '.', '..') for part in parts)
                        or name in seen
                        or (name != 'index.html' and not re.fullmatch(r'assets/[A-Za-z0-9_./-]+', name))):
                    raise ValueError('Unsafe or duplicate archive member')
                total += member.size
                if total > 100 * 1024 * 1024 or len(seen) >= 10000:
                    raise ValueError('Artifact exceeds extraction limits')
                seen.add(name)
                target = temporary / name
                target.parent.mkdir(parents=True, exist_ok=True)
                with tar.extractfile(member) as source, target.open('wb') as output:
                    shutil.copyfileobj(source, output)
        if inventory(temporary) != manifest['files']:
            raise ValueError('Extracted artifact hash mismatch')
        referenced_assets(temporary, manifest['files'])
        os.replace(temporary, destination)
    return manifest


def source_build(incoming):
    entries = list(incoming.iterdir())
    if (len(entries) != 1 or entries[0].is_symlink() or not entries[0].is_dir()
            or not re.fullmatch(r'[1-9][0-9]*', entries[0].name)):
        raise ValueError('Expected exactly one Copy Artifact build-number directory')
    return entries[0].name


def admit():
    from service_images import validate

    build = source_build(STATE / 'incoming')
    if build != os.environ.get('ADMIN_SOURCE_BUILD'):
        raise ValueError('Copy Artifact build directory differs from selected build')
    incoming = STATE / 'incoming' / build / '.ci-state'
    admin = json.loads((incoming / 'admin-manifest.json').read_text())
    sha = admin['source_sha']
    if (not re.fullmatch(r'[0-9a-f]{40}', sha)
            or admin['producer_job'] != 'peachtalk-dev-ci'
            or admin['producer_build'] != build):
        raise ValueError('Invalid admin artifact provenance')
    validate(json.loads((incoming / 'service-manifest.json').read_text()), sha, build)
    if sha != os.environ.get('RELEASE_SOURCE_SHA'):
        raise ValueError('Artifact SHA differs from original CI revision')
    head = latest_sha()
    result = 'ADMITTED' if sha == head else 'SKIPPED_STALE'
    write_json(STATE / 'release-admission.json', {
        'result': result, 'source_sha': sha, 'producer_build': build, 'dev_head': head,
    })
    return sha if result == 'ADMITTED' else result


def restore():
    if os.environ.get('JOB_NAME') != 'peachtalk-ec2-ci':
        raise ValueError('Only ec2-ci restores deployable artifacts')
    build = source_build(STATE / 'incoming')
    if build != os.environ.get('ADMIN_SOURCE_BUILD'):
        raise ValueError('Copy Artifact build directory differs from selected build')
    incoming = STATE / 'incoming' / build / '.ci-state'
    manifest = restore_artifact(incoming, DIST, pinned_sha(), build)
    shutil.copyfile(incoming / 'admin-dist.tar.gz', STATE / 'admin-dist.tar.gz')
    write_json(STATE / 'admin-manifest.json', manifest)
    print('Verified dev-ci #' + manifest['producer_build'] + ' artifact at ' + manifest['source_sha'])


def replace_link(link, target):
    temp = link.with_name('.admin-link-' + str(os.getpid()))
    try:
        temp.symlink_to(target, target_is_directory=True)
        os.replace(temp, link)
    finally:
        temp.unlink(missing_ok=True)


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *args):
        return None


def http(path):
    opener = urllib.request.build_opener(NoRedirect)
    try:
        response = opener.open(URL + path, timeout=15)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        return response.code, response.headers, response.read()


def verify(manifest, assets):
    status, headers, _ = http('/admin')
    if status != 301 or headers.get('Location') not in ('/admin/', URL + '/admin/'):
        raise ValueError('Admin redirect failed')
    for path in ['/admin/', '/admin/members']:
        status, headers, body = http(path)
        if (status != 200 or 'text/html' not in headers.get('Content-Type', '')
                or 'no-cache' not in headers.get('Cache-Control', '')
                or hashlib.sha256(body).hexdigest() != manifest['files']['index.html']):
            raise ValueError('Admin HTML verification failed')
    for asset in assets:
        status, headers, body = http('/admin/' + asset)
        expected_type = 'javascript' if asset.endswith('.js') else 'text/css' if asset.endswith('.css') else ''
        if (status != 200 or expected_type not in headers.get('Content-Type', '')
                or 'immutable' not in headers.get('Cache-Control', '')
                or hashlib.sha256(body).hexdigest() != manifest['files'][asset]):
            raise ValueError('Admin asset verification failed')
    if http('/admin/assets/missing-' + manifest['source_sha'] + '.js')[0] != 404:
        raise ValueError('Missing asset must return 404')


def publish(manifest, root, current_head, check):
    """Called under the cross-job lock; injectable root/check for isolated tests."""
    sha = manifest['source_sha']
    if sha != current_head():
        return {'result': 'SKIPPED_STALE', 'source_sha': sha}
    if inventory(DIST) != manifest['files']:
        raise ValueError('Build content changed after validation')
    assets = referenced_assets(DIST, manifest['files'])
    link = root / 'admin'
    if not link.is_symlink():
        raise ValueError('Expected existing admin release symlink')
    releases = (root / 'releases').resolve()
    previous = link.resolve(strict=True)
    if previous.parent != releases:
        raise ValueError('Existing release is outside the release directory')
    journal = root / '.admin-pending.json'
    if journal.exists():
        pending = json.loads(journal.read_text())
        rollback = Path(pending['previous']).resolve(strict=True)
        if rollback.parent != releases:
            raise ValueError('Invalid pending rollback path')
        replace_link(link, rollback)
        journal.unlink()
        previous = rollback
    release = Path(tempfile.mkdtemp(prefix='admin-' + sha[:12] + '-', dir=releases))
    shutil.copytree(DIST, release, dirs_exist_ok=True)
    # copytree copies the source directory mode too (restored artifacts may be 0700).
    # Normalize after copying so nginx can traverse the release root.
    release.chmod(0o755)
    # Keep old hashed assets for browsers still running the preceding HTML.
    for old in (previous / 'assets').rglob('*'):
        if old.is_symlink():
            raise ValueError('Unexpected old asset symlink')
        if old.is_file():
            destination = release / 'assets' / old.relative_to(previous / 'assets')
            if destination.exists():
                if sha256(destination) != sha256(old):
                    raise ValueError('Immutable asset filename collision')
            else:
                destination.parent.mkdir(parents=True, exist_ok=True)
                shutil.copy2(old, destination)
    for path in release.rglob('*'):
        path.chmod(0o755 if path.is_dir() else 0o644)
    write_json(release / 'deployment.json', manifest)
    if sha != current_head():
        return {'result': 'SKIPPED_STALE', 'source_sha': sha}
    write_json(journal, {'previous': str(previous), 'candidate': str(release)})
    try:
        replace_link(link, release)
        check(manifest, assets)
        journal.unlink()
    except BaseException:
        replace_link(link, previous)
        journal.unlink(missing_ok=True)
        raise
    return {'result': 'DEPLOY_PASSED', 'source_sha': sha,
            'release': str(release), 'previous': str(previous)}


def pinned_sha():
    admission = json.loads((STATE / 'release-admission.json').read_text())
    sha = os.environ.get('RELEASE_SOURCE_SHA', '')
    if (not re.fullmatch('[0-9a-f]{40}', sha)
            or admission.get('result') != 'ADMITTED'
            or admission.get('source_sha') != sha
            or admission.get('producer_build') != os.environ.get('ADMIN_SOURCE_BUILD')):
        raise ValueError('A pinned, admitted source build is required')
    return sha


def deploy():
    import fcntl
    if os.environ.get('ADMIN_DEPLOY_AUTHORIZATION') != 'ec2-ci-success':
        raise ValueError('Successful EC2 CI authorization is required')
    if os.environ.get('JOB_NAME') != 'peachtalk-ec2-ci':
        raise ValueError('Job is not allowed to publish')
    manifest = json.loads((STATE / 'admin-manifest.json').read_text())
    if manifest['source_sha'] != pinned_sha():
        raise ValueError('Manifest source mismatch')
    if not re.fullmatch('[0-9a-f]{40}', manifest['source_sha']):
        raise ValueError('Invalid source SHA')
    def interrupted(*_):
        raise RuntimeError('Deployment interrupted')
    signal.signal(signal.SIGTERM, interrupted)
    with (ROOT / '.admin-deploy.lock').open('a') as lock:
        fcntl.flock(lock, fcntl.LOCK_EX)
        try:
            result = publish(manifest, ROOT, pinned_sha, verify)
        except BaseException:
            write_json(STATE / 'admin-result.json', {'result': 'DEPLOY_FAILED', 'source_sha': manifest['source_sha']})
            raise
        write_json(STATE / 'admin-result.json', result)
        print(json.dumps(result))
        if result['result'] != 'DEPLOY_PASSED':
            raise RuntimeError('Deployment skipped: dev advanced; rerun after dev-ci succeeds')


if __name__ == '__main__':
    if sys.argv[1:] == ['prepare']:
        prepare()
    elif sys.argv[1:] == ['deploy']:
        deploy()
    elif sys.argv[1:] == ['seal']:
        seal()
    elif sys.argv[1:] == ['admit']:
        print(admit())
    elif sys.argv[1:] == ['restore']:
        restore()
    elif len(sys.argv) in (2, 3) and sys.argv[1] == 'source-build':
        print(source_build(Path(sys.argv[2]) if len(sys.argv) == 3 else STATE / 'incoming'))
    else:
        raise SystemExit('Usage: deploy_admin.py prepare|seal|source-build|restore|deploy')
