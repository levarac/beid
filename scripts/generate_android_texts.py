#!/usr/bin/env python3
# Copyright (c) 2024-2026 Levarac Foundation
# SPDX-License-Identifier: MIT
"""Write the Android string resources of the texts that both apps show.

Source: texts/SharedTexts.xcstrings. The iOS app reads that catalog directly.
Run without arguments after a change of the catalog, and commit the result.
--check writes nothing and exits 1 when a generated file is out of date.
The script stops on everything that it cannot convert without a loss.
"""
from __future__ import annotations

import argparse
import json
import re
import sys
import xml.etree.ElementTree as ElementTree
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
CATALOG = Path("texts/SharedTexts.xcstrings")
SOURCES = Path("android/app/src")
RES = SOURCES / "main/res"
OUTPUT = "shared_texts.xml"
HEADER = (
    '<?xml version="1.0" encoding="utf-8"?>\n'
    "<!-- Generated from texts/SharedTexts.xcstrings by scripts/generate_android_texts.py. Do not edit. -->\n"
    "<resources>\n"
)

# Plural forms of each language for whole numbers, from the Unicode CLDR. A
# language is added here together with its first translation.
PLURAL_FORMS = {
    "de": ("one", "other"),
    "en": ("one", "other"),
    "es": ("one", "many", "other"),
    "fr": ("one", "many", "other"),
    "it": ("one", "many", "other"),
    "ja": ("other",),
    "ko": ("other",),
    "pl": ("one", "few", "many", "other"),
    "pt": ("one", "many", "other"),
    "zh": ("other",),
}

NAME = re.compile(r"[a-z][a-z0-9]*(?:_[a-z0-9]+)*")
LANGUAGE = re.compile(r"([a-z]{2,3})(?:-([A-Z][a-z]{3}))?(?:-([A-Z]{2}|[0-9]{3}))?")
# One match per percent sign. The last alternative catches what is not supported.
TOKEN = re.compile(
    r"%(?:(?P<escaped>%)|(?P<arg>arg)(?![A-Za-z])|#@(?P<sub>[A-Za-z_][A-Za-z0-9_]*)@"
    r"|(?:(?P<pos>[1-9][0-9]*)\$)?(?P<spec>@|lld|(?:\.[0-9]+)?l?f)|(?P<bad>.|\Z))",
    re.DOTALL,
)
CONTROL = re.compile(r"[\x00-\x08\x0b-\x1f\x7f\u0085\u2028\u2029]")
MARKDOWN = re.compile(r"[*`\[\]~]|(?<![A-Za-z0-9])_|_(?![A-Za-z0-9])")


class TextError(Exception):
    """A text that cannot be converted; the message names the key."""


def _android_spec(spec: str) -> str:
    if spec == "@":
        return "s"
    if spec == "lld":
        return "d"
    return spec.replace("l", "")


def _arguments_text(arguments: dict[int, str]) -> str:
    return ", ".join(f"{n}: {kind}" for n, kind in sorted(arguments.items())) or "none"


def _add(arguments: dict[int, str], number: int, kind: str, where: str) -> None:
    if arguments.setdefault(number, kind) != kind:
        raise TextError(f"{where}: argument {number} has two types")


def _convert(
    value: str, where: str, counts: dict[str, int] | None = None, count: int | None = None, form: bool = False
):
    """Return (Android text, {argument number: type}) for one catalog value.

    counts maps the names of the counts of a sentence to their argument
    number. count is the argument that %arg stands for. form is set for a
    plural form: Android passes only its own number there, as the first one.
    """
    if not value.strip():
        raise TextError(f"{where}: the text is empty")
    if CONTROL.search(value):
        raise TextError(f"{where}: only line breaks and tabs are supported as control characters")
    if MARKDOWN.search(value):
        raise TextError(f"{where}: Markdown signs look different in the two apps")
    parts: list[str] = []
    arguments: dict[int, str] = {}
    implicit = explicit = 0
    escaped_percent = False
    unused = set(counts or ())
    end = 0
    for token in TOKEN.finditer(value):
        parts.append(_escape(value[end:token.start()]))
        end = token.end()
        if token["escaped"]:
            escaped_percent = True
            parts.append("%%")
            continue
        if token["bad"] is not None:
            raise TextError(
                f"{where}: unknown placeholder at {value[token.start():token.start() + 6]!r}; "
                "use %@, %lld or a form of %f"
            )
        if token["arg"]:
            if count is None:
                raise TextError(f"{where}: %arg is only valid in the forms of a count")
            number, kind = count, "d"
        elif token["sub"]:
            if counts is None or token["sub"] not in counts:
                raise TextError(f"{where}: no forms for the count {token['sub']!r}")
            if token["sub"] not in unused:
                raise TextError(f"{where}: the sentence uses the count {token['sub']} twice")
            number, kind = counts[token["sub"]], "s"
            unused.discard(token["sub"])
        else:
            kind = _android_spec(token["spec"])
            if token["pos"]:
                explicit += 1
                number = int(token["pos"])
            else:
                implicit += 1
                number = implicit
            if number in (counts or {}).values():
                raise TextError(f"{where}: argument {number} is a count, use its %#@name@")
        _add(arguments, number, kind, where)
        parts.append(f"%{1 if form else number}${kind}")
    parts.append(_escape(value[end:]))
    if implicit and explicit:
        raise TextError(f"{where}: some placeholders have a number and some have none")
    if implicit and counts:
        raise TextError(f"{where}: give the other placeholders a number (%1$@)")
    if unused:
        raise TextError(f"{where}: the sentence does not use the count {', '.join(sorted(unused))}")
    if escaped_percent and not arguments:
        raise TextError(f"{where}: a percent sign without a placeholder is not supported yet")
    text = "".join(parts)
    if value != value.strip() or "  " in value:
        text = f'"{text}"'
    elif text[0] in "@?":
        text = "\\" + text
    return text, arguments


def _escape(text: str) -> str:
    for old, new in (
        ("\\", "\\\\"), ("&", "&amp;"), ("<", "&lt;"), (">", "&gt;"),
        ("'", "\\'"), ('"', '\\"'), ("\n", "\\n"), ("\t", "\\t"),
    ):
        text = text.replace(old, new)
    return text


def _language_parts(language: str) -> tuple[str, str | None, str | None]:
    match = LANGUAGE.fullmatch(language)
    if not match:
        raise TextError(f"language {language!r}: not a supported language tag")
    if match[1] not in PLURAL_FORMS:
        raise TextError(f"language {language!r}: add its plural forms to PLURAL_FORMS first")
    return match[1], match[2], match[3]


def folder(language: str, source: str) -> str:
    if language == source:
        return "values"
    base, script, region = _language_parts(language)
    if script:
        return "values-b+" + "+".join(part for part in (base, script, region) if part)
    if region and region.isdigit():
        return f"values-b+{base}+{region}"
    return f"values-{base}" + (f"-r{region}" if region else "")


def _unit(node: dict, where: str) -> str | None:
    """The text of a stringUnit, or None when nobody has translated it."""
    unknown = set(node) - {"stringUnit"}
    if unknown:
        raise TextError(f"{where}: {', '.join(sorted(unknown))} is not supported")
    unit = node.get("stringUnit") or {}
    if unit.get("state") == "new" or "value" not in unit:
        return None
    return unit["value"]


def _forms(variations: dict, language: str, where: str) -> dict[str, str]:
    if set(variations) != {"plural"}:
        raise TextError(f"{where}: only plural variations are supported")
    wanted = PLURAL_FORMS[_language_parts(language)[0]]
    forms = {}
    for form, node in variations["plural"].items():
        value = _unit(node, f"{where} ({form})")
        if value is not None:
            forms[form] = value
    if set(forms) != set(wanted):
        raise TextError(
            f"{where}: plural forms are {', '.join(sorted(forms)) or 'none'}, "
            f"{language} needs {', '.join(wanted)}"
        )
    return {form: forms[form] for form in wanted}


def _plural(name: str, forms: dict[str, str], where: str, count: int | None):
    """Return the <plurals> element and the one argument that its forms share."""
    items = []
    seen: dict[int, str] = {}
    for form, value in forms.items():
        text, arguments = _convert(value, f"{where} ({form})", count=count, form=True)
        for number, kind in arguments.items():
            _add(seen, number, kind, where)
        items.append(f'        <item quantity="{form}">{text}</item>\n')
    if len(seen) != 1 or set(seen.values()) != {"d"} or (count and set(seen) != {count}):
        raise TextError(
            f"{where}: the forms of a count need exactly that whole number as their placeholder"
        )
    return f'    <plurals name="{name}">\n{"".join(items)}    </plurals>\n', seen


def _entry(key: str, localization: dict, language: str):
    """Return ({resource name: XML}, signature), or None without a translation."""
    where = f"{key} [{language}]"
    unknown = set(localization) - {"stringUnit", "variations", "substitutions"}
    if unknown:
        raise TextError(f"{where}: {', '.join(sorted(unknown))} is not supported")
    substitutions = localization.get("substitutions") or {}
    if "variations" in localization:
        if substitutions or "stringUnit" in localization:
            raise TextError(f"{where}: mix of plural forms and other texts")
        xml, arguments = _plural(key, _forms(localization["variations"], language, where), where, None)
        return {key: xml}, ("plural", arguments)
    value = _unit({"stringUnit": localization.get("stringUnit")}, where)
    if value is None:
        if substitutions:
            raise TextError(f"{where}: the counts are translated and the sentence is not")
        return None
    resources = {}
    counts = {}
    for name, node in sorted(substitutions.items()):
        place = f"{where} {name}"
        if set(node) != {"argNum", "formatSpecifier", "variations"}:
            raise TextError(f"{place}: needs argNum, formatSpecifier and variations")
        if not NAME.fullmatch(name):
            raise TextError(f"{place}: use small letters, digits and _ in the name of a count")
        if node["formatSpecifier"] != "lld":
            raise TextError(f"{place}: the formatSpecifier of a count is lld")
        if type(node["argNum"]) is not int or node["argNum"] < 1:
            raise TextError(f"{place}: argNum starts at 1")
        if node["argNum"] in counts.values():
            raise TextError(f"{place}: two counts use the same argument")
        counts[name] = node["argNum"]
        resource = f"{key}_{name}"
        resources[resource], _ = _plural(
            resource, _forms(node["variations"], language, place), place, node["argNum"]
        )
    text, arguments = _convert(value, where, counts=counts)
    resources[key] = f'    <string name="{key}">{text}</string>\n'
    return resources, ("text", arguments, counts)


def _signature_text(signature: tuple) -> str:
    counts = ""
    if len(signature) > 2 and signature[2]:
        counts = ", counts " + ", ".join(f"{name}: {number}" for name, number in sorted(signature[2].items()))
    return f"{signature[0]} with placeholders {_arguments_text(signature[1])}{counts}"


def generate(catalog: dict) -> tuple[dict[str, str], list[str]]:
    """Return ({path below res/: content}, notes about missing translations)."""
    source = catalog.get("sourceLanguage")
    if source != "en" or catalog.get("version") is None:
        raise TextError("the catalog must have English as its source language and a version")
    strings = catalog.get("strings") or {}
    if not strings:
        raise TextError("the catalog has no texts")
    languages = sorted({lang for entry in strings.values() for lang in entry.get("localizations", {})} | {source})
    folders: dict[str, str] = {}
    for language in languages:
        _language_parts(language)
        other = folders.setdefault(folder(language, source), language)
        if other != language:
            raise TextError(f"languages {other} and {language} use the same folder")
    files: dict[str, dict[str, str]] = {language: {} for language in languages}
    notes = []
    for key, entry in sorted(strings.items()):
        if not NAME.fullmatch(key):
            raise TextError(f"{key!r}: a key is also the Android name; use small letters, digits and _")
        if entry.get("extractionState") != "manual":
            raise TextError(f"{key}: set extractionState to manual, or Xcode may remove the key")
        if entry.get("shouldTranslate") is False:
            raise TextError(f"{key}: shouldTranslate false is not supported")
        localizations = entry.get("localizations", {})
        base = _entry(key, localizations.get(source, {}), source)
        if base is None:
            raise TextError(f"{key}: no English text")
        if sorted(base[1][1]) != list(range(1, len(base[1][1]) + 1)):
            raise TextError(f"{key}: the arguments {_arguments_text(base[1][1])} leave a number out")
        has_count = base[1][0] == "plural" or bool(base[1][2])
        for language in languages:
            converted = base if language == source else _entry(key, localizations.get(language, {}), language)
            if converted is None and has_count:
                # Android would pick the English form by the plural rules of this language.
                raise TextError(f"{key} [{language}]: a text with a count needs a translation")
            if converted is None:
                notes.append(f"{key}: no text in {language}, both apps show English")
                continue
            if converted[1] != base[1]:
                raise TextError(
                    f"{key} [{language}]: {_signature_text(converted[1])}; "
                    f"English has {_signature_text(base[1])}"
                )
            for name, xml in converted[0].items():
                if name in files[language]:
                    raise TextError(f"{key}: the Android name {name} is used twice")
                files[language][name] = xml
    result = {}
    for language, resources in files.items():
        if resources:
            body = "".join(xml for _, xml in sorted(resources.items()))
            result[f"{folder(language, source)}/{OUTPUT}"] = f"{HEADER}{body}</resources>\n"
    return result, notes


def _refuse_native_copies(root: Path, names: set[str]) -> None:
    """Stop when a hand-written file defines a shared name, in any language or build variant.

    The Android build only reports a second definition in the same folder. One
    in values-ja, or in the resources of a variant, would silently replace the
    shared text there.
    """
    for path in sorted((root / SOURCES).glob("*/res/values*/*.xml")):
        if path.parent.parent == root / RES and path.name == OUTPUT:
            continue
        for node in ElementTree.parse(path).getroot():
            kind = node.get("type") if node.tag == "item" else node.tag
            if kind in ("string", "plurals") and node.get("name") in names:
                raise TextError(f"{node.get('name')}: {path.relative_to(root).as_posix()} defines this name too")


def _no_duplicates(pairs: list[tuple[str, object]]) -> dict:
    result: dict = {}
    for key, value in pairs:
        if key in result:
            raise TextError(f"{key!r} is in the catalog twice")
        result[key] = value
    return result


def run(root: Path, check: bool) -> int:
    try:
        catalog = json.loads((root / CATALOG).read_text(encoding="utf-8"), object_pairs_hook=_no_duplicates)
        files, notes = generate(catalog)
        names = {node.attrib["name"] for text in files.values() for node in ElementTree.fromstring(text)}
        _refuse_native_copies(root, names)
    except (TextError, json.JSONDecodeError, ElementTree.ParseError, OSError) as error:
        print(f"error: {CATALOG}: {error}", file=sys.stderr)
        return 1
    for note in notes:
        print(f"note: {note}")
    res = root / RES
    present = {path.relative_to(res).as_posix(): path for path in res.glob(f"values*/{OUTPUT}")}
    changed = sorted(
        name for name in set(files) | set(present)
        if name not in files or name not in present or present[name].read_bytes() != files[name].encode("utf-8")
    )
    if check:
        for name in changed:
            print(f"error: {RES / name} is out of date; run python3 scripts/generate_android_texts.py", file=sys.stderr)
        return 1 if changed else 0
    for name in changed:
        path = res / name
        if name in files:
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_bytes(files[name].encode("utf-8"))
        else:
            path.unlink()
        print(f"{'wrote' if name in files else 'removed'} {RES / name}")
    return 0


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--check", action="store_true", help="write nothing, exit 1 when a file is out of date")
    return run(ROOT, parser.parse_args().check)


if __name__ == "__main__":
    sys.exit(main())
