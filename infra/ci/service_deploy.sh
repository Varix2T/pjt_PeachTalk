#!/usr/bin/env bash
set -euo pipefail
set +x
[[ "$JOB_NAME" == peachtalk-ec2-ci && "$DEPLOY_USER" == ubuntu ]]
python3.11 - <<'PY'
import json, os, sys
sys.path.insert(0, 'infra/ci')
from service_images import validate
from deploy_admin import pinned_sha
validate(json.load(open('.ci-state/service-manifest.json')), pinned_sha(), os.environ['ADMIN_SOURCE_BUILD'])
PY
private_dir="$(mktemp -d)"
trap 'rm -rf -- "$private_dir"' EXIT
chmod 700 "$private_dir"
python3.11 - "$private_dir" <<'PY'
from pathlib import Path
import shutil, sys
sys.path.insert(0, 'infra/ci')
from release_gate import SCRIPTS
for name in SCRIPTS:
    shutil.copyfile(Path('infra/ci') / name, Path(sys.argv[1]) / name)
shutil.copyfile('.ci-state/service-manifest.json', Path(sys.argv[1]) / 'service-manifest.json')
PY
chmod 600 "$private_dir"/*
# No repository credentials cross SSH. Source and image identities are pinned.
for mode in check deploy; do
  set +e
  tar -C "$private_dir" -cf - . | ssh -o BatchMode=yes -o IdentitiesOnly=yes \
    -o StrictHostKeyChecking=yes -o UserKnownHostsFile="$DEPLOY_KNOWN_HOSTS" \
    -i "$DEPLOY_KEY" "$DEPLOY_USER@k15c109.p.ssafy.io" "peachtalk-services-v2 $mode" \
    > ".ci-state/service-$mode.json"
  status=$?
  set -e
  cat ".ci-state/service-$mode.json"
  if [[ "$status" -ne 0 ]]; then exit "$status"; fi
done
cp .ci-state/service-deploy.json .ci-state/service-result.json
