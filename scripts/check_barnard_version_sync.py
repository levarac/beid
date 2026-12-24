#!/usr/bin/env python3
"""Fail if the places that declare beid's Barnard version disagree (beid#476).

Android and iOS pin Barnard in separate build files. A tree in which only some
of them moved builds and passes both test suites, so nothing else reports it.
`check_barnard_dependency_provenance.py` compares one Android declaration with
what Gradle resolved, and `check_lab_cli_barnard_pin.py` compares the lab CLI
with the iOS app. This script compares all declarations with each other.

It keeps no list of locations: `RULES` says what a declaration looks like, and
every tracked file outside `scripts/` (examples and fixtures) is searched. Each
kind of build declaration has to occur at least once, so a format this script
can no longer read is an error, not a pass.

In Markdown only a quoted declaration counts, `org.levarac:barnard:X` or
`exact: "X"`. A version in a sentence or in a code comment is not checked. In
Swift and Kotlin, a `"barnard"` entry with a version counts, because the lab CLI
writes one into its log.

`--verify-tag` also compares the revision with Barnard's tag, which finds a tag
that moved. It is the only part that needs the network.
"""
from __future__ import annotations

import argparse
import os
import re
import subprocess
import sys
import tempfile
from collections import Counter
from pathlib import Path
from typing import NamedTuple

REPO_ROOT = Path(__file__).resolve().parent.parent
BARNARD_URL = "https://github.com/levarac/barnard.git"
DOCUMENT = "quoted declaration"
REPORTED = "version reported by code"
OPTIONAL = {DOCUMENT, REPORTED}  # may be absent, unlike a build declaration


class Rule(NamedTuple):
    kind: str
    file: str  # what the path ends with
    package: str  # the text that declares Barnard
    values: dict[str, str]  # field -> its value inside that text


COORDINATE = r"org\.levarac:barnard:[^\s\"'`)@]+"
COORDINATE_VERSION = {"version": r"barnard:([^\s\"'`)@]+)"}
SWIFTPM = r"\.package\([^)]*levarac/barnard(?:\.git)?\"[^)]*\)"
SWIFTPM_VERSION = {"version": r"\bexact:\s*\"([^\"]+)\""}

RULES = (
    Rule("Gradle dependency", r"\.gradle(\.kts)?", COORDINATE, COORDINATE_VERSION),
    Rule("SwiftPM dependency", r"Package\.swift", SWIFTPM, SWIFTPM_VERSION),
    Rule("XcodeGen package", r"project\.yml",
         # The key and every following line that is indented deeper.
         r"(?m)^( +)Barnard:[ \t]*(?:#.*)?\n(?:\1 .*\n|[ \t]*\n)*",
         {"version": r"(?m)^\s*exactVersion:\s*[\"']?([^\s\"'#]+)"}),
    Rule("Xcode project package", r"project\.pbxproj",
         r"repositoryURL = \"[^\"]*levarac/barnard(?:\.git)?\";\s*requirement = \{[^}]*\}",
         {"version": r"kind = exactVersion;\s*version = \"?([^\s;\"]+)"}),
    Rule("Package.resolved pin", r"Package\.resolved",
         r"\"identity\"\s*:\s*\"barnard\"[^{}]*\"state\"\s*:\s*\{[^}]*\}",
         {"version": r"\"version\"\s*:\s*\"([^\"]+)\"",
          "revision": r"\"revision\"\s*:\s*\"([^\"]+)\""}),
    Rule(DOCUMENT, r"\.md", COORDINATE, COORDINATE_VERSION),
    Rule(DOCUMENT, r"\.md", SWIFTPM, SWIFTPM_VERSION),
    Rule(REPORTED, r"\.(swift|kt)", r"(?m)^(?![ \t]*//).*\"barnard\"\s*(?::|to)\s*(?:\.string\()?\"\d[^\"]*\"",
         {"version": r"\"barnard\"[^\"]*\"(\d[^\"]*)\""}),
)


class Declaration(NamedTuple):
    path: str
    line: int
    kind: str
    field: str
    value: str

    def __str__(self) -> str:
        return f"{self.path}:{self.line}: {self.kind} has {self.field} {self.value}"


def scan(files: dict[str, str]) -> tuple[list[Declaration], list[str]]:
    """Return the declarations, and what could not be read as an exact pin."""
    declarations, problems = [], []
    for path, text in sorted(files.items()):
        for rule in RULES:
            if not re.search(rf"{rule.file}$", path):
                continue
            for package in re.finditer(rule.package, text):
                for field, pattern in rule.values.items():
                    value = re.search(pattern, package[0])
                    offset = package.start() + (value.start(1) if value else 0)
                    line = text.count("\n", 0, offset) + 1
                    if value:
                        declarations.append(Declaration(path, line, rule.kind, field, value[1]))
                    elif rule.kind not in OPTIONAL:
                        problems.append(f"{path}:{line}: {rule.kind} has no exact {field}")
    missing = {rule.kind for rule in RULES} - OPTIONAL - {d.kind for d in declarations}
    problems += [f"no {kind} for Barnard found; if its format changed, update RULES"
                 for kind in sorted(missing)]
    return declarations, problems


def disagreements(declarations: list[Declaration], field: str) -> list[str]:
    """Name the places that differ from the majority, or all of them in a tie."""
    relevant = [d for d in declarations if d.field == field]
    ranked = Counter(d.value for d in relevant).most_common()
    if len(ranked) < 2:
        return []
    if ranked[0][1] == ranked[1][1]:
        return [f"{d} (no majority)" for d in relevant]
    return [f"{d}, but most places have {ranked[0][0]}"
            for d in relevant if d.value != ranked[0][0]]


def check(files: dict[str, str]) -> tuple[list[Declaration], list[str]]:
    declarations, failures = scan(files)
    for field in ("version", "revision"):
        failures += disagreements(declarations, field)
    return declarations, failures


def tag_commit(repository: str, version: str) -> str:
    """Return the commit of Barnard's tag, or raise CalledProcessError.

    `^{commit}` matters: for an annotated tag, plain `git rev-parse` prints the
    ID of the tag object, which never equals the revision in Package.resolved.
    """
    ref = f"refs/tags/v{version}"
    environment = {k: v for k, v in os.environ.items() if not k.startswith("GIT_")}
    environment["GIT_TERMINAL_PROMPT"] = "0"
    with tempfile.TemporaryDirectory() as scratch:
        def git(*arguments: str) -> str:
            return subprocess.run(["git", "-C", scratch, *arguments], env=environment,
                                  stdout=subprocess.PIPE, text=True, check=True).stdout.strip()

        git("init", "--quiet", "--bare")
        git("fetch", "--quiet", "--depth=1", "--filter=tree:0", repository, f"{ref}:{ref}")
        return git("rev-parse", "--verify", f"{ref}^{{commit}}")


def read_tree(root: Path) -> dict[str, str]:
    """The tracked files that a rule applies to, by their path from the root."""
    listing = subprocess.run(["git", "ls-files", "-z"], cwd=root, stdout=subprocess.PIPE,
                             text=True, check=True).stdout
    wanted = re.compile("(?:" + "|".join(rule.file for rule in RULES) + ")$")
    return {
        path: (root / path).read_text(encoding="utf-8")
        for path in listing.split("\0")
        if wanted.search(path) and not path.startswith("scripts/") and (root / path).is_file()
    }


def main() -> int:
    parser = argparse.ArgumentParser(
        description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter
    )
    parser.add_argument("--root", type=Path, default=REPO_ROOT)
    parser.add_argument("--verify-tag", action="store_true",
                        help="also compare the revision with Barnard's tag (needs the network)")
    args = parser.parse_args()

    declarations, failures = check(read_tree(args.root))
    if args.verify_tag and not failures:
        pinned = {d.field: d.value for d in declarations}
        try:
            commit = tag_commit(BARNARD_URL, pinned["version"])
        except subprocess.CalledProcessError:
            failures.append(f"cannot read tag v{pinned['version']} from {BARNARD_URL}")
        else:
            failures += [f"{d}, but tag v{pinned['version']} is commit {commit}"
                         for d in declarations if d.field == "revision" and d.value != commit]

    if failures:
        print("error: Barnard version check failed. Every place has to name the same release.",
              *failures, sep="\n  ", file=sys.stderr)
        return 1
    print(*declarations, sep="\n")
    print(f"ok: {len(declarations)} declarations agree"
          + (" and match the tag" if args.verify_tag else ""))
    return 0


if __name__ == "__main__":
    sys.exit(main())
