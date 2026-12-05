"""Switch an existing Nginx upstream include after checking an isolated candidate."""
import argparse
import os
from pathlib import Path
import subprocess
import tempfile
from urllib.parse import urlsplit
from urllib.request import urlopen


def check_health(url):
    with urlopen(url, timeout=5) as response:
        if response.status != 200:
            raise RuntimeError(f"Unhealthy endpoint: {url}")


def replace_include(path, content):
    with tempfile.NamedTemporaryFile(dir=path.parent, delete=False) as output:
        temporary = Path(output.name)
        output.write(content)
    try:
        temporary.chmod(path.stat().st_mode & 0o777)
        os.replace(temporary, path)
    finally:
        temporary.unlink(missing_ok=True)


def switch(include, candidate_health, public_health, nginx, rollback_allowed=True):
    candidate = urlsplit(candidate_health)
    if candidate.scheme != "http" or candidate.hostname != "127.0.0.1" or candidate.port is None:
        raise ValueError("Candidate must use an explicit loopback HTTP port")
    check_health(candidate_health)
    previous = include.read_bytes()
    replacement = f"server 127.0.0.1:{candidate.port};\n".encode("ascii")
    replace_include(include, replacement)
    try:
        subprocess.run([*nginx, "-t"], check=True)
        subprocess.run([*nginx, "-s", "reload"], check=True)
        check_health(public_health)
    except Exception:
        if rollback_allowed:
            replace_include(include, previous)
            subprocess.run([*nginx, "-t"], check=True)
            subprocess.run([*nginx, "-s", "reload"], check=True)
        raise


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("include", type=Path)
    parser.add_argument("candidate_health")
    parser.add_argument("public_health")
    parser.add_argument("nginx", nargs="+")
    args = parser.parse_args()
    switch(args.include, args.candidate_health, args.public_health, args.nginx)
