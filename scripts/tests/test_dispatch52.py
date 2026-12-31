import subprocess
import tempfile
import unittest
from pathlib import Path


class ScriptTests(unittest.TestCase):

    def test_no_apk_directory_needed(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            script = root / "dispatch.sh"
            script.write_bytes(Path("android/tools/dispatch52-persistence.sh").read_bytes())
            adb = root / "adb"
            adb.write_text('#!/bin/sh\necho "$@" >> "$TMPDIR/calls"\necho unknown\n')
            adb.chmod(0o755)
            result = subprocess.run(["bash", script, "fake"], capture_output=True,
                                    env={"PATH": f"{tmp}:/usr/bin:/bin", "TMPDIR": tmp})
            self.assertNotEqual(result.returncode, 0)
            self.assertEqual((root / "calls").read_text().splitlines()[0], "-s fake emu avd name")
