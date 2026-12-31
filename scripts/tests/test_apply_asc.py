import subprocess
import unittest
from pathlib import Path
from tempfile import TemporaryDirectory


class ApplyAscTest(unittest.TestCase):
    def invoke(self, *args):
        with TemporaryDirectory() as tmp:
            stub = Path(tmp) / "asc"
            stub.write_text('#!/bin/bash\necho called >> calls\necho "{}"\n')
            stub.chmod(0o755)
            script = Path(__file__).resolve().parents[2] / "docs/app-store/apply-asc.sh"
            result = subprocess.run(
                ["/bin/bash", script, *args], cwd=tmp, capture_output=True,
                env={"PATH": f"{tmp}:/bin:/usr/bin:/opt/homebrew/bin:/usr/local/bin"},
            )
            self.assertFalse((Path(tmp) / "calls").exists(), "asc called")
            return result

    def test_rejects_typo_and_extra_arguments_before_writing(self):
        for args in [("--dryrun",), ("--dry-run", "extra")]:
            with self.subTest(args=args):
                self.assertNotEqual(self.invoke(*args).returncode, 0)

    def test_dry_run_previews_all_six_steps(self):
        result = self.invoke("--dry-run")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(len(result.stdout.splitlines()), 6)
