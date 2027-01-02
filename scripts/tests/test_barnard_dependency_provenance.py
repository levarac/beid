import subprocess
import tempfile
import unittest
from pathlib import Path


class ScriptTests(unittest.TestCase):

    def test_selection_reasons(self):
        with tempfile.TemporaryDirectory() as tmp:
            build = Path(tmp) / "build.gradle.kts"
            build.write_text('implementation("org.levarac:barnard:0.3.0")')
            log = Path(tmp) / "insight"
            for reason, expected in (("By constraint", 0), ("Forced", 1)):
                log.write_text("> Task :app:dependencyInsight\norg.levarac:barnard:0.3.0\n"
                               f"   Selection reasons:\n      - {reason}\n"
                               "org.levarac:barnard:0.3.0\n\\--- debugRuntimeClasspath\n"
                               "example:barnard-helper:1.0\n   Selection reasons:\n      - Forced\n")
                result = subprocess.run([
                    "python3", "scripts/check_barnard_dependency_provenance.py",
                    "--build-gradle", build, "--root-build-gradle", build,
                    "--settings-gradle", build, "--dependency-insight-log", log,
                ], text=True, capture_output=True)
                self.assertEqual(result.returncode, expected, result.stdout + result.stderr)
                if expected:
                    self.assertIn("resolution is forced", result.stderr)
