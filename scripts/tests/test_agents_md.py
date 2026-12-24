import re
import unittest
from pathlib import Path


AGENTS_MD = Path(__file__).resolve().parents[2] / "AGENTS.md"
MAX_LINES = 120


class AgentsMdTests(unittest.TestCase):
    """Every agent reads AGENTS.md in every session, so it holds rules only."""

    def setUp(self):
        self.lines = AGENTS_MD.read_text(encoding="utf-8").splitlines()

    def offending(self, pattern):
        return [f"AGENTS.md:{number}: {line}" for number, line in enumerate(self.lines, 1)
                if re.search(pattern, line)]

    def test_is_in_english(self):
        self.assertEqual(self.offending(r"[\u3040-\u30ff\u3400-\u9fff]"), [],
                         "Write AGENTS.md in English.")

    def test_has_no_history(self):
        self.assertEqual(self.offending(r"\b20\d\d-\d\d-\d\d\b|#\d+\b"), [],
                         "State the rule as it is today. Dates, issues and pull requests "
                         "belong in the commit message.")

    def test_stays_short(self):
        self.assertLessEqual(len(self.lines), MAX_LINES,
                             "Move details to a file under docs/ and link it, or turn the "
                             "rule into a check and delete the line.")


if __name__ == "__main__":
    unittest.main()
