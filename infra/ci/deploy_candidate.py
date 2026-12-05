"""Start an isolated API/AI pair and switch Nginx after both are ready."""
import argparse
from pathlib import Path
import subprocess
import time
import re

from switch_api_upstream import check_health, switch


def wait_for_health(url, timeout=90):
    deadline = time.monotonic() + timeout
    while True:
        try:
            check_health(url)
            return
        except (OSError, RuntimeError):
            if time.monotonic() >= deadline:
                raise
            time.sleep(1)


def deploy_candidate(compose_file, project, include, ai_health, api_health, public_health, nginx):
    if not re.fullmatch(r"peachtalk-zero-test-[a-z0-9-]+", project):
        raise ValueError("An isolated test project is required")
    compose = ["docker", "compose", "-p", project, "-f", str(compose_file)]
    started = time.monotonic()
    subprocess.run([*compose, "config", "--quiet"], check=True)
    subprocess.run([*compose, "up", "-d", "--no-deps", "--no-build", "--pull", "never", "ai", "backend"], check=True)
    wait_for_health(ai_health)
    wait_for_health(api_health)
    switch(include, api_health, public_health, nginx)
    return round(time.monotonic() - started, 3)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("compose_file", type=Path)
    parser.add_argument("project")
    parser.add_argument("include", type=Path)
    parser.add_argument("ai_health")
    parser.add_argument("api_health")
    parser.add_argument("public_health")
    parser.add_argument("nginx", nargs="+")
    deploy_candidate(**vars(parser.parse_args()))
