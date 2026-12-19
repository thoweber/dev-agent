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


if __name__ == "__main__":
    unittest.main()
