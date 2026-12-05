#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
case "${1:-}" in
    build)
        mkdir -p .ci-state
        python3.11 -m unittest discover -s infra/ci -p 'test_deploy_admin.py'
        docker run --rm --init --user "$(id -u):$(id -g)" \
            -e HOME=/tmp -e npm_config_cache=/tmp/npm-cache \
            -v "$PWD/admin-web:/app" -w /app node:24-alpine \
            sh -ec 'npm ci && npm run test && npm run lint && npm run build'
        python3.11 infra/ci/deploy_admin.py prepare
        tar -czf .ci-state/admin-dist.tar.gz -C admin-web/dist .
        if [[ "${JOB_NAME:-}" == peachtalk-dev-ci ]]; then
            python3.11 infra/ci/deploy_admin.py seal
        fi
        ;;
    deploy)
        set +x
        askpass="$(mktemp)"
        trap 'rm -f "$askpass"' EXIT
        cat > "$askpass" <<'ASKPASS'
#!/bin/sh
case "$1" in
    *Username*) printf '%s\n' "$ADMIN_GIT_USER" ;;
    *Password*) printf '%s\n' "$ADMIN_GIT_PASSWORD" ;;
    *) exit 1 ;;
esac
ASKPASS
        chmod 700 "$askpass"
        export GIT_ASKPASS="$askpass" GIT_TERMINAL_PROMPT=0
        python3.11 infra/ci/deploy_admin.py deploy
        ;;
    *) echo 'Usage: admin_web.sh build|deploy' >&2; exit 2 ;;
esac
