"""Tests for scripts/check_barnard_version_sync.py (beid#476).

`RepositoryTest` runs the check on this repository, which is how it runs in the
"Repository sanity" job. No test needs the network.
"""
import contextlib
import importlib.util
import io
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

REPO_ROOT = Path(__file__).resolve().parents[2]
CHECKER = REPO_ROOT / "scripts" / "check_barnard_version_sync.py"

spec = importlib.util.spec_from_file_location("check_barnard_version_sync", CHECKER)
checker = importlib.util.module_from_spec(spec)
sys.modules[spec.name] = checker
spec.loader.exec_module(checker)

GRADLE = "android/app/build.gradle.kts"
README = "android/README.md"
RESOLVED = "ios/Beid.xcodeproj/project.xcworkspace/xcshareddata/swiftpm/Package.resolved"
SWIFTPM = "tools/beid-lab-cli/Package.swift"


class RepositoryTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.files = checker.read_tree(REPO_ROOT)
        cls.declarations, cls.failures = checker.check(cls.files)

    def failures_with(self, path, text):
        return checker.check({**self.files, path: text})[1]

    def test_every_declaration_agrees(self):
        self.assertEqual([], self.failures, "\n" + "\n".join(self.failures))

    def test_the_scan_reaches_the_known_places(self):
        """The script has no list of its own, so show here that it is not blind."""
        self.assertLessEqual({
            (GRADLE, "version"),
            (README, "version"),
            ("ios/project.yml", "version"),
            ("ios/Beid.xcodeproj/project.pbxproj", "version"),
            (RESOLVED, "version"),
            (RESOLVED, "revision"),
            (SWIFTPM, "version"),
            ("tools/beid-lab-cli/Sources/beid-lab-cli/main.swift", "version"),
            ("tools/beid-lab-cli/Package.resolved", "version"),
            ("tools/beid-lab-cli/Package.resolved", "revision"),
        }, {(d.path, d.field) for d in self.declarations})

    def test_changing_any_single_declaration_names_its_place(self):
        for declaration in self.declarations:
            path, line, _, field, value = declaration
            with self.subTest(path=path, field=field):
                other = "99.98.97" if field == "version" else "0" * 40
                lines = self.files[path].splitlines(keepends=True)
                lines[line - 1] = lines[line - 1].replace(value, other)
                found = self.failures_with(path, "".join(lines))
                named = [f for f in found if f.startswith(f"{path}:{line}: ") and other in f]
                self.assertEqual(1, len(named), found)
                if field == "version":
                    self.assertEqual(named, found)

    def test_a_declaration_in_a_new_document_is_checked(self):
        for text in (
            '`implementation("org.levarac:barnard:0.0.1")`\n',
            '.package(url: "https://github.com/levarac/barnard.git", exact: "0.0.1")\n',
        ):
            with self.subTest(text=text):
                found = self.failures_with("some/new/place.md", text)
                self.assertEqual(1, len(found), found)
                self.assertTrue(found[0].startswith("some/new/place.md:1: "), found)

    def test_a_version_in_a_sentence_is_not_checked(self):
        self.assertEqual([], self.failures_with("some/new/place.md", "Barnard 0.0.1 was old.\n"))

    def test_a_pin_that_is_not_exact_is_an_error(self):
        for path, exact, loose in (
            (SWIFTPM, "exact:", "from:"),
            ("ios/project.yml", "exactVersion:", "from:"),
            ("ios/Beid.xcodeproj/project.pbxproj", "exactVersion;", "upToNextMajorVersion;"),
        ):
            with self.subTest(path=path):
                found = self.failures_with(path, self.files[path].replace(exact, loose))
                self.assertTrue(any(f.startswith(path) and "no exact version" in f
                                    for f in found), found)

    def test_comments_and_other_packages_do_not_count(self):
        for path, old, new in (
            ("ios/project.yml", "    exactVersion: ", "    # exactVersion: 0.0.1\n    exactVersion: "),
            ("tools/beid-lab-cli/Sources/beid-lab-cli/main.swift", "import Foundation\n",
             'import Foundation\n// "barnard": .string("0.0.1")\n'),
            (SWIFTPM, "  dependencies: [\n", '  dependencies: [\n    .package('
             'url: "https://github.com/levarac/barnard-tools.git", exact: "0.0.1"),\n'),
        ):
            with self.subTest(path=path):
                text = self.files[path].replace(old, new, 1)
                self.assertNotEqual(self.files[path], text)
                self.assertEqual([], self.failures_with(path, text))

    def test_a_comment_after_the_xcodegen_key_is_allowed(self):
        path = "ios/project.yml"
        text = self.files[path].replace("  Barnard:\n", "  Barnard: # SDK\n", 1)
        self.assertNotEqual(self.files[path], text)
        self.assertEqual([], self.failures_with(path, text))

    def test_a_kind_that_is_no_longer_found_is_an_error(self):
        found = self.failures_with(GRADLE, "implementation(libs.barnard)\n")
        self.assertEqual(1, len(found), found)
        self.assertIn("no Gradle dependency for Barnard found", found[0])


class CommandTest(unittest.TestCase):
    def run_main(self, *arguments, files=None, **tag):
        output = io.StringIO()
        files = files or checker.read_tree(REPO_ROOT)
        with mock.patch.object(sys, "argv", ["check", *arguments]), \
                mock.patch.object(checker, "read_tree", return_value=files), \
                mock.patch.object(checker, "tag_commit", **tag) as tag_commit, \
                contextlib.redirect_stdout(output), contextlib.redirect_stderr(output):
            return checker.main(), output.getvalue(), tag_commit.called

    def test_the_tag_is_read_only_on_request(self):
        code, _, asked = self.run_main()
        self.assertEqual((0, False), (code, asked))

    def test_a_disagreement_exits_1(self):
        files = checker.read_tree(REPO_ROOT)
        files[README] = "org.levarac:barnard:0.0.1\n"
        code, output, _ = self.run_main(files=files)
        self.assertEqual(1, code)
        self.assertIn(f"{README}:1: ", output)

    def test_a_matching_tag_exits_0(self):
        revision = next(d.value for d in checker.check(checker.read_tree(REPO_ROOT))[0]
                        if d.field == "revision")
        code, output, asked = self.run_main("--verify-tag", return_value=revision)
        self.assertEqual((0, True), (code, asked), output)

    def test_a_moved_tag_exits_1(self):
        code, output, _ = self.run_main("--verify-tag", return_value="0" * 40)
        self.assertEqual(1, code)
        self.assertIn(f"{RESOLVED}:", output)

    def test_an_unreadable_tag_exits_1(self):
        error = subprocess.CalledProcessError(128, "git")
        code, output, _ = self.run_main("--verify-tag", side_effect=error)
        self.assertEqual(1, code)
        self.assertIn("cannot read tag", output)

    def test_an_annotated_tag_is_read_as_its_commit(self):
        with tempfile.TemporaryDirectory() as repository:
            def git(*arguments):
                return subprocess.run(
                    ["git", "-C", repository, "-c", "user.name=test",
                     "-c", "user.email=test@example.test", "-c", "commit.gpgsign=false",
                     "-c", "tag.gpgsign=false", *arguments],
                    capture_output=True, text=True, check=True).stdout.strip()

            git("init", "--quiet")
            git("commit", "--quiet", "--allow-empty", "-m", "one")
            git("tag", "-a", "v1.2.3", "-m", "release")
            self.assertNotEqual(git("rev-parse", "HEAD"), git("rev-parse", "v1.2.3"))
            self.assertEqual(git("rev-parse", "HEAD"), checker.tag_commit(repository, "1.2.3"))


if __name__ == "__main__":
    unittest.main()
