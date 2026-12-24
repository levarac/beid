import unittest

from scripts.tests.shell_lines import shell_command_lines


COMMAND = "xcodebuild test -scheme Beid"


class ShellCommandLinesTests(unittest.TestCase):
    def lines(self, block):
        return [line.strip() for line in shell_command_lines(block)]

    def test_a_continued_line_is_one_command(self):
        self.assertIn(COMMAND, [" ".join(line.split()) for line in
                                self.lines("set -eu\nxcodebuild test \\\n  -scheme Beid\n")])

    def test_here_document_text_is_not_a_command(self):
        for opener, end in (("cat <<'EOF'", "EOF"), ("cat <<EOF", "EOF"),
                            ('cat <<"EOF"', "EOF"), ("cat <<-EOF", "\tEOF")):
            with self.subTest(opener=opener):
                self.assertEqual(self.lines(f"{opener}\n{COMMAND}\n{end}\n"), [opener])

    def test_the_command_after_two_here_documents_is_read(self):
        block = f"cat <<ONE <<'TWO'\nfirst\nONE\nsecond\nTWO\n{COMMAND}\n"
        self.assertEqual(self.lines(block)[-1], COMMAND)

    def test_a_quoted_operator_does_not_open_a_here_document(self):
        self.assertIn(COMMAND, self.lines(f"echo '<<' EOF\n{COMMAND}\n"))

    def test_a_quoted_text_over_several_lines_stays_together(self):
        self.assertNotIn(COMMAND, self.lines(f'echo "text\n{COMMAND}\n"\n'))

    def test_a_comment_is_not_a_command(self):
        self.assertNotIn(COMMAND, self.lines(f"# {COMMAND}\n"))


if __name__ == "__main__":
    unittest.main()
