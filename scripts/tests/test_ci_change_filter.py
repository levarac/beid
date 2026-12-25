import json
import re
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

from scripts import ci_change_filter
from scripts.ci_change_filter import classify

LAB_CLI_EXEMPT = ("lint/baseline.template.json", "scripts/ios-ui-durations.json", "scripts/ios-ui-iphone-skips.txt")


class CIChangeFilterTests(unittest.TestCase):
    def test_ios_and_shared_build_inputs_do_not_reference_android_app_sources(self):
        # The independent-path exemption relies on this build-graph boundary.
        root = Path(__file__).resolve().parents[2]
        tracked = subprocess.check_output(["git", "ls-files", "-z", "--", "ios", "shared", "scripts",
                                           "android", ".github/workflows/pr-ci-ios-macos.yml"], cwd=root)
        suffixes = (".gradle", ".gradle.kts", ".xcconfig", ".pbxproj", ".xcfilelist", ".sh",
                    "project.yml", "gradle.properties", "Package.swift")
        repo_path = re.compile(r"(?:android/|(?:\.\./)+)app/src(?:/|[\s'\"),]|$)")
        offenders = []
        for raw in tracked.decode().split("\0"):
            if not raw:
                continue
            relevant = (raw.startswith(("ios/", "shared/")) and raw.endswith(suffixes)
                        or raw in ("android/build.gradle.kts", "android/settings.gradle.kts",
                                   "android/app/build.gradle.kts", ".github/workflows/pr-ci-ios-macos.yml")
                        or raw.startswith(("scripts/ios_", "scripts/xcodegen_", "scripts/resolve_kmp_"))
                        and raw.endswith((".py", ".sh")))
            if not relevant:
                continue
            contents = (root / raw).read_text()
            if repo_path.search(contents) or (raw.startswith("android/") and "/app/" not in raw
                                               and re.search(r"\bapp/src/", contents)):
                offenders.append(raw)
        self.assertEqual(offenders, [], "Reassess iOS classification and prior-result reuse for Android sources")

    def test_docs_only_skips_expensive_lanes_but_keeps_sanity(self):
        self.assertEqual(
            classify(["README.md", "docs/ci.md"]),
            {"android": False, "lint": False, "labcli": False, "sanity": True, "error": False, "ios": False},
        )

    def test_ios_full_mode_output_preserves_deferred_coverage(self):
        script = Path(__file__).resolve().parents[1] / "ci_change_filter.py"
        with tempfile.TemporaryDirectory() as folder:
            source = Path(folder) / "changes.json"
            full_paths = (
                "ios/BeidTests/ReportSubmissionOperatorIntegrationTests.swift",
                "ios/BeidTests/ProductionVenueBundleVerifierTests.swift",
                "ios/BeidTests/ReportProofLinkContainmentTests.swift",
                "ios/BeidTests/Support/ReportProofLinkTestSupport.swift",
                "ios/Beid/Sensing/VenueBundleVerification.swift",
                "ios/Beid/Persistence/ReportProofLinkStore.swift",
                "ios/Beid/Navigation/AppCoordinator.swift",
                "ios/Package.resolved",
                "shared/src/commonMain/kotlin/org/levarac/parallax/submission/Report.kt",
            )
            inputs = [({"files": [name]}, "true") for name in full_paths]
            inputs.extend([
                ({"files": ["ios/Beid/Views/WelcomeView.swift"]}, "false"),
                ({"files": ["ios/BeidUITests/WelcomeUITests.swift"]}, "false"),
                ({"files": [".github/workflows/pr-ci-ios-macos.yml"]}, "false"),
                ({"files": ["README.md"]}, "false"),
                ({"files": ["ios/BeidUITests/WelcomeUITests.swift"], "ios_force_run": True}, "true"),
                ({"files": ["ios/Beid/Views/../Sensing/Report.swift"]}, "true"),
                ({"files": []}, "true"),
                ({"error": "compare failed"}, "true"),
            ])
            for payload, expected in inputs:
                with self.subTest(payload=payload):
                    source.write_text(json.dumps(payload))
                    completed = subprocess.run([sys.executable, str(script), "--input", str(source)],
                                               check=True, capture_output=True, text=True)
                    outputs = dict(line.split("=", 1) for line in completed.stdout.splitlines())
                    self.assertEqual(outputs.get("ios_full"), expected)

    def test_android_change_runs_android_only(self):
        result = classify(["android/app/src/main/Foo.kt"])
        self.assertEqual(result["android"], True)
        self.assertEqual(result["lint"], False)
        self.assertEqual(result["sanity"], True)

    def test_android_app_build_inputs_run_ios(self):
        for path in (
            "android/app/build.gradle.kts",
            "android/app/build.gradle",
            "android/app/settings.gradle.kts",
            "android/app/settings.gradle",
            "android/app/gradle.properties",
            "android/app/proguard-rules.pro",
            "android/app/config/inputs.json",
            "android/app/config/custom.gradle.kts",
            "android/app/config/custom.gradle",
            "android/app/buildSrc/src/main/kotlin/Plugin.kt",
            "android/app/build-logic/src/main/kotlin/Plugin.kt",
            "android/app/src/main/custom.gradle.kts",
            "android/app/src/main/custom.gradle",
            "android/app/src/main/gradle.properties",
            "android/app/src/buildSrc/src/main/kotlin/Plugin.kt",
            "android/app/src/build-logic/src/main/kotlin/Plugin.kt",
        ):
            with self.subTest(path=path):
                self.assertTrue(classify([path])["ios"])

    def test_android_app_sources_and_resources_skip_ios(self):
        for path in (
            "android/app/src/main/kotlin/org/levarac/beid/MainActivity.kt",
            "android/app/src/main/AndroidManifest.xml",
            "android/app/src/main/res/values/strings.xml",
            "android/app/src/test/kotlin/PolicyTest.kt",
            "android/app/src/androidTest/kotlin/DeviceTest.kt",
        ):
            with self.subTest(path=path):
                self.assertFalse(classify([path])["ios"])

    def test_shared_change_runs_both_product_lanes(self):
        result = classify(["shared/src/commonMain/kotlin/Policy.kt"])
        self.assertEqual(result["android"], True)
        self.assertEqual(result["lint"], True)

    def test_venue_gap_fixtures_run_android_and_ios(self):
        for name in ("valid.venue-bundle.cbor", "valid.venue-handoff.cbor"):
            with self.subTest(name=name):
                self.assertEqual(
                    classify([f"ios/BeidTests/Fixtures/venue-bundle-conformance/{name}"]),
                    {"android": True, "lint": True, "labcli": False, "sanity": True, "error": False, "ios": True},
                )

    def test_the_shared_texts_run_android_and_ios(self):
        self.assertEqual(
            classify(["texts/SharedTexts.xcstrings"]),
            {"android": True, "lint": True, "labcli": False, "sanity": True, "error": False, "ios": True},
        )

    def test_venue_full_schedule_fixtures_run_android_and_ios(self):
        for name in ("full-schedule.venue-bundle.hex", "full-schedule.venue-handoff.hex"):
            with self.subTest(name=name):
                self.assertEqual(
                    classify([f"ios/BeidTests/Fixtures/venue-bundle-conformance/{name}"]),
                    {"android": True, "lint": True, "labcli": False, "sanity": True, "error": False, "ios": True},
                )

    def test_other_ios_paths_still_skip_android(self):
        for path in (
            "ios/Beid/Sensing/VenueBundleVerification.swift",
            "ios/BeidTests/Fixtures/other/valid.venue-bundle.cbor",
            "ios/BeidTests/Fixtures/venue-bundle-conformance-other/valid.venue-bundle.cbor",
        ):
            with self.subTest(path=path):
                self.assertEqual(
                    classify([path]),
                    {"android": False, "lint": True, "labcli": False, "sanity": True, "error": False, "ios": True},
                )

    def test_workflow_and_dependency_changes_run_everything(self):
        for path in [
            ".github/workflows/pr-ci.yml",
            "android/build.gradle.kts",
            "ios/Package.resolved",
            "gradle/libs.versions.toml",
        ]:
            result = classify([path])
            self.assertEqual(
                result,
                {"android": True, "lint": True, "labcli": True, "sanity": True, "error": False, "ios": True},
            )

    def test_mixed_paths_are_union_of_relevant_lanes(self):
        result = classify(["android/app/Foo.kt", "ios/Beid/App.swift"])
        self.assertEqual(result["android"], True)
        self.assertEqual(result["lint"], True)
        self.assertEqual(result["sanity"], True)

    def test_rename_and_deletion_use_paths_and_unknown_fails_closed(self):
        self.assertEqual(classify(["android/old.kt", "android/new.kt"])["android"], True)
        self.assertEqual(classify(["ios/removed.swift"])["lint"], True)
        self.assertEqual(classify(["new-product-area/config.toml"])["error"], True)

    def test_missing_or_empty_input_fails_closed(self):
        self.assertEqual(
            classify([]),
            {"android": True, "lint": True, "labcli": True, "sanity": True, "error": True, "ios": True},
        )


    # The macOS lab CLI (beid#588). It is a standalone SwiftPM package that no
    # app target links, so the point of these is that a change there runs its
    # own macOS job and *not* the two expensive product lanes.
    def test_lab_cli_change_runs_only_its_own_job(self):
        self.assertEqual(
            classify(["tools/beid-lab-cli/Sources/BeidLabCliCore/LabLine.swift"]),
            {"android": False, "lint": False, "labcli": True, "sanity": True, "error": False, "ios": False},
        )

    def test_lab_cli_package_resolved_does_not_force_every_lane(self):
        # `Package.resolved` is in the force-all basename set because the iOS
        # app's pin is a delivery concern. This package's pin is not: nothing
        # links it, and `check_lab_cli_barnard_pin.py` verifies it in the
        # always-on sanity job. Without the exemption a one-line pin bump here
        # would run the Android build.
        self.assertEqual(
            classify(["tools/beid-lab-cli/Package.resolved"]),
            {"android": False, "lint": False, "labcli": True, "sanity": True, "error": False, "ios": False},
        )
        # The app's own pin is unaffected by that exemption.
        self.assertEqual(classify(["ios/Package.resolved"])["android"], True)

    def test_lab_cli_docs_need_no_build(self):
        self.assertEqual(
            classify(["tools/beid-lab-cli/README.md"]),
            {"android": False, "lint": False, "labcli": False, "sanity": True, "error": False, "ios": False},
        )

    def test_only_the_readme_of_the_lab_cli_is_documentation(self):
        # Markdown in an .lproj folder of a target, without a default
        # localization, already stops the package from loading.
        for path in ("tools/beid-lab-cli/Sources/BeidLabCliCore/ja.lproj/Help.md",
                     "tools/beid-lab-cli/sources/BeidLabCliCore/ja.lproj/Help.md",
                     "tools/beid-lab-cli/Tests/BeidLabCliCoreTests/Fixtures/a.md"):
            with self.subTest(path=path):
                self.assertEqual(
                    classify([path]),
                    {"android": False, "lint": False, "labcli": True, "sanity": True, "error": False, "ios": False},
                )

    def test_markdown_in_a_differently_cased_lab_cli_folder_fails_closed(self):
        # The second path ends "tools" with U+017F, which a Mac also folds to "s".
        for folder in ("Tools", "tool\u017f"):
            with self.subTest(folder=folder):
                result = classify([f"{folder}/beid-lab-cli/Sources/BeidLabCliCore/ja.lproj/Help.md"])
                self.assertTrue(result["labcli"])
                self.assertTrue(result["error"])

    def test_a_lab_cli_change_beside_a_product_change_runs_both(self):
        result = classify(
            ["tools/beid-lab-cli/Package.swift", "android/app/src/main/Foo.kt"]
        )
        self.assertEqual(result["labcli"], True)
        self.assertEqual(result["android"], True)
        self.assertEqual(result["lint"], False)
        self.assertEqual(result["error"], False)

    def test_another_tools_subdirectory_still_fails_closed(self):
        # The exemption is for this one package, not for `tools/` at large: a
        # future tool that nobody has classified must not inherit a cheap
        # classification it was never assessed for.
        result = classify(["tools/some-future-thing/main.swift"])
        self.assertEqual(result["error"], True)
        self.assertEqual(result["android"], True)

    def test_a_path_merely_starting_with_the_prefix_is_not_the_package(self):
        result = classify(["tools/beid-lab-cli-other/main.swift"])
        self.assertEqual(result["error"], True)

    def test_force_all_also_runs_the_lab_cli_job(self):
        # A workflow or scripts/ change can alter how the lab CLI is built or
        # checked, so the conservative branch stays conservative about it too.
        self.assertEqual(classify([".github/workflows/pr-ci.yml"])["labcli"], True)

    def test_a_file_the_lab_cli_does_not_read_runs_every_other_lane(self):
        expected = {"android": True, "lint": True, "labcli": False, "sanity": True, "error": False, "ios": True}
        for path in LAB_CLI_EXEMPT:
            with self.subTest(path=path):
                self.assertEqual(classify([path]), expected)
                self.assertEqual(classify(["./" + path, "docs/ci.md", "ios/Beid/App.swift"]), expected)
        self.assertEqual(classify(LAB_CLI_EXEMPT), expected)

    def test_the_list_of_files_the_lab_cli_does_not_read_is_exact(self):
        self.assertEqual(ci_change_filter.LAB_CLI_INDEPENDENT_FILES, set(LAB_CLI_EXEMPT))

    def test_a_file_the_lab_cli_does_not_read_exempts_only_itself(self):
        for path in LAB_CLI_EXEMPT:
            for other, forces_all in [
                ("scripts/ios-ui-other.json", True),
                ("scripts/check_lab_cli_barnard_pin.py", True),
                ("scripts/ci_change_filter.py", True),
                (".github/workflows/pr-ci-lab-cli.yml", True),
                ("ios/project.yml", True),
                ("tools/beid-lab-cli/Package.swift", False),
                ("lint/other.json", False),
                ("new-product-area/config.toml", False),
            ]:
                # As without the exemption: a file that forces every lane
                # settles an unknown one beside it.
                error = not (forces_all or path.startswith("scripts/"))
                with self.subTest(path=path, other=other):
                    self.assertEqual(
                        classify([path, other]),
                        {"android": True, "lint": True, "labcli": True, "sanity": True, "error": error, "ios": True},
                    )
                    self.assertEqual(classify([other])["labcli"], True)

    def test_a_file_the_lab_cli_does_not_read_keeps_the_full_ios_suite(self):
        root = Path(__file__).resolve().parents[2]
        for path in LAB_CLI_EXEMPT:
            with self.subTest(path=path), tempfile.TemporaryDirectory() as folder:
                source = Path(folder) / "input.json"
                source.write_text(json.dumps({"files": [path]}), encoding="utf-8")
                output = subprocess.run(
                    [sys.executable, str(root / "scripts/ci_change_filter.py"), "--input", str(source)],
                    capture_output=True, text=True, check=True,
                ).stdout
                self.assertIn("ios_full=true\n", output)
                self.assertIn("labcli=false\n", output)

    def test_no_lab_cli_input_names_an_exempt_file(self):
        root = Path(__file__).resolve().parents[2]
        inputs = [
            root / ".github/workflows/pr-ci-lab-cli.yml",
            root / "scripts/check_lab_cli_barnard_pin.py",
            root / "scripts/check_observe_never_connects.py",
        ]
        package = root / "tools/beid-lab-cli"
        inputs += [
            path for path in package.rglob("*")
            if path.is_file() and ".build" not in path.relative_to(package).parts
        ]
        self.assertGreater(len(inputs), 20)
        for source in inputs:
            text = source.read_text(encoding="utf-8", errors="replace")
            for path in LAB_CLI_EXEMPT:
                self.assertNotIn(Path(path).name, text, f"{source} reads {path}; it must run the lab CLI")


if __name__ == "__main__":
    unittest.main()
