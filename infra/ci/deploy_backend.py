#!/usr/bin/env python3
"""EC2 전용 백엔드 배포. 기본 check 모드는 운영 컨테이너와 DB를 변경하지 않는다."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import tempfile
import time
import urllib.request
import zipfile
import zlib

ROOT = Path("/srv/peachtalk/deploy/services")
BACKUPS = Path("/srv/peachtalk/backups")
DB = "peachtalk-prod-db-1"
BACKEND = "peachtalk-prod-backend-1"
OTHERS = [DB, "peachtalk-prod-redis-1", "peachtalk-prod-ai-1",
          "peachtalk-jenkins-jenkins-1"]
HEALTH = ["http://127.0.0.1:18080/api/health",
          "https://k15c109.p.ssafy.io/api/health"]


def run(*args, output=None):
    result = subprocess.run(args, stdout=output or subprocess.PIPE,
                            stderr=subprocess.PIPE, check=False)
    if result.returncode:
        # Docker/Compose의 상세 출력에는 환경변수가 포함될 수 있다.
        raise RuntimeError(f"{args[0]} 명령 실패 (종료 코드 {result.returncode})")
    return result.stdout.decode() if output is None else ""


def docker(*args, output=None):
    return run("sudo", "-n", "docker", *args, output=output)


def inspect(name):
    return json.loads(docker("inspect", name))[0]


def migrations(jar):
    entries = []
    with zipfile.ZipFile(jar) as archive:
        for name in archive.namelist():
            if not name.startswith("BOOT-INF/classes/db/migration/") or name.endswith("/"):
                continue
            filename = name.rsplit("/", 1)[-1]
            if filename == ".gitkeep":
                continue
            match = re.fullmatch(r"V([0-9]+(?:[._][0-9]+)*)__.+\.sql", filename)
            if not match:
                raise ValueError(f"지원되지 않는 마이그레이션 파일 {filename}")
            text = archive.read(name).decode("utf-8-sig")
            if "${" in text:
                raise ValueError("치환 변수가 있는 SQL은 별도 Flyway 검증 필요")
            # Flyway ChecksumCalculator와 동일하게 줄 구분자와 첫 BOM을 제외한다.
            crc = zlib.crc32(re.sub(r"\r\n|\r|\n", "", text).encode("utf-8"))
            entries.append({"version": match[1].replace("_", "."),
                            "script": filename,
                            "checksum": crc if crc < 2**31 else crc - 2**32,
                            "sha256": hashlib.sha256(archive.read(name)).hexdigest()})
    entries.sort(key=lambda row: version(row["version"]))
    if not entries or len({version(row["version"]) for row in entries}) != len(entries):
        raise ValueError("마이그레이션 누락 또는 중복 버전")
    return entries


def version(value):
    parts = [int(part) for part in value.replace("_", ".").split(".")]
    while len(parts) > 1 and parts[-1] == 0:
        parts.pop()
    return tuple(parts)


def check_history(expected, rows, complete=False):
    if not rows:
        raise ValueError("운영 Flyway 이력이 비어 있음")
    known = {version(row["version"]): row for row in expected}
    applied = set()
    for row in rows:
        if row.get("success") is not True or row.get("type") != "SQL" or not row.get("version"):
            raise ValueError("실패 또는 지원되지 않는 Flyway 이력")
        key = version(row["version"])
        target = known.get(key)
        if target is None or key in applied:
            raise ValueError("이미지에 없는 적용 버전 또는 중복 이력")
        if row["script"] != target["script"] or row["checksum"] != target["checksum"]:
            raise ValueError("적용 SQL 이름 또는 체크섬 불일치")
        applied.add(key)
    highest = max(applied)
    pending = [row["version"] for row in expected if version(row["version"]) not in applied]
    if any(version(item) <= highest for item in pending):
        raise ValueError("순서가 뒤바뀐 미적용 마이그레이션")
    if complete and pending:
        raise ValueError("운영 DB에 미적용 마이그레이션이 남아 있음")
    return pending


def history():
    sql = ("SELECT COALESCE(json_agg(row_to_json(h)), '[]'::json) FROM "
           "(SELECT version, script, checksum, type, success "
           "FROM public.flyway_schema_history ORDER BY installed_rank) h")
    return json.loads(docker("exec", "-e",
        "PGOPTIONS=-c default_transaction_read_only=on -c statement_timeout=10000",
        DB, "psql", "-XAt", "-v", "ON_ERROR_STOP=1", "-U", "peachtalk_admin",
        "-d", "peachtalk", "-c", sql))


def healthy(url):
    try:
        with urllib.request.urlopen(url, timeout=5) as response:
            return response.status == 200 and json.load(response).get("status") == "UP"
    except (OSError, ValueError):
        return False


def save_json(path, data):
    path.write_text(json.dumps(data, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")


def image_compose(text, image):
    block = re.search(r"(?ms)^  backend:\n.*?(?=^  [A-Za-z][\w-]*:|^[^ \n]|\Z)", text)
    if block is None or len(re.findall(r"(?m)^    image: .+$", block.group())) != 1:
        raise ValueError("단일 운영 Compose의 backend image 위치 확인 필요")
    replacement = re.sub(r"(?m)^    image: .+$", "    image: " + image, block.group())
    return text[:block.start()] + replacement + text[block.end():]


def deploy(image, sha, mode):
    import fcntl
    if not re.fullmatch(r"sha256:[0-9a-f]{64}", image):
        raise ValueError("이미지 ID는 sha256 전체 값으로 지정")
    if not re.fullmatch(r"[0-9a-f]{40}", sha):
        raise ValueError("소스 SHA는 40자리로 지정")
    os.umask(0o077)
    with open("/var/tmp/peachtalk-backend-deploy.lock", "a") as lock:
        os.chmod(lock.name, 0o600)
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        return deploy_locked(image, sha, mode)


def deploy_locked(image, sha, mode):
    image_info = json.loads(docker("image", "inspect", image))[0]
    labels = image_info["Config"].get("Labels") or {}
    if image_info["Id"] != image or labels.get("org.opencontainers.image.revision") != sha:
        raise ValueError("이미지 ID 또는 소스 SHA 라벨 불일치")
    current = inspect(BACKEND)
    compose_file = ROOT / "compose.prod.yaml"
    if current["Config"]["Labels"].get("com.docker.compose.project.config_files") != str(compose_file):
        raise ValueError("운영 Compose 출처가 단일 운영 파일과 다름")
    protected = {name: inspect(name)["Id"] for name in OTHERS}
    # 실제 컨테이너를 만든 Compose의 이미지/설정 선택 파일을 재사용한다.
    env_files = current["Config"]["Labels"].get("com.docker.compose.project.environment_file", "")
    if not env_files or "," in env_files:
        raise ValueError("기존 Compose 환경 파일 한 개를 확인해야 함")
    env_file = Path(env_files)
    if not env_file.is_absolute():
        env_file = ROOT / env_file
    if not env_file.is_file():
        raise ValueError("기존 이미지/설정 선택 파일 없음")
    compose = ["sudo", "-n", "docker", "compose", "-p", "peachtalk-prod",
               "--env-file", str(env_file), "-f", str(compose_file)]
    run(*compose, "config", "--quiet")
    candidate = docker("create", "--network", "none", "--entrypoint", "/bin/true", image).strip()
    try:
        with tempfile.TemporaryDirectory(prefix="peachtalk-manifest-") as work:
            jar = Path(work) / "app.jar"
            docker("cp", f"{candidate}:/app/app.jar", str(jar))
            expected = migrations(jar)
    finally:
        docker("rm", candidate)
    image_compose(compose_file.read_text(encoding="utf-8"), image)
    before = history()
    pending = check_history(expected, before)
    if not all(healthy(url) for url in HEALTH):
        raise ValueError("배포 전 내부/외부 헬스 실패")
    evidence = {"source_sha": sha, "image": image, "mode": mode,
                "expected_version": expected[-1]["version"], "pending": pending,
                "migrations": expected}
    if mode == "check":
        evidence["result"] = "CHECK_PASSED"
        return evidence

    release = Path(tempfile.mkdtemp(prefix="backend-release-", dir=BACKUPS))
    save_json(release / "manifest.json", evidence)
    save_json(release / "history-before.json", before)
    original = compose_file.read_bytes()
    env_original = env_file.read_bytes()
    (release / "compose.prod.yaml").write_bytes(original)
    (release / env_file.name).write_bytes(env_original)
    with (release / "database.dump").open("xb") as dump:
        docker("exec", "-e",
               "PGOPTIONS=-c default_transaction_read_only=on -c lock_timeout=5000",
               DB, "pg_dump", "-U", "peachtalk_admin", "-d", "peachtalk", "-Fc",
               output=dump)
    with (release / "database.dump").open("rb") as dump:
        digest = hashlib.file_digest(dump, "sha256").hexdigest()
    (release / "database.dump.sha256").write_text(digest + "  database.dump\n")
    with (release / "database.dump").open("rb") as dump:
        result = subprocess.run(["sudo", "-n", "docker", "exec", "-i", DB,
                                 "pg_restore", "-l"], stdin=dump,
                                stdout=subprocess.DEVNULL, stderr=subprocess.PIPE)
    if result.returncode:
        raise RuntimeError("백업 목록 검증 실패")
    # 다른 경로로 배포가 진행되었거나 설정이 바뀌었으면 중단한다.
    if inspect(BACKEND)["Id"] != current["Id"] or history() != before:
        raise ValueError("백업 중 운영 컨테이너 또는 마이그레이션 이력 변경")
    if compose_file.read_bytes() != original:
        raise ValueError("백업 중 운영 Compose 변경")
    if env_file.read_bytes() != env_original:
        raise ValueError("백업 중 이미지/설정 선택 파일 변경")
    if {name: inspect(name)["Id"] for name in OTHERS} != protected:
        raise ValueError("백업 중 보호 대상 컨테이너 변경")
    updated = image_compose(original.decode("utf-8"), image)
    metadata = compose_file.stat()
    if metadata.st_uid != os.getuid():
        raise ValueError("Compose 소유자 보존을 위해 소유자 계정으로 실행 필요")
    descriptor, temporary = tempfile.mkstemp(prefix=".backend-candidate-", dir=ROOT)
    try:
        with os.fdopen(descriptor, "w", encoding="utf-8", newline="") as file:
            file.write(updated)
        os.chmod(temporary, metadata.st_mode & 0o777)
        os.chown(temporary, metadata.st_uid, metadata.st_gid)
        candidate_command = ["sudo", "-n", "docker", "compose", "-p", "peachtalk-prod",
                             "--env-file", str(env_file), "-f", temporary]
        run(*candidate_command, "config", "--quiet")
        candidate_config = json.loads(run(*candidate_command, "config", "--format", "json"))
        if candidate_config["services"]["backend"]["image"] != image:
            raise ValueError("Compose의 배포 이미지 해석 불일치")
        os.replace(temporary, compose_file)
    finally:
        if os.path.exists(temporary):
            os.unlink(temporary)
    command = compose
    try:
        run(*command, "up", "-d", "--no-deps", "--no-build", "--pull", "never", "backend")
        for _ in range(60):
            if all(healthy(url) for url in HEALTH):
                break
            time.sleep(2)
        else:
            raise RuntimeError("배포 후 내부/외부 헬스 제한 시간 초과")
        after = history()
        check_history(expected, after, complete=True)
        if inspect(BACKEND)["Image"] != image:
            raise ValueError("실행 이미지 불일치")
        if {name: inspect(name)["Id"] for name in OTHERS} != protected:
            raise ValueError("DB/Redis/AI/Jenkins 컨테이너 변경 감지")
        save_json(release / "history-after.json", after)
        evidence.update(result="DEPLOY_PASSED", backup=str(release),
                        health="UP", database_version=expected[-1]["version"])
        save_json(release / "result.json", evidence)
    except Exception:
        save_json(release / "result.json", {"result": "DEPLOY_FAILED",
                                           "backup": str(release)})
        raise RuntimeError(f"배포 실패. DB 자동 복원 없이 확인 필요. 백업 {release}") from None
    return evidence


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("image")
    parser.add_argument("sha")
    parser.add_argument("mode", choices=["check", "deploy"], default="check", nargs="?")
    args = parser.parse_args()
    try:
        print(json.dumps(deploy(args.image, args.sha, args.mode), ensure_ascii=False))
    except Exception as error:
        raise SystemExit(str(error)) from None


if __name__ == "__main__":
    main()
