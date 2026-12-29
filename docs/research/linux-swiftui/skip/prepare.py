#!/usr/bin/env python3
"""Build the Skip package of the join screen from the production files.

usage: prepare.py OUT

Copies this folder to OUT and adds the production sources of this checkout.
Whole files stay whole. From larger files only the named declarations are
taken, as they are. "#if DEBUG" becomes its release branch. After that,
edits.json replaces the lines that Skip cannot take. An edit that no longer
fits stops the run, so a change in the app cannot go unnoticed.
OUT/provenance.json says how many lines came from where and how many changed.
"""

import json
import pathlib
import re
import shutil
import sys

HERE = pathlib.Path(__file__).resolve().parent
ROOT = HERE.parents[3]
APP = ROOT / "ios/Beid"
SHARED = ROOT / "shared/src/commonMain/kotlin/org/levarac/beid/shared/event"


def release_only(text):
    """Keep the branch that a release build compiles."""
    kept, stack = [], []
    for line in text.splitlines(keepends=True):
        word = line.strip()
        if word.startswith("#if"):
            stack.append([word == "#if DEBUG", word != "#if DEBUG"])
            if stack[-1][0]:
                continue
        elif word == "#else" and stack[-1][0]:
            stack[-1][1] = True
            continue
        elif word == "#endif" and stack.pop()[0]:
            continue
        if all(keep for _, keep in stack):
            kept.append(line)
    return "".join(kept)


def declaration(text, start):
    """The declaration that begins with this line, up to its closing brace."""
    lines = text.splitlines(keepends=True)
    first = [i for i, line in enumerate(lines) if line.startswith(start)]
    if len(first) != 1:
        sys.exit(f"{start!r} begins {len(first)} lines, not one")
    end = next(i for i in range(first[0], len(lines)) if lines[i].rstrip() == "}")
    begin = first[0]
    while begin and re.match(r"\s*(@|///)", lines[begin - 1]):
        begin -= 1
    return "".join(lines[begin:end + 1])


def main():
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    out = pathlib.Path(sys.argv[1]).resolve()
    plan = json.loads((HERE / "edits.json").read_text(encoding="utf-8"))
    shutil.copytree(HERE, out, dirs_exist_ok=True)
    production = out / "Sources/BeidJoin/Production"
    shutil.rmtree(production, ignore_errors=True)
    production.mkdir(parents=True)

    report = []
    for item in plan["files"]:
        source = (APP / item["path"]).read_text(encoding="utf-8")
        text = release_only(source)
        if "declarations" in item:
            text = "import SwiftUI\n\n" + "\n".join(declaration(text, d) for d in item["declarations"])
        removed = added = 0
        for edit in item.get("edits", []):
            if text.count(edit["old"]) != 1:
                sys.exit(f"{item['path']}: an edit fits {text.count(edit['old'])} times, not once: {edit['why']}")
            text = text.replace(edit["old"], edit["new"])
            old, new = edit["old"].splitlines(), edit["new"].splitlines()
            removed += len([line for line in old if line not in new])
            added += len([line for line in new if line not in old])
        for rule in item.get("rules", []):
            text, count = re.subn(rule["pattern"], rule["new"], text)
            if count != rule["count"]:
                sys.exit(f"{item['path']}: a rule fits {count} times, not {rule['count']}: {rule['why']}")
            removed += count
            added += count
        (production / pathlib.Path(item["path"]).name).write_text(text, encoding="utf-8")
        report.append({
            "file": f"ios/Beid/{item['path']}", "lines": len(source.splitlines()),
            "used": len(text.splitlines()), "edits": len(item.get("edits", [])) + len(item.get("rules", [])),
            "removed": removed, "added": added,
        })

    kotlin = out / "Sources/BeidSharedKit/Skip"
    for name in plan["shared"]:
        shutil.copyfile(SHARED / name, kotlin / name)
        count = len((SHARED / name).read_text(encoding="utf-8").splitlines())
        report.append({"file": str((SHARED / name).relative_to(ROOT)), "lines": count, "used": count,
                       "edits": 0, "removed": 0, "added": 0})
    resources = out / "Sources/BeidJoin/Resources"
    resources.mkdir(exist_ok=True)
    shutil.copyfile(APP / "Localizable.xcstrings", resources / "Localizable.xcstrings")
    colors = next(APP.rglob("Colors.xcassets"))
    shutil.copytree(colors, resources / "Module.xcassets", dirs_exist_ok=True)
    (out / "provenance.json").write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
    for row in report:
        print("{file}: {used} of {lines} lines used, {edits} edits (-{removed} +{added})".format(**row))


if __name__ == "__main__":
    main()
