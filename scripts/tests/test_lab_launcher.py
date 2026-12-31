import shutil
import subprocess
import unittest
from pathlib import Path
from tempfile import TemporaryDirectory


class LabLauncherTest(unittest.TestCase):
    def launch(self, *args):
        with TemporaryDirectory() as tmp:
            root = Path(tmp)
            source = Path(__file__).resolve().parents[2] / "tools/beid-lab-cli/scripts"
            scripts = root / "tool/scripts"
            scripts.mkdir(parents=True)
            for name in ("run.sh", "bundle.sh"):
                shutil.copy(source / name, scripts)
            for name, body in (
                ("swift", "pwd"),
                ("codesign", "exit 0"),
                ("tool/beid-lab-cli", "echo launched"),
            ):
                stub = root / name
                stub.write_text("#!/bin/bash\n" + body + "\n")
                stub.chmod(0o755)
            return subprocess.run(
                [scripts / "run.sh", *args], cwd=root, capture_output=True, text=True,
                env={"PATH": f"{root}:/bin:/usr/bin", "APP_DIR": "relative dir"},
            )

    def test_relative_app_dir_launches_from_another_directory(self):
        result = self.launch()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(result.stdout.strip(), "launched")

    def test_skip_build_conflicts_with_build_only(self):
        self.assertNotEqual(self.launch("--skip-build", "--build-only").returncode, 0)

    def test_build_only_does_not_launch(self):
        result = self.launch("--build-only")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(result.stdout, "")
