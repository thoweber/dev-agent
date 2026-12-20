import os
import stat
import subprocess
import tempfile
import unittest
from pathlib import Path

SCRIPT_PATH = Path(__file__).resolve().parents[2] / "scripts" / "install.sh"


class TestInstallScript(unittest.TestCase):
    def test_dry_run_prints_plan_without_creating_dest(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            binary = root / "dev-agent-runner"
            binary.write_text("#!/bin/sh\necho ok\n", encoding="utf-8")
            dest = root / "bin"

            result = subprocess.run(
                ["bash", str(SCRIPT_PATH), "--source", str(binary), "--dest", str(dest), "--dry-run"],
                capture_output=True,
                text=True,
                check=False,
            )

            self.assertEqual(result.returncode, 0, result.stderr)
            self.assertIn("[dry-run]", result.stdout)
            self.assertFalse(dest.exists())

    def test_install_copies_binary_with_executable_mode(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            binary = root / "dev-agent-runner"
            binary.write_text("#!/bin/sh\necho ok\n", encoding="utf-8")
            dest = root / "custom-bin"
            env = dict(os.environ)
            env["PATH"] = f"{dest}:{env.get('PATH', '')}"

            result = subprocess.run(
                ["bash", str(SCRIPT_PATH), "--source", str(binary), "--dest", str(dest)],
                capture_output=True,
                text=True,
                env=env,
                check=False,
            )

            self.assertEqual(result.returncode, 0, result.stderr)
            installed = dest / "dev-agent"
            self.assertTrue(installed.is_file())
            mode = stat.S_IMODE(installed.stat().st_mode)
            self.assertEqual(mode, 0o755)
            self.assertIn("Installed dev-agent", result.stdout)

    def test_missing_source_exits_nonzero(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            missing = root / "does-not-exist"
            dest = root / "bin"

            result = subprocess.run(
                ["bash", str(SCRIPT_PATH), "--source", str(missing), "--dest", str(dest)],
                capture_output=True,
                text=True,
                check=False,
            )

            self.assertEqual(result.returncode, 1)
            self.assertIn("not found", result.stderr)
            self.assertFalse(dest.exists())

    def test_unknown_flag_exits_two(self):
        result = subprocess.run(
            ["bash", str(SCRIPT_PATH), "--unknown-flag"],
            capture_output=True,
            text=True,
            check=False,
        )

        self.assertEqual(result.returncode, 2)
        self.assertIn("Unknown option", result.stderr)

    def test_missing_value_for_source_or_dest_exits_two(self):
        for flag in ("--source", "--dest"):
            with self.subTest(flag=flag):
                result = subprocess.run(
                    ["bash", str(SCRIPT_PATH), flag],
                    capture_output=True,
                    text=True,
                    check=False,
                )
                self.assertEqual(result.returncode, 2)
                self.assertIn("requires a value", result.stderr)

    def test_dest_outside_path_emits_warning(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            binary = root / "dev-agent-runner"
            binary.write_text("#!/bin/sh\necho ok\n", encoding="utf-8")
            dest = root / "isolated-bin"
            env = dict(os.environ)
            env["PATH"] = "/usr/bin:/bin"

            result = subprocess.run(
                ["bash", str(SCRIPT_PATH), "--source", str(binary), "--dest", str(dest)],
                capture_output=True,
                text=True,
                env=env,
                check=False,
            )

            self.assertEqual(result.returncode, 0, result.stderr)
            self.assertIn("is not in PATH", result.stderr)

    def test_auto_detects_target_runner_and_wsl2_label(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            target = root / "target"
            target.mkdir()
            binary = target / "dev-agent-1.0.0-runner"
            binary.write_text("#!/bin/sh\necho ok\n", encoding="utf-8")
            dest = root / "bin"
            env = dict(os.environ)
            env["WSL_DISTRO_NAME"] = "Ubuntu-24.04"
            env["PATH"] = f"{dest}:{env.get('PATH', '')}"

            result = subprocess.run(
                ["bash", str(SCRIPT_PATH), "--dest", str(dest), "--dry-run"],
                cwd=root,
                capture_output=True,
                text=True,
                env=env,
                check=False,
            )

            self.assertEqual(result.returncode, 0, result.stderr)
            self.assertIn("dev-agent-1.0.0-runner", result.stdout)
            if os.uname().sysname != "Darwin":
                self.assertIn("WSL2 (Ubuntu-24.04)", result.stdout)

    def test_directory_at_command_path_exits_nonzero(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            binary = root / "dev-agent-runner"
            binary.write_text("#!/bin/sh\necho ok\n", encoding="utf-8")
            dest = root / "bin"
            (dest / "dev-agent").mkdir(parents=True)

            result = subprocess.run(
                ["bash", str(SCRIPT_PATH), "--source", str(binary), "--dest", str(dest)],
                capture_output=True,
                text=True,
                check=False,
            )

            self.assertEqual(result.returncode, 1)
            self.assertIn("is a directory", result.stderr)
            self.assertFalse((dest / "dev-agent" / "dev-agent-runner").exists())


if __name__ == "__main__":
    unittest.main()
