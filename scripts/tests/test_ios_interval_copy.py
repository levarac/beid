"""Check what iOS shows and speaks, including literal keys and plural forms."""

import json
from pathlib import Path
import re
import unittest


ROOT = Path(__file__).resolve().parents[2]
APP = ROOT / "ios/Beid"


def english_values(node):
    if isinstance(node, dict):
        if "stringUnit" in node:
            yield node["stringUnit"]["value"]
        for child in node.values():
            yield from english_values(child)


class IntervalCopyTest(unittest.TestCase):
    def test_ios_uses_interval_in_both_catalogs(self):
        sources = "\n".join(path.read_text() for path in APP.rglob("*.swift"))
        shared_symbols = set(re.findall(r"\bSharedTexts\s*\.\s*(\w+)", sources))
        shared = ROOT / "texts/SharedTexts.xcstrings"
        for catalog in (APP / "Localizable.xcstrings", shared):
            for key, entry in json.loads(catalog.read_text())["strings"].items():
                if catalog == shared:
                    # Android still uses some texts that iOS no longer references.
                    first, *rest = key.split("_")
                    symbol = first + "".join(word.capitalize() for word in rest)
                    if symbol not in shared_symbols:
                        continue
                english = entry.get("localizations", {}).get("en", {})
                for text in list(english_values(english)) or [key]:
                    with self.subTest(catalog=catalog.name, key=key):
                        # A substitution such as %#@windows@ names a variable.
                        # Its actual plural forms are checked separately.
                        copy = re.sub(r"%#@\w+@", "", text)
                        self.assertNotRegex(copy, r"(?i)\bwindows?\b", "Use interval for recorded time")

    def test_selected_interval_device_label_is_localized(self):
        strings = json.loads((APP / "Localizable.xcstrings").read_text())["strings"]
        self.assertIn("DEVICES IN THIS INTERVAL", strings.keys(), "Missing selected interval label")

    def test_session_measurements_pluralize_intervals_independently(self):
        strings = json.loads((APP / "Localizable.xcstrings").read_text())["strings"]
        english = strings["eventDetail.session.measurements"]["localizations"]["en"]
        self.assertEqual(english["stringUnit"]["value"], "%#@devices@ · %#@windows@")
        count = english["substitutions"]["windows"]
        self.assertEqual(count["argNum"], 2)
        plural = count["variations"]["plural"]
        self.assertEqual(plural["one"]["stringUnit"]["value"], "%arg interval")
        self.assertEqual(plural["other"]["stringUnit"]["value"], "%arg intervals")
