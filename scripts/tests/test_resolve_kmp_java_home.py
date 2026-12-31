import subprocess
import tempfile
import unittest
from pathlib import Path


class ScriptTests(unittest.TestCase):

    def test_initial_jdk_versions(self):
        with tempfile.TemporaryDirectory() as tmp:
            java = Path(tmp) / "bin/java"
            java.parent.mkdir()
            for version, code in (("17", 0), ("21", 0), ("21.0.3", 0), ("210", 1)):
                java.write_text(f"""#!/bin/sh
echo 'openjdk version "{version}"' >&2
""")
                java.chmod(0o755)
                result = subprocess.run(["sh", "scripts/resolve_kmp_java_home.sh"],
                                        env={"KMP_JAVA_HOME": tmp}, capture_output=True)
                self.assertEqual(result.returncode, code, version)
