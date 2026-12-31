"""Exercise the Cloud hooks with local commits and synthetic processed apps."""

import hashlib
import os
import plistlib
import re
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

import yaml

from scripts.tests.test_what_to_test_publication_wiring import (
    RELEASE_TEXT, make_checkout, shell_for,
)

ROOT = Path(__file__).resolve().parents[2]
IOS = ROOT / "ios"
ORIGIN = "https://diagnostics.levarac.org"
TOKEN = "BeidDiagnosticsWriteToken"
SOURCE = "BeidDiagnosticsSourceSHA"
BUNDLE = "org.levarac.beid"
MARKER = "ab" * 32
TOOL = Path("scripts/ios_diagnostics.py")
INCLUDE = "DiagnosticsCI.xcconfig"


class ProjectSettingsTest(unittest.TestCase):
    def test_only_beid_release_maps_diagnostics_and_keeps_substitutions(self):
        spec = yaml.safe_load((IOS / "project.yml").read_text())
        target = spec["targets"]["Beid"]
        settings = target["settings"]["configs"]["Release"]
        plist = plistlib.loads((IOS / "Beid/App/Info.plist").read_bytes())
        for key, suffix in [("BeidDiagnosticsOrigin", "ORIGIN"), (TOKEN, "WRITE_TOKEN"),
                            (SOURCE, "SOURCE_SHA")]:
            name = "BEID_DIAGNOSTICS_" + suffix
            self.assertTrue(target["info"]["properties"][key] == plist[key] == f"$({name})")
            self.assertTrue(name in settings)
            self.assertEqual(len(re.findall(rf"(?m)^\s*{name}:", (IOS / "project.yml").read_text())), 1)
        self.assertTrue(settings["BEID_DIAGNOSTICS_ORIGIN"] == ORIGIN)
        self.assertTrue(re.fullmatch("[0-9a-f]{64}", settings["BEID_DIAGNOSTICS_WRITE_TOKEN"]) is not None)
        self.assertTrue(settings["BEID_DIAGNOSTICS_SOURCE_SHA"] == "$(BEID_DIAGNOSTICS_CI_SHA)")
        self.assertTrue('#include? "DiagnosticsCI.xcconfig"' in (IOS / "Version.xcconfig").read_text())
        self.assertIn("/ios/" + INCLUDE, (ROOT / ".gitignore").read_text().splitlines())

        project = (IOS / "Beid.xcodeproj/project.pbxproj").read_text()
        blocks = re.findall(r"isa = XCBuildConfiguration;(.+?)\n\t\t};", project, re.S)
        self.assertGreater(len(blocks), 2)
        matched = 0
        for block in blocks:
            release = ("PRODUCT_BUNDLE_IDENTIFIER = org.levarac.beid;" in block
                       and "name = Release;" in block)
            matched += release
            for key, value in settings.items():
                if key.startswith("BEID_DIAGNOSTICS_"):
                    assignment = re.search(rf'(?m)^\s*{key} = "?([^";]+)"?;', block)
                    self.assertEqual(bool(assignment), release)
                    if release:
                        self.assertTrue(assignment[1] == value)
        self.assertEqual(matched, 1)
        self.assertTrue("showEnvVarsInLog = 0;" in project)
        self.assertFalse("path = DiagnosticsCI.xcconfig;" in project)

    def test_git_height_survives_plist_regeneration(self):
        script = (IOS / "ci_scripts/ci_post_clone.sh").read_text()
        invocation = '"$CI_PRIMARY_REPOSITORY_PATH/scripts/xcodegen_generate_checked.sh"'
        lines = [line.strip() for line in script.splitlines()]
        self.assertIn(invocation, lines)
        for command in ("Set", "Add"):
            write = next(i for i, line in enumerate(lines)
                         if f'PlistBuddy -c "{command} :BeidGitHeight ' in line)
            self.assertLess(lines.index(invocation), write)


class CloudTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = make_checkout(Path(tmp.name), release=True)
        self.ios = self.root / "ios"
        self.include = self.ios / INCLUDE
        self.archive = self.root / "Build.xcarchive"
        self.apps = self.archive / "Products/Applications"
        self.app = self.apps / "Renamed.app"
        self.app.mkdir(parents=True)
        self.plist = self.app / "Info.plist"
        if (ROOT / TOOL).exists():
            shutil.copy2(ROOT / TOOL, self.root / TOOL)
        spec = ("targets:\n  Beid:\n    settings:\n      configs:\n        Release:\n"
                f'          BEID_DIAGNOSTICS_WRITE_TOKEN: "{MARKER}"\n')
        (self.ios / "project.yml").write_text(spec)
        self.git("init", "-q")
        self.git("add", "ios/project.yml")
        self.git("-c", "user.name=Test", "-c", "user.email=test@example.invalid",
                 "-c", "commit.gpgsign=false", "commit", "-qm", "fixture")
        self.sha = self.git("rev-parse", "HEAD")
        self.values = dict(CFBundleIdentifier=BUNDLE, CFBundleVersion="318",
                           BeidDiagnosticsOrigin=ORIGIN, BeidDiagnosticsWriteToken=MARKER,
                           BeidDiagnosticsSourceSHA=self.sha)
        self.ci = dict(PATH=os.environ["PATH"], HOME=str(self.root),
                       CI_BRANCH="release/1.1.0", CI_COMMIT=self.sha, CI_XCODE_CLOUD="TRUE",
                       CI_XCODEBUILD_ACTION="archive", CI_PRIMARY_REPOSITORY_PATH=str(self.root),
                       CI_ARCHIVE_PATH=str(self.archive))

    def git(self, *args):
        return subprocess.check_output(["git", *args], cwd=self.root, text=True).strip()

    def run_script(self, command, **changes):
        result = subprocess.run(command, cwd=self.root, env={**self.ci, **changes},
                                text=True, capture_output=True)
        for value in (MARKER, "cd" * 32, MARKER.upper(), "untrusted-field"):
            self.assertFalse(value in result.stdout + result.stderr, "diagnostic value leaked")
        self.assertFalse("Traceback" in result.stderr)
        return result

    def hook(self, **changes):
        script = self.ios / "ci_scripts/ci_post_xcodebuild.sh"
        return self.run_script([shell_for(script), str(script)], **changes)

    def rejected(self, **changes):
        result = self.hook(**changes)
        self.assertNotEqual(result.returncode, 0)
        self.assertFalse("sha256" in result.stdout.lower())

    def test_processed_xml_and_binary_and_export(self):
        other = self.apps / "Other.app"
        other.mkdir()
        (other / "Info.plist").write_bytes(plistlib.dumps({"CFBundleIdentifier": "other"}))
        expected = hashlib.sha256(MARKER.encode("ascii")).hexdigest()
        for fmt in (plistlib.FMT_XML, plistlib.FMT_BINARY):
            data = plistlib.dumps(self.values, fmt=fmt)
            self.plist.write_bytes(data)
            result = self.hook()
            self.assertEqual(result.returncode, 0)
            self.assertIn(f"sha256={expected} build=318 source={self.sha}", result.stdout)
            self.assertTrue(data == self.plist.read_bytes())
        result = self.run_script(["python3", str(TOOL), "verify", self.sha, str(self.apps)])
        self.assertEqual(result.returncode, 0)
        self.assertIn(expected, result.stdout)

    def test_rejects_missing_invalid_and_unresolved_fields(self):
        for key, bad in {
            "BeidDiagnosticsOrigin": [None, "", "$(ORIGIN)", ORIGIN + "/", "https://other.invalid"],
            TOKEN: [None, "", "$(TOKEN)", "cd" * 32, MARKER.upper(), MARKER[:-1], 123],
            SOURCE: [None, "", "$(SHA)", "b" * 40, self.sha[:-1], "A" * 40],
            "CFBundleVersion": [None, "", " ", "$(VERSION)", "untrusted-field", 318],
        }.items():
            for index, value in enumerate(bad):
                with self.subTest(key=key, case=index):
                    fields = self.values.copy()
                    if value is None:
                        del fields[key]
                    else:
                        fields[key] = value
                    self.plist.write_bytes(plistlib.dumps(fields))
                    self.rejected()

    def test_missing_or_ambiguous_application(self):
        self.rejected()
        self.plist.write_bytes(b"untrusted-field")
        self.rejected()
        self.plist.write_bytes(plistlib.dumps(dict(self.values, CFBundleIdentifier="other")))
        self.rejected()
        self.plist.write_bytes(plistlib.dumps(self.values))
        shutil.copytree(self.app, self.apps / "Second.app")
        self.rejected()

    def test_no_early_success_without_archive_or_checkout(self):
        self.app.rmdir()
        self.rejected()
        self.rejected(CI_PRIMARY_REPOSITORY_PATH="")
        self.rejected(CI_ARCHIVE_PATH="")
        self.rejected(CI_ARCHIVE_PATH=str(self.root / "missing"))
        self.app.mkdir()
        self.plist.write_bytes(plistlib.dumps(self.values))
        self.rejected(CI_XCODEBUILD_ACTION="")
        self.rejected(CI_XCODEBUILD_ACTION="", CI_ARCHIVE_PATH="",
                      CI_APP_STORE_SIGNED_APP_PATH=str(self.root))
        self.rejected(CI_XCODEBUILD_ACTION="", CI_ARCHIVE_PATH="", CI_WORKFLOW="Release Build")
        self.rejected(CI_BRANCH="", CI_WORKFLOW="Release Build")
        self.rejected(CI_BRANCH="", CI_GIT_REF="refs/heads/release/1.1.0")
        self.assertEqual(self.hook(CI_XCODEBUILD_EXIT_CODE="65").returncode, 65)

    def test_non_archive_and_unrelated_workflows(self):
        for overrides in (dict(CI_BRANCH="main"), dict(CI_XCODE_SCHEME="BeidLab"),
                          dict(CI_XCODEBUILD_ACTION="test-without-building",
                               CI_PRIMARY_REPOSITORY_PATH=""), dict(CI_XCODEBUILD_ACTION="build")):
            self.assertEqual(self.hook(**overrides).returncode, 0)

    def test_marketing_notes_only_after_success(self):
        signed = dict(CI_APP_STORE_SIGNED_APP_PATH=str(self.root))
        notes = self.ios / "TestFlight/WhatToTest.en-US.txt"
        self.rejected(**signed)
        self.assertFalse(notes.exists())
        self.plist.write_bytes(plistlib.dumps(self.values))
        self.assertEqual(self.hook(**signed).returncode, 0)
        self.assertEqual(notes.read_text().strip(), RELEASE_TEXT)

    def test_marker_comes_from_commit_not_dirty_worktree(self):
        spec = self.ios / "project.yml"
        spec.write_text(spec.read_text().replace(MARKER, "cd" * 32))
        self.plist.write_bytes(plistlib.dumps({**self.values, TOKEN: "cd" * 32}))
        self.rejected()

    def clone_step(self, **changes):
        script = IOS / "ci_scripts/ci_post_clone.sh"
        body = script.read_text().split("# --- beid#491", 1)[0]
        return self.run_script([shell_for(script), "-c", body], CI_ARCHIVE_PATH="", **changes)

    def test_checkout_binding_and_stale_include(self):
        self.plist.write_bytes(plistlib.dumps(self.values))
        for sha in ("", self.sha[:-1], "A" * 40, "0" * 40, self.sha + "\n"):
            self.rejected(CI_COMMIT=sha)
            self.include.write_text("stale")
            self.assertNotEqual(self.clone_step(CI_COMMIT=sha).returncode, 0)
            self.assertFalse(self.include.exists())
        self.plist.write_bytes(plistlib.dumps({**self.values, SOURCE: "0" * 40}))
        self.rejected(CI_COMMIT="0" * 40)
        self.include.write_text("stale")
        self.assertEqual(self.clone_step().returncode, 0)
        self.assertEqual(self.include.read_text(), f"BEID_DIAGNOSTICS_CI_SHA = {self.sha}\n")
        self.assertEqual(self.clone_step(CI_BRANCH="main", CI_COMMIT="").returncode, 0)
        self.assertFalse(self.include.exists())

    def test_stale_local_release_is_refused_before_gradle(self):
        phase = yaml.safe_load((IOS / "project.yml").read_text())["targets"]["Beid"]["preBuildScripts"][0]
        snippet = phase["script"].split("# Hosted Debug", 1)[0]
        self.include.write_text(f"BEID_DIAGNOSTICS_CI_SHA = {self.sha}\n")
        args = ["/bin/sh", "-c", snippet]
        common = dict(SRCROOT=str(self.ios), BEID_DIAGNOSTICS_SOURCE_SHA=self.sha)
        for overrides in (dict(CI_XCODE_CLOUD=""), dict(CI_BRANCH="main"), dict(CI_COMMIT="0" * 40)):
            self.assertNotEqual(self.run_script(args, CONFIGURATION="Release", **common,
                                                **overrides).returncode, 0)
        self.assertEqual(self.run_script(args, CONFIGURATION="Debug", CI_XCODE_CLOUD="",
                                         **common).returncode, 0)
        self.assertEqual(self.run_script(args, CONFIGURATION="Release", **common).returncode, 0)
        self.include.unlink()
        for config in ("Debug", "Release"):
            self.assertEqual(self.run_script(args, CONFIGURATION=config, SRCROOT=str(self.ios),
                                             CI_XCODE_CLOUD="").returncode, 0)
