"""The privacy manifest and the App Store privacy answers declare the same data.

``ios/Beid/PrivacyInfo.xcprivacy`` is what the shipping app tells Apple it
collects. ``docs/app-store/privacy-labels.md`` holds the planned answers for App
Store Connect. They are two copies of one fact, so a change to one that skips
the other is a silent disagreement between the app and the store page. These
tests read the collected-data table in the markdown and fail when it differs
from the manifest in a data type, a linked-to-identity flag, a tracking flag, a
purpose, or the app-wide tracking declaration.
"""

import copy
import plistlib
import re
import unittest
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parents[2]
MANIFEST = REPO_ROOT / "ios/Beid/PrivacyInfo.xcprivacy"
LABELS = REPO_ROOT / "docs/app-store/privacy-labels.md"

COLLECTED_HEADING = "## 申告する収集データ"
OVERALL_HEADING = "### 全体の宣言"

TYPE_COLUMN = "マニフェストの値"
LINKED_COLUMN = "ユーザーに紐づく"
TRACKING_COLUMN = "トラッキング"
PURPOSE_COLUMN = "目的"
KEY_COLUMN = "マニフェストのキー"
VALUE_COLUMN = "値"

YES_NO = {"Yes": True, "No": False}


def _table_after(text: str, heading: str) -> list[dict[str, str]]:
    """Rows of the first markdown table under ``heading``, keyed by header cell."""
    lines = text.splitlines()
    try:
        start = lines.index(heading)
    except ValueError:
        raise AssertionError(f"heading not found in {LABELS.name}: {heading!r}") from None
    table: list[list[str]] = []
    for line in lines[start + 1:]:
        if line.startswith("|"):
            table.append([cell.strip() for cell in line.strip().strip("|").split("|")])
        elif table:
            break
    if len(table) < 3:
        raise AssertionError(f"no table rows under {heading!r}")
    header, _separator, *rows = table
    for row in rows:
        if len(row) != len(header):
            raise AssertionError(f"row has {len(row)} cells, header has {len(header)}: {row!r}")
    return [dict(zip(header, row)) for row in rows]


def _tokens(cell: str) -> list[str]:
    return re.findall(r"`([^`]+)`", cell)


def _yes_no(cell: str, what: str) -> bool:
    if cell not in YES_NO:
        raise AssertionError(f"{what} must be Yes or No, got {cell!r}")
    return YES_NO[cell]


def parse_labels(text: str) -> tuple[list[dict[str, object]], dict[str, str]]:
    collected = []
    for row in _table_after(text, COLLECTED_HEADING):
        tokens = _tokens(row[TYPE_COLUMN])
        if len(tokens) != 1:
            raise AssertionError(f"one manifest value per row, got {row[TYPE_COLUMN]!r}")
        collected.append({
            "type": tokens[0],
            "linked": _yes_no(row[LINKED_COLUMN], LINKED_COLUMN),
            "tracking": _yes_no(row[TRACKING_COLUMN], TRACKING_COLUMN),
            "purposes": sorted(_tokens(row[PURPOSE_COLUMN])),
        })
    overall = {}
    for row in _table_after(text, OVERALL_HEADING):
        keys, values = _tokens(row[KEY_COLUMN]), _tokens(row[VALUE_COLUMN])
        if len(keys) != 1 or len(values) != 1:
            raise AssertionError(f"one key and one value per row, got {row!r}")
        if keys[0] in overall:
            raise AssertionError(f"duplicate overall key: {keys[0]}")
        overall[keys[0]] = values[0]
    return collected, overall


def parse_manifest(data: bytes) -> tuple[list[dict[str, object]], dict[str, str]]:
    plist = plistlib.loads(data)
    collected = [
        {
            "type": entry["NSPrivacyCollectedDataType"],
            "linked": entry["NSPrivacyCollectedDataTypeLinked"],
            "tracking": entry["NSPrivacyCollectedDataTypeTracking"],
            "purposes": sorted(entry["NSPrivacyCollectedDataTypePurposes"]),
        }
        for entry in plist["NSPrivacyCollectedDataTypes"]
    ]
    overall = {
        "NSPrivacyTracking": "true" if plist["NSPrivacyTracking"] else "false",
        "NSPrivacyTrackingDomains": "[]" if not plist["NSPrivacyTrackingDomains"] else "non-empty",
    }
    return collected, overall


def differences(
    manifest: tuple[list[dict[str, object]], dict[str, str]],
    labels: tuple[list[dict[str, object]], dict[str, str]],
) -> list[str]:
    """Human-readable disagreements; empty when the two declare the same data."""
    found: list[str] = []
    manifest_rows = {row["type"]: row for row in manifest[0]}
    label_rows = {row["type"]: row for row in labels[0]}
    for rows, where in ((manifest[0], "the manifest"), (labels[0], "the table")):
        types = [row["type"] for row in rows]
        for duplicate in sorted({t for t in types if types.count(t) > 1}):
            found.append(f"{duplicate} appears more than once in {where}")
    for name in sorted(manifest_rows.keys() - label_rows.keys()):
        found.append(f"{name} is in the manifest but not in the table")
    for name in sorted(label_rows.keys() - manifest_rows.keys()):
        found.append(f"{name} is in the table but not in the manifest")
    for name in sorted(manifest_rows.keys() & label_rows.keys()):
        for field in ("linked", "tracking", "purposes"):
            if manifest_rows[name][field] != label_rows[name][field]:
                found.append(
                    f"{name} {field}: manifest {manifest_rows[name][field]!r}, "
                    f"table {label_rows[name][field]!r}"
                )
    for key in sorted(manifest[1].keys() | labels[1].keys()):
        if manifest[1].get(key) != labels[1].get(key):
            found.append(f"{key}: manifest {manifest[1].get(key)!r}, table {labels[1].get(key)!r}")
    return found


class PrivacyLabelsMatchManifestTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls) -> None:
        cls.manifest = parse_manifest(MANIFEST.read_bytes())
        cls.labels = parse_labels(LABELS.read_text(encoding="utf-8"))

    def test_the_table_and_the_manifest_declare_the_same_collected_data(self) -> None:
        self.assertEqual(differences(self.manifest, self.labels), [])

    def test_diagnostics_build_declares_six_linked_types_for_app_functionality(self) -> None:
        expected = [
            {
                "type": "NSPrivacyCollectedDataType" + suffix,
                "linked": True,
                "tracking": False,
                "purposes": ["NSPrivacyCollectedDataTypePurposeAppFunctionality"],
            }
            for suffix in (
                "OtherDataTypes", "UserID", "OtherUsageData", "DeviceID",
                "OtherDiagnosticData", "ProductInteraction",
            )
        ]
        for rows, overall in (self.manifest, self.labels):
            self.assertCountEqual(rows, expected)
            self.assertEqual(overall, {"NSPrivacyTracking": "false", "NSPrivacyTrackingDomains": "[]"})

    def test_both_sides_are_read_and_not_empty(self) -> None:
        """A parser that finds nothing would make the comparison pass for free."""
        self.assertGreaterEqual(len(self.manifest[0]), 1)
        self.assertGreaterEqual(len(self.labels[0]), 1)
        self.assertEqual(set(self.manifest[1]), {"NSPrivacyTracking", "NSPrivacyTrackingDomains"})
        self.assertTrue(all(row["purposes"] for row in self.labels[0]))


class DisagreementIsReportedTest(unittest.TestCase):
    """The comparison has to notice each kind of drift, or it protects nothing."""

    @classmethod
    def setUpClass(cls) -> None:
        cls.manifest = parse_manifest(MANIFEST.read_bytes())
        cls.labels = parse_labels(LABELS.read_text(encoding="utf-8"))

    def mutated(self, change) -> tuple[list[dict[str, object]], dict[str, str]]:
        rows, overall = copy.deepcopy(self.labels)
        change(rows, overall)
        return rows, overall

    def test_a_type_missing_from_the_table(self) -> None:
        labels = self.mutated(lambda rows, _o: rows.pop())
        self.assertTrue(any("not in the table" in d for d in differences(self.manifest, labels)))

    def test_a_type_missing_from_the_manifest(self) -> None:
        def add(rows, _overall):
            rows.append({"type": "NSPrivacyCollectedDataTypeContacts", "linked": True,
                         "tracking": False, "purposes": ["NSPrivacyCollectedDataTypePurposeAppFunctionality"]})
        labels = self.mutated(add)
        self.assertTrue(any("not in the manifest" in d for d in differences(self.manifest, labels)))

    def test_a_flipped_linked_flag(self) -> None:
        def flip(rows, _overall):
            rows[0]["linked"] = not rows[0]["linked"]
        labels = self.mutated(flip)
        self.assertTrue(any("linked" in d for d in differences(self.manifest, labels)))

    def test_a_flipped_tracking_flag(self) -> None:
        def flip(rows, _overall):
            rows[0]["tracking"] = not rows[0]["tracking"]
        labels = self.mutated(flip)
        self.assertTrue(any("tracking" in d for d in differences(self.manifest, labels)))

    def test_a_different_purpose(self) -> None:
        def change(rows, _overall):
            rows[0]["purposes"] = ["NSPrivacyCollectedDataTypePurposeAnalytics"]
        labels = self.mutated(change)
        self.assertTrue(any("purposes" in d for d in differences(self.manifest, labels)))

    def test_an_app_wide_tracking_declaration_that_differs(self) -> None:
        def change(_rows, overall):
            overall["NSPrivacyTracking"] = "true"
        labels = self.mutated(change)
        self.assertTrue(any("NSPrivacyTracking" in d for d in differences(self.manifest, labels)))

    def test_a_row_edited_in_the_markdown_text_is_read(self) -> None:
        """End to end: change the document text, not the parsed rows."""
        text = LABELS.read_text(encoding="utf-8")
        edited = text.replace("`NSPrivacyCollectedDataTypeUserID` | Yes", "`NSPrivacyCollectedDataTypeUserID` | No", 1)
        if edited == text:
            self.fail("the User ID row moved; update this test")
        self.assertTrue(differences(self.manifest, parse_labels(edited)))

    def test_duplicate_tracking_declaration(self):
        text = LABELS.read_text(encoding="utf-8")
        tracking = next(line for line in text.splitlines() if "| `NSPrivacyTracking` |" in line)
        edited = text.replace(tracking, tracking.replace("`false`", "`true`") + "\n" + tracking)
        with self.assertRaisesRegex(AssertionError, "duplicate.*NSPrivacyTracking"):
            parse_labels(edited)

    def test_a_missing_heading_is_an_error_not_an_empty_pass(self) -> None:
        with self.assertRaises(AssertionError):
            parse_labels("# nothing here\n")


if __name__ == "__main__":
    unittest.main()
