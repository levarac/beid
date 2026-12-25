#!/usr/bin/env python3
"""Classify changed paths for the PR CI job gates.

Input is a JSON object with a ``files`` array.  The classifier is deliberately
conservative: unknown non-documentation paths enable every expensive check.
"""

from __future__ import annotations

import argparse
import json
import pathlib
import sys
from typing import Iterable

ANDROID_APP_SOURCE_PREFIX = "android/app/src/"


def _is_documentation(path: str) -> bool:
    normalized = path[2:] if path.startswith("./") else path
    # Markdown inside a SwiftPM target can be a resource, so the README is the
    # lab CLI's only documentation. Case is folded because a Mac's file system
    # treats `sources/` and `Sources/` as one folder.
    if normalized.casefold().startswith(LAB_CLI_PREFIX):
        return normalized == LAB_CLI_PREFIX + "README.md"
    return (
        normalized.startswith("docs/")
        or normalized.endswith(".md")
        or normalized.endswith(".mdx")
    )


# The macOS lab CLI (beid#588). It is a standalone SwiftPM package that no
# app target links, so a change inside it cannot affect the Android build or
# the iOS lint lane -- but it does need its own macOS build-and-test job,
# which `pr-ci-lab-cli.yml` provides.
LAB_CLI_PREFIX = "tools/beid-lab-cli/"

# Files that select every other lane but no lab CLI build. Hosted Macs are scarce,
# and neither the package, its workflow nor its two repository checks read them.
# Exact names only: every other file under scripts/ and every unknown path
# still runs the lab CLI. A test fails when one of its inputs names a file here.
LAB_CLI_INDEPENDENT_FILES = frozenset({
    "lint/baseline.template.json",
    "scripts/ios-ui-durations.json",
    "scripts/ios-ui-iphone-skips.txt",
})

# android/app/build.gradle.kts includes this iOS directory as a JVM test
# resource root, alongside shared/src/commonTest/fixtures (already shared/).
ANDROID_VENUE_FIXTURE_PREFIX = "ios/BeidTests/Fixtures/venue-bundle-conformance/"

# The deferred unit suites exercise native and shared sensing, report
# submission, proof persistence, and venue verification. Only known UI and
# CI-selection paths may retain smoke for an iOS-affecting PR.
IOS_SMOKE_PREFIXES = (
    "ios/Beid/Assets.xcassets/",
    "ios/Beid/DesignSystem/",
    "ios/Beid/Views/",
    "ios/BeidUITests/",
    "scripts/tests/",
)
IOS_SMOKE_FILES = {
    ".github/workflows/pr-ci-ios-macos.yml",
    "ios/Beid/DesignSystem.swift",
    "ios/ci/ui-smoke-tests.txt",
    "scripts/ci_change_filter.py",
    "scripts/ios_ui_smoke.py",
}


def _is_lab_cli(path: str) -> bool:
    normalized = path[2:] if path.startswith("./") else path
    return normalized.startswith(LAB_CLI_PREFIX)


def _is_force_all(path: str) -> bool:
    normalized = path[2:] if path.startswith("./") else path
    # Exempted ahead of the basename rules below, which would otherwise catch
    # this package's own `Package.resolved` and run every expensive lane for a
    # pin that only this tool consumes. The pin is still checked on every PR --
    # `scripts/check_lab_cli_barnard_pin.py` runs in the always-on sanity job,
    # which is the check that actually matters for it.
    if _is_lab_cli(normalized):
        return False
    basename = pathlib.PurePosixPath(normalized).name
    return (
        normalized.startswith(".github/workflows/")
        or normalized.startswith("scripts/")
        or normalized.startswith("gradle/")
        or basename.endswith((".gradle", ".gradle.kts"))
        or any(part in {"buildSrc", "build-logic"} for part in normalized.split("/"))
        or basename in {
            "build.gradle",
            "build.gradle.kts",
            "settings.gradle",
            "settings.gradle.kts",
            "gradle.properties",
            "gradle.lockfile",
            "libs.versions.toml",
            "Package.resolved",
            "project.yml",
            ".swiftlint.yml",
        }
    )


def _classify_product_lanes(files: Iterable[str]) -> dict[str, bool]:
    paths = sorted({path[2:] if path.startswith("./") else path for path in files if path})
    if not paths:
        return {"android": True, "lint": True, "labcli": True, "sanity": True, "error": True}

    if any(_is_force_all(path) for path in paths):
        return {"android": True, "lint": True, "labcli": True, "sanity": True, "error": False}

    non_docs = [path for path in paths if not _is_documentation(path)]
    if not non_docs:
        # Repository sanity remains required because it validates repository
        # control documents; the expensive build/lint lanes can be skipped.
        return {"android": False, "lint": False, "labcli": False, "sanity": True, "error": False}

    android = False
    lint = False
    labcli = False
    for path in non_docs:
        if _is_lab_cli(path):
            labcli = True
        elif path.startswith("android/"):
            android = True
        elif path.startswith("ios/"):
            lint = True
            if path.startswith(ANDROID_VENUE_FIXTURE_PREFIX):
                android = True
        elif path.startswith(("shared/", "texts/")):
            android = True
            lint = True
        else:
            # Unknown product/source paths fail closed.
            return {"android": True, "lint": True, "labcli": True, "sanity": True, "error": True}

    return {"android": android, "lint": lint, "labcli": labcli, "sanity": True, "error": False}


def classify(files: Iterable[str]) -> dict[str, bool]:
    paths = list(files)
    result = _classify_product_lanes(paths)
    others = [path for path in paths if path.removeprefix("./") not in LAB_CLI_INDEPENDENT_FILES]
    if len(others) < len(paths) and not (others and _classify_product_lanes(others)["labcli"]):
        # The workflow of the lab CLI also runs on an error, and an exempt file
        # outside the known folders is no longer an unknown one.
        result["labcli"] = result["error"] = False
    # Only proven independent inputs may skip iOS. settings.gradle.kts includes
    # :app and :shared, so Gradle configures both even when Xcode invokes only
    # :shared:embedSwiftExportForXcode. Only app sources/resources are exempt;
    # app build scripts and their configuration inputs must still run iOS.
    result["ios"] = not paths or any(_affects_ios(path) for path in paths)
    return result


def _malformed_path(path: str) -> bool:
    return (not path or path.startswith("/")
            or any(part in {"", ".", ".."} for part in path.split("/"))
            or any(ord(char) < 32 for char in path))


def _affects_ios(path: str) -> bool:
    normalized = path[2:] if path.startswith("./") else path
    if _malformed_path(normalized):
        return True
    if _is_force_all(normalized):
        return True
    # No app/src input is currently read by the build scripts at configuration
    # time. If one is introduced, classify it as a build input before this rule.
    if normalized.startswith(ANDROID_APP_SOURCE_PREFIX):
        return False
    if _is_documentation(normalized) or _is_lab_cli(normalized):
        return False
    return True


def _requires_full_ios(path: str) -> bool:
    normalized = path[2:] if path.startswith("./") else path
    if _malformed_path(normalized):
        return True
    if not _affects_ios(normalized) or normalized in IOS_SMOKE_FILES:
        return False
    return not normalized.startswith(IOS_SMOKE_PREFIXES)


def safe_ios_reuse_changes(files: object) -> bool:
    """Prove an entire GitHub compare delta is independent of an iOS run."""
    if not isinstance(files, list) or not 0 < len(files) < 300:
        return False
    for entry in files:
        if not isinstance(entry, dict) or entry.get("status") not in ("added", "modified") or entry.get("previous_filename"):
            return False
        path = entry.get("filename")
        if not isinstance(path, str) or _malformed_path(path) or _affects_ios(path):
            return False
        # Markdown interspersed with application or build inputs can be a
        # bundled resource. Limit inherited evidence to known independent roots.
        if not (path.startswith(("docs/", ANDROID_APP_SOURCE_PREFIX, LAB_CLI_PREFIX))
                or "/" not in path and path.endswith((".md", ".mdx"))):
            return False
    return True


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--input", type=pathlib.Path)
    args = parser.parse_args()

    try:
        payload = json.loads(args.input.read_text(encoding="utf-8"))
        files = payload["files"]
        if not isinstance(files, list) or not all(isinstance(path, str) for path in files):
            raise ValueError("files must be a list of strings")
        result = classify(files)
        result["ios_full"] = result["error"] or any(_requires_full_ios(path) for path in files)
        if payload.get("ios_force_run", False) is not False:
            result["ios"] = True
            result["ios_full"] = True
    except Exception as error:  # fail closed if the detector input is unavailable/corrupt
        print(f"warning: CI change classification failed: {error}", file=sys.stderr)
        result = {"android": True, "lint": True, "labcli": True, "ios": True,
                  "ios_full": True, "sanity": True, "error": True}

    for key, value in result.items():
        print(f"{key}={str(value).lower()}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
