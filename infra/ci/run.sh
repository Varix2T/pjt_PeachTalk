#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "$0")/../.."
action="${1:-}"
if [[ ! "${CI_PROJECT:-}" =~ ^peachtalk-ci-[a-f0-9]{20}$ ]]; then
    echo 'CI_PROJECT must identify this Jenkins build (peachtalk-ci- plus 20 hex characters).' >&2
    exit 2
fi
compose() { docker compose --project-name "$CI_PROJECT" -f infra/ci/compose.yaml "$@"; }
ports() {
    DB_PORT="$(compose port db 5432 | awk -F: '{print $NF}')"
    REDIS_PORT="$(compose port redis 6379 | awk -F: '{print $NF}')"
    [[ "$DB_PORT" =~ ^[0-9]+$ && "$REDIS_PORT" =~ ^[0-9]+$ ]]
    export DB_HOST=127.0.0.1 DB_PORT DB_NAME=peachtalk_ci DB_USERNAME=peachtalk_ci
    export DB_PASSWORD=ci_only_password REDIS_HOST=127.0.0.1 REDIS_PORT
    export DATABASE_URL="postgresql+psycopg://peachtalk_ci:ci_only_password@127.0.0.1:${DB_PORT}/peachtalk_ci"
    export APP_ENV=local APP_TIMEZONE=Asia/Seoul GMS_API_KEY='' GMS_BASE_URL=''
}

case "$action" in
    preflight)
        [[ "$(uname -s)" == Linux ]] || { echo 'A Linux CI agent is required.' >&2; exit 2; }
        for tool in git docker java python3.11 sha256sum awk; do command -v "$tool" >/dev/null; done
        java -version 2>&1 | grep -Eq 'version "21([.\"]|$)' || { echo 'Java 21 required.' >&2; exit 2; }
        python3.11 -c 'import sys; assert sys.version_info[:3] == (3, 11, 9), sys.version'
        # Native agent and Docker must share the loopback host for dynamic DB ports.
        endpoint="${DOCKER_HOST:-$(docker context inspect --format '{{.Endpoints.docker.Host}}')}"
        [[ "$endpoint" == unix://* ]] || { echo 'Use a local Linux Docker daemon on the native agent.' >&2; exit 2; }
        docker info >/dev/null
        docker compose version
        docker compose up --help | grep -q -- '--wait-timeout'
        [[ ! -f backend/.env && ! -f ai-service/.env ]] || { echo 'Do not place real .env files in a CI workspace.' >&2; exit 2; }
        mkdir -p .ci-state
        compose config --quiet
        docker compose -f infra/compose.local.yaml config --quiet
        ;;
    start)
        compose up -d --wait --wait-timeout 120 db redis
        compose exec -T db psql -U peachtalk_ci -d peachtalk_ci -v ON_ERROR_STOP=1 -c 'SELECT 1;' >/dev/null
        [[ "$(compose exec -T redis redis-cli ping | tr -d '\r')" == PONG ]]
        ;;
    backend)
        ports
        # Avoid optional workspace .env import; explicit CI values above take precedence.
        export SPRING_PROFILES_ACTIVE=local
        export SPRING_CONFIG_IMPORT=optional:file:./.ci-unused.properties
        (cd backend && bash ./mvnw --batch-mode --no-transfer-progress test)
        # A green command without a test report must not pass silently.
        # Multi-module since S15P31C109-266: tests live in the api module (common has none).
        compgen -G 'backend/api/target/surefire-reports/TEST-*.xml' >/dev/null
        ;;
    ai)
        ports
        # Resolve launcher symlinks (e.g. uv's ~/.local/bin) before creating venv.
        python_base="$(python3.11 -c 'import os,sys; print(os.path.realpath(sys.executable))')"
        "$python_base" -m venv .ci-state/venv
        python_bin="$PWD/.ci-state/venv/bin/python"
        "$python_bin" -m pip install --disable-pip-version-check -r ai-service/requirements-dev.txt
        # Apply the AI owner's existing migrations only to this disposable CI DB.
        (cd ai-service && "$python_bin" -m alembic upgrade head && "$python_bin" -m pytest --junitxml=../.ci-state/ai-tests.xml)
        test -s .ci-state/ai-tests.xml
        ;;
    images)
        for file in infra/docker/ai/Dockerfile infra/docker/backend/Dockerfile; do
            test -f "$file" || { echo "Ticket 67 build input missing: $file" >&2; exit 2; }
        done
        build_services="$(docker compose -f infra/compose.local.yaml config --format json | python3.11 -c 'import json,sys; c=json.load(sys.stdin); print(" ".join(k for k,v in c["services"].items() if "build" in v))')"
        [[ " $build_services " == *' ai '* && " $build_services " == *' backend '* ]] || {
            echo 'Ticket 67 must provide build services named ai and backend.' >&2; exit 2;
        }
        # No application containers, image push, credentials or deployment here.
        docker compose --project-name "$CI_PROJECT" -f infra/compose.local.yaml build ai backend
        docker image inspect "${CI_PROJECT}-ai" "${CI_PROJECT}-backend" \
            --format '{{.Id}} {{json .RepoTags}}' > .ci-state/images.txt
        ;;
    cleanup)
        mkdir -p .ci-state
        compose ps -a > .ci-state/ci-services.txt
        # No named data volumes, no down -v, no global prune.
        compose down --remove-orphans
        ;;
    *) echo 'Usage: bash infra/ci/run.sh preflight|start|backend|ai|images|cleanup' >&2; exit 2 ;;
esac
