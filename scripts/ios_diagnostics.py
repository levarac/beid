"""Bind Beid Release diagnostics to the checkout and verify processed apps."""

import hashlib
import os
from pathlib import Path
import plistlib
import re
import subprocess
import sys
import tempfile


class Invalid(Exception):
    """Only fixed, value-free messages may reach the build log."""


def git(root, *args):
    return subprocess.check_output(["git", *args], cwd=root, stderr=subprocess.DEVNULL,
                                   text=True)


def checkout(root, sha):
    if not re.fullmatch("[0-9a-f]{40}", sha) or git(root, "rev-parse", "HEAD").strip() != sha:
        raise Invalid("missing, invalid or mismatched source commit")


def prepare(root):
    include = root / "ios/DiagnosticsCI.xcconfig"
    if not os.environ.get("CI_BRANCH", "").startswith("release/"):
        include.unlink(missing_ok=True)
        return
    sha = os.environ.get("CI_COMMIT", "")
    try:
        checkout(root, sha)
    except (Invalid, OSError, subprocess.CalledProcessError):
        include.unlink(missing_ok=True)
        raise
    with tempfile.TemporaryDirectory(dir=include.parent) as scratch:
        temporary = Path(scratch) / include.name
        temporary.write_text(f"BEID_DIAGNOSTICS_CI_SHA = {sha}\n", encoding="ascii")
        temporary.replace(include)


def digest(value):
    if not isinstance(value, str) or not re.fullmatch("[0-9a-f]{64}", value):
        raise Invalid("invalid diagnostics write marker")
    return hashlib.sha256(value.encode("ascii")).hexdigest()


def reviewed_settings(root, sha):
    # Accept one quoted assignment per setting in the project's block style.
    # The project tests check parsed YAML too.
    spec = git(root, "show", f"{sha}:ios/project.yml")
    path = []
    markers = []
    modes = []
    for line in spec.splitlines():
        if not line.strip() or line.lstrip().startswith("#"):
            continue
        indent = len(line) - len(line.lstrip())
        while path and path[-1][0] >= indent:
            path.pop()
        key, _, value = line.strip().partition(":")
        if key == "BEID_DIAGNOSTICS_AVAILABLE":
            if [name for _, name in path] != ["targets", "Beid", "settings", "base"]:
                raise Invalid("misplaced diagnostics availability")
            match = re.fullmatch(r'"(YES|NO)"', value.strip())
            if not match:
                raise Invalid("expected reviewed diagnostics availability YES or NO")
            modes.append(match[1])
        elif key == "BEID_DIAGNOSTICS_WRITE_TOKEN":
            if [name for _, name in path] != ["targets", "Beid", "settings", "configs", "Release"]:
                raise Invalid("misplaced diagnostics write marker")
            match = re.fullmatch(r'"([0-9a-f]{64})"', value.strip())
            if not match:
                raise Invalid("invalid reviewed marker")
            markers.append(match[1])
        if not value:
            path.append((indent, key))
    if len(markers) != 1:
        raise Invalid("missing or ambiguous reviewed marker")
    if len(modes) != 1:
        raise Invalid("missing or ambiguous diagnostics availability")
    return modes[0], digest(markers[0])


def verify(root, sha, apps):
    checkout(root, sha)
    matches = []
    for app in apps.glob("*.app"):
        with (app / "Info.plist").open("rb") as stream:
            info = plistlib.load(stream)
        if info.get("CFBundleIdentifier") == "org.levarac.beid":
            matches.append(info)
    if len(matches) != 1:
        raise Invalid("expected exactly one processed Beid app")
    info = matches[0]
    expected_mode, expected_digest = reviewed_settings(root, sha)
    if info.get("BeidDiagnosticsAvailable") != expected_mode:
        raise Invalid(f"expected BeidDiagnosticsAvailable={expected_mode}")
    if info.get("BeidDiagnosticsOrigin") != "https://diagnostics.levarac.org":
        raise Invalid("wrong diagnostics origin")
    marker = digest(info.get("BeidDiagnosticsWriteToken"))
    if marker != expected_digest:
        raise Invalid("write marker differs from the reviewed commit")
    if info.get("BeidDiagnosticsSourceSHA") != sha:
        raise Invalid("wrong diagnostics source commit")
    build = info.get("CFBundleVersion")
    if not isinstance(build, str) or not re.fullmatch(r"[0-9]+(?:\.[0-9]+){0,2}", build) or len(build) > 64:
        raise Invalid("invalid processed build number")
    print(f"Verified expected BeidDiagnosticsAvailable={expected_mode}")
    print(f"sha256={marker} build={build} source={sha}")


def main(args):
    if len(args) == 3 and args[0] == "verify":
        verify(Path.cwd(), args[1], Path(args[2]))
        return
    if not os.environ.get("CI_PRIMARY_REPOSITORY_PATH"):
        raise Invalid("missing primary checkout")
    root = Path(os.environ["CI_PRIMARY_REPOSITORY_PATH"])
    if args == ["prepare"]:
        prepare(root)
    elif args == ["archive"]:
        if not os.environ.get("CI_ARCHIVE_PATH"):
            raise Invalid("missing archive path")
        verify(root, os.environ.get("CI_COMMIT", ""),
               Path(os.environ["CI_ARCHIVE_PATH"]) / "Products/Applications")
    else:
        raise Invalid("expected prepare, archive or verify COMMIT APPLICATIONS_DIRECTORY")


if __name__ == "__main__":
    try:
        main(sys.argv[1:])
    except Invalid as error:
        sys.exit(f"error: Beid diagnostics: {error}")
    except Exception:
        # Plist decoding and subprocess exceptions may contain untrusted values.
        sys.exit("error: cannot read Beid diagnostics inputs")
