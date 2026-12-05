"""Install a versioned gate, keeping legacy commands and authorized_keys intact.

This step enables ONLY isolated verification. Production requires runtime.json
to be installed separately after evidence review.
"""
import hashlib
import json
import os
from pathlib import Path
import shutil
import tempfile
import subprocess
from release_gate import SCRIPTS


def install(source, verification):
    if os.geteuid() != 0:
        raise ValueError('Root installation required')
    # Check the exact privileged interpreter BEFORE changing any dispatcher.
    check = subprocess.run(['/usr/bin/python3','-I','-c',
        'import pglast; from pglast.parser import get_postgresql_version; assert pglast.__version__ == "v7.23"; assert get_postgresql_version()[0] == 17'],
        stdout=subprocess.PIPE,stderr=subprocess.PIPE)
    if check.returncode:
        raise ValueError('PARSER_UNAVAILABLE: provision pinned requirements-migration.txt for /usr/bin/python3 before gate installation; no dispatcher changed')
    blobs={n:(source/n).read_bytes() for n in SCRIPTS}
    hashes={n:hashlib.sha256(v).hexdigest() for n,v in blobs.items()}
    digest=hashlib.sha256(json.dumps(hashes,sort_keys=True).encode()).hexdigest()
    root=Path('/opt/peachtalk/service-deploy-gate-v2-'+digest[:12])
    if root.exists():
        raise ValueError('Existing version must not be overwritten')
    runtime=json.loads(verification.read_text())
    if not runtime['root'].startswith('/srv/peachtalk/agent/work/verification/slots-v2-'):
        raise ValueError('Isolated verification policy required')
    root.mkdir(mode=0o755)
    for name,data in blobs.items():
        (root/name).write_bytes(data);(root/name).chmod(0o644)
    (root/'approval.json').write_text(json.dumps({'hashes':hashes,'bundle_sha256':digest},indent=2)+'\n')
    (root/'approval.json').chmod(0o644)
    (root/'runtime-verification.json').write_text(json.dumps(runtime,indent=2)+'\n')
    (root/'runtime-verification.json').chmod(0o600)
    v1=Path('/opt/peachtalk/service-deploy-gate-v1')
    before=v1/'ssh_service_gate.py'
    original=before.read_bytes()
    legacy=Path('/opt/peachtalk/service-deploy-gate-v1-preserved')
    if not legacy.exists():
        legacy.mkdir(mode=0o755)
        for name in ('ssh_service_gate.py','gate-config.json','deploy_services.py','deploy_backend.py','service_images.py'):
            shutil.copy2(v1/name,legacy/name)
    keys=Path('/home/ubuntu/.ssh/authorized_keys')
    keys_hash=hashlib.sha256(keys.read_bytes()).hexdigest()
    dispatcher=('import os\n'
        "command=os.environ.get('SSH_ORIGINAL_COMMAND','')\n"
        "new=('peachtalk-services-v2 check','peachtalk-services-v2 deploy','peachtalk-services-v2 verify-check','peachtalk-services-v2 verify-deploy')\n"
        f"target={str(root/'release_gate.py')!r} if command in new else {str(legacy/'ssh_service_gate.py')!r}\n"
        "os.execv('/usr/bin/python3',['/usr/bin/python3','-E',target])\n")
    (root/'dispatcher.before.py').write_bytes(original)
    with tempfile.NamedTemporaryFile(dir=v1,delete=False) as out:
        tmp=Path(out.name);out.write(dispatcher.encode())
    tmp.chmod(0o644)
    if before.read_bytes()!=original:
        tmp.unlink();raise ValueError('Concurrent gate change')
    os.replace(tmp,before)
    if hashlib.sha256(keys.read_bytes()).hexdigest()!=keys_hash:
        raise ValueError('SSH key file changed concurrently')
    print(json.dumps({'gate_root':str(root),'bundle_sha256':digest,'authorized_keys':'UNCHANGED','production':'NOT_ENABLED'}))


if __name__=='__main__':
    import sys
    install(Path(sys.argv[1]),Path(sys.argv[2]))
