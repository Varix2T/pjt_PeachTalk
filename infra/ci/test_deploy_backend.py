import importlib.util
import copy
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
import zipfile

spec = importlib.util.spec_from_file_location("deploy_backend", Path(__file__).with_name("deploy_backend.py"))
module = importlib.util.module_from_spec(spec)
spec.loader.exec_module(module)


class MigrationChecks(unittest.TestCase):
    def setUp(self):
        self.expected = [
            {"version": "1", "script": "V1__first.sql", "checksum": 123},
            {"version": "2", "script": "V2__next.sql", "checksum": 456},
        ]
        self.rows = [{"version": "1", "script": "V1__first.sql",
                      "checksum": 123, "success": True, "type": "SQL"}]

    def test_pending_is_allowed_only_before_deployment(self):
        self.assertEqual(module.check_history(self.expected, self.rows), ["2"])
        with self.assertRaises(ValueError):
            module.check_history(self.expected, self.rows, complete=True)

    def test_complete_history_passes(self):
        self.rows.append(dict(self.expected[1], success=True, type="SQL"))
        self.assertEqual(module.check_history(self.expected, self.rows, complete=True), [])

    def test_failed_changed_unknown_and_empty_histories_stop(self):
        for field, value in (("success", False), ("checksum", 999),
                             ("version", "3"), ("script", "V1__changed.sql"),
                             ("type", "BASELINE")):
            rows = copy.deepcopy(self.rows)
            rows[0][field] = value
            with self.subTest(field=field), self.assertRaises(ValueError):
                module.check_history(self.expected, rows)
        with self.assertRaises(ValueError):
            module.check_history(self.expected, [])

    def test_out_of_order_pending_migration_stops(self):
        rows = [dict(self.expected[1], success=True, type="SQL")]
        with self.assertRaises(ValueError):
            module.check_history(self.expected, rows)

    def test_manifest_checksum_normalizes_bom_and_line_endings(self):
        with tempfile.TemporaryDirectory() as folder:
            results = []
            for index, sql in enumerate((b"SELECT 1;\nSELECT 2;\n",
                                         b"\xef\xbb\xbfSELECT 1;\r\nSELECT 2;\r\n")):
                jar = Path(folder) / f"{index}.jar"
                with zipfile.ZipFile(jar, "w") as archive:
                    archive.writestr("BOOT-INF/classes/db/migration/V1__first.sql", sql)
                results.append(module.migrations(jar)[0]["checksum"])
            self.assertEqual(results[0], results[1])

    def test_unsupported_repeatable_migration_stops(self):
        with tempfile.TemporaryDirectory() as folder:
            jar = Path(folder) / "app.jar"
            with zipfile.ZipFile(jar, "w") as archive:
                archive.writestr("BOOT-INF/classes/db/migration/R__repeat.sql", "SELECT 1;")
            with self.assertRaises(ValueError):
                module.migrations(jar)

    def test_check_mode_never_runs_backup_or_compose_up(self):
        current = {"Id": "backend-old", "Config": {"Labels": {
            "com.docker.compose.project.config_files": str(module.ROOT / "compose.prod.yaml"),
            "com.docker.compose.project.environment_file": str(module.ROOT / "images.env")}}}
        info = {"Id": "sha256:" + "a"*64, "Config": {"Labels": {
            "org.opencontainers.image.revision": "b"*40}}}
        commands = []
        def fake_docker(*args, **kwargs):
            commands.append(args)
            if args[:2] == ("image", "inspect"):
                import json
                return json.dumps([info])
            if args[0] == "create":
                return "candidate"
            return ""
        with patch.object(module, "docker", side_effect=fake_docker), \
             patch.object(module, "inspect", side_effect=lambda name: current if name == module.BACKEND else {"Id": name}), \
             patch.object(module.Path, "is_file", return_value=True), \
             patch.object(module, "run", return_value=""), \
             patch.object(module, "migrations", return_value=self.expected), \
             patch.object(module.Path, "read_text", return_value="services:\n  backend:\n    image: old\n"), \
             patch.object(module, "history", return_value=self.rows), \
             patch.object(module, "healthy", return_value=True):
            result = module.deploy_locked("sha256:" + "a"*64, "b"*40, "check")
        self.assertEqual(result["result"], "CHECK_PASSED")
        self.assertFalse(any("pg_dump" in cmd or "up" in cmd for cmd in commands))
        self.assertIn(("rm", "candidate"), commands)


    def test_compose_changes_only_backend_image(self):
        original = ("services:\n  redis:\n    image: redis@sha256:old\n"
                    "  backend:\n    ports:\n      - '127.0.0.1:18080:8080'\n"
                    "    image: old\n    secrets:\n      - backend_settings\n"
                    "networks:\n  data:\n    internal: true\n")
        self.assertEqual(module.image_compose(original, "sha256:new"),
                         original.replace("    image: old\n", "    image: sha256:new\n"))
        with self.assertRaises(ValueError):
            module.image_compose("services:\n  backend:\n    build: .\n", "sha256:new")

    def test_gitkeep_does_not_hide_versioned_migrations(self):
        with tempfile.TemporaryDirectory() as folder:
            jar = Path(folder) / "app.jar"
            with zipfile.ZipFile(jar, "w") as archive:
                archive.writestr("BOOT-INF/classes/db/migration/.gitkeep", "")
                archive.writestr("BOOT-INF/classes/db/migration/V1__first.sql", "SELECT 1;")
            self.assertEqual(module.migrations(jar)[0]["version"], "1")


    @unittest.skipUnless(hasattr(__import__("os"), "getuid"), "Linux 배포 파일 권한 시험")
    def test_deploy_uses_backup_and_rejects_missing_post_migration_without_rollback(self):
        import json
        from types import SimpleNamespace
        for apply_migration in (True, False):
            with self.subTest(apply_migration=apply_migration), tempfile.TemporaryDirectory() as folder:
                root = Path(folder) / "services"
                backups = Path(folder) / "backups"
                root.mkdir()
                backups.mkdir()
                compose = root / "compose.prod.yaml"
                original = "services:\n  backend:\n    image: old\n  redis:\n    image: unchanged\n"
                compose.write_text(original)
                (root / "images.env").write_text("AI_IMAGE=unchanged\n")
                state = {"up": False}
                calls = []
                image = "sha256:" + "a"*64
                sha = "b"*40
                def fake_inspect(name):
                    if name != module.BACKEND:
                        return {"Id": name}
                    return {"Id": "new" if state["up"] else "old",
                            "Image": image if state["up"] else "old",
                            "Config": {"Labels": {
                                "com.docker.compose.project.config_files": str(compose),
                                "com.docker.compose.project.environment_file": str(root / "images.env")}}}
                def fake_run(*args, **kwargs):
                    calls.append(args)
                    if "up" in args:
                        state["up"] = True
                    if "--format" in args:
                        return json.dumps({"services": {"backend": {"image": image}}})
                    return ""
                def fake_docker(*args, output=None):
                    calls.append(args)
                    if args[:2] == ("image", "inspect"):
                        return json.dumps([{"Id": image, "Config": {"Labels": {
                            "org.opencontainers.image.revision": sha}}}])
                    if args[0] == "create":
                        return "candidate"
                    if output is not None:
                        output.write(b"isolated-fixture-backup")
                    return ""
                complete = self.rows + [dict(self.expected[1], success=True, type="SQL")]
                with patch.object(module, "ROOT", root), patch.object(module, "BACKUPS", backups), \
                     patch.object(module, "inspect", side_effect=fake_inspect), \
                     patch.object(module, "run", side_effect=fake_run), \
                     patch.object(module, "docker", side_effect=fake_docker), \
                     patch.object(module, "migrations", return_value=self.expected), \
                     patch.object(module, "history", side_effect=lambda: complete if state["up"] and apply_migration else self.rows), \
                     patch.object(module, "healthy", return_value=True), \
                     patch.object(module.subprocess, "run", return_value=SimpleNamespace(returncode=0)):
                    if apply_migration:
                        result = module.deploy_locked(image, sha, "deploy")
                        self.assertEqual(result["result"], "DEPLOY_PASSED")
                    else:
                        with self.assertRaises(RuntimeError):
                            module.deploy_locked(image, sha, "deploy")
                self.assertEqual(compose.read_text(), original.replace("image: old", "image: " + image))
                self.assertEqual(len([cmd for cmd in calls if "up" in cmd]), 1)
                self.assertFalse(any("clean" in cmd or "down" in cmd or "pg_restore" in cmd for cmd in calls))
                release = next(backups.iterdir())
                self.assertTrue((release / "database.dump.sha256").is_file())
                self.assertEqual((release / "compose.prod.yaml").read_text(), original)


if __name__ == "__main__":
    unittest.main()
