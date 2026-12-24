import re
import unittest
from pathlib import Path


AGENTS_MD = Path(__file__).resolve().parents[2] / "AGENTS.md"
MAX_LINES = 120
JAPANESE = re.compile(r"[\u3040-\u30ff\u3400-\u9fff]")
# A date, or the number of an issue or pull request. Links to a heading, such as
# guide.md#2 or (#2), and six-digit colors are neither. A three-digit color looks
# like an issue number, so write it with six digits.
HISTORY = re.compile(r"\b20\d\d-\d\d-\d\d\b|(?<!\.md)(?<!\]\()#\d{1,5}\b")


class AgentsMdTests(unittest.TestCase):
    """Every agent reads AGENTS.md in every session, so it holds rules only."""

    def setUp(self):
        self.lines = AGENTS_MD.read_text(encoding="utf-8").splitlines()

    def matching(self, pattern):
        return [f"AGENTS.md:{number}: {line}" for number, line in enumerate(self.lines, 1)
                if pattern.search(line)]

    def test_has_no_japanese_text(self):
        self.assertEqual(self.matching(JAPANESE), [], "Write AGENTS.md in English.")

    def test_has_no_dates_and_no_issue_numbers(self):
        self.assertEqual(self.matching(HISTORY), [],
                         "State the rule as it is today. Dates, issues and pull requests "
                         "belong in the commit message.")

    def test_stays_short(self):
        self.assertLessEqual(len(self.lines), MAX_LINES,
                             "Move details to a file under docs/ and link it, or turn the "
                             "rule into a check and delete the line.")

    def test_history_pattern(self):
        for text in ("Since 2026-09-03 it holds.", "See #123.", "Fixed in beid#662.", "A rule (#7)."):
            with self.subTest(text=text):
                self.assertRegex(text, HISTORY)
        for text in ("Use #000000.", "See [the step](guide.md#2).", "See [below](#2).",
                     "Write `Closes #N`."):
            with self.subTest(text=text):
                self.assertNotRegex(text, HISTORY)


if __name__ == "__main__":
    unittest.main()
