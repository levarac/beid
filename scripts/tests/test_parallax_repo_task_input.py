"""PARALLAX_REPO must stay a declared input of the shared test tasks (beid#436).

The variable decides whether the comparison with a Parallax checkout runs. Gradle
does not track environment variables that a test reads. Without the declaration in
``shared/build.gradle.kts``, a change of the variable leaves the task UP-TO-DATE:
the build is green, but the result belongs to the previous checkout or to none.

Nothing else refers to the declaration, so it looks unused. These tests read the
build file and do not start Gradle. They catch the common ways to lose the
declaration, such as deleting it, commenting it out or moving it. They do not
prove that it takes effect: an ``if`` without braces or an early return can still
disable it unnoticed.
"""

import re
import unittest
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parents[2]
SHARED_GRADLE = REPO_ROOT / "shared/build.gradle.kts"

# Strings are matched first, so that "https://..." is not read as a comment.
TOKEN = re.compile(
    r'"""[\s\S]*?"""|"(?:\\.|[^"\\\n])*"|\'(?:\\.|[^\'\\\n])+\'|//[^\n]*|/\*[\s\S]*?\*/|[{}]'
)
EVERY_TEST_TASK = re.compile(r"\btasks\s*\.withType<Test>\(\)\s*\.configureEach\s*$")
DECLARATION = re.compile(
    r'\binputs\s*\.property\(\s*"[^"]+"\s*,'
    r'\s*providers\s*\.environmentVariable\(\s*"PARALLAX_REPO"\s*\)'
    r'\s*\.orElse\(\s*""\s*\)\s*,?\s*\)'
)


def statements_for_every_test_task(build: str) -> str:
    """The code directly in `tasks.withType<Test>().configureEach { ... }`.

    Comments are removed. A nested block is reduced to `{}`, because its code may
    run too late to declare an input, as in `doFirst`, or not at all.
    """
    code = TOKEN.sub(lambda token: " " if token[0].startswith(("//", "/*", '"""')) else token[0], build)
    kept, depth, inside, start = [], 0, False, 0
    for token in TOKEN.finditer(code):
        if token[0] not in ("{", "}"):
            continue
        before = code[start : token.start()]
        if inside and depth == 1:
            kept.append(before)
        if token[0] == "{":
            if depth == 0:
                inside = EVERY_TEST_TASK.search(before) is not None
            depth += 1
        else:
            depth -= 1
        start = token.end()
    return "{}".join(kept)


def declares_parallax_repo(build: str) -> bool:
    return DECLARATION.search(statements_for_every_test_task(build)) is not None


class SharedBuildFileTest(unittest.TestCase):
    def test_comparison_tracks_the_checkout_at_the_same_path(self) -> None:
        build = SHARED_GRADLE.read_text()
        self.assertIn('inputs.property("parallaxCheckout", checkoutHead)', statements_for_every_test_task(build))
        self.assertIn('dir("../../parallax")', build)
        self.assertIn('commandLine("git", "-C", checkout, "rev-parse", "--show-toplevel", "HEAD^{commit}")', build)
        self.assertIn('}.standardOutput.asText', build)

    def test_an_empty_override_is_distinct_from_an_absent_one(self) -> None:
        code = statements_for_every_test_task(SHARED_GRADLE.read_text())
        self.assertIn('inputs.property("parallaxRepoConfigured", providers.environmentVariable("PARALLAX_REPO").isPresent)', code)

    def test_every_test_task_declares_parallax_repo_as_an_input(self) -> None:
        self.assertTrue(
            declares_parallax_repo(SHARED_GRADLE.read_text(encoding="utf-8")),
            "shared/build.gradle.kts no longer declares PARALLAX_REPO as an input of its test "
            "tasks, so Gradle reuses an old result when the variable changes and the Parallax "
            "comparison silently does not run. Put this directly in "
            "`tasks.withType<Test>().configureEach { ... }`: inputs.property(\"parallaxRepo\", "
            "providers.environmentVariable(\"PARALLAX_REPO\").orElse(\"\")). If another form "
            "has the same effect, prove it with Gradle and update EVERY_TEST_TASK or DECLARATION in "
            "this test.",
        )


class DeclarationRuleTest(unittest.TestCase):
    """The rule on small build files, in both directions."""

    DECLARED = (
        "tasks.withType<Test>().configureEach {\n"
        '    systemProperty("docs", "https://example.invalid/{")\n'
        "    inputs.property(\n"
        '        "parallaxRepo",\n'
        '        providers.environmentVariable("PARALLAX_REPO").orElse(""),\n'
        "    )\n"
        '    testLogging { events("failed") }\n'
        "}\n"
    )

    def changed(self, old: str, new: str) -> str:
        self.assertEqual(1, self.DECLARED.count(old), old)
        return self.DECLARED.replace(old, new)

    def test_a_declaration_is_accepted_however_it_is_laid_out(self) -> None:
        one_line = 'inputs.property("x", providers.environmentVariable("PARALLAX_REPO").orElse(""))'
        for name, build in {
            "as in the repository": self.DECLARED,
            "one line, another property name":
                "tasks.withType<Test>().configureEach { " + one_line + " }",
            "after a nested block":
                'tasks.withType<Test>().configureEach {\n testLogging { events("failed") }\n '
                + one_line + "\n}",
            "in a second block for the test tasks":
                "tasks.withType<Test>().configureEach { useJUnit() }\n"
                "tasks.withType<Test>().configureEach { " + one_line + " }",
            "a line break before .configureEach":
                self.changed("<Test>().configureEach", "<Test>()\n    .configureEach"),
            "a line break before .property":
                self.changed("inputs.property(", "inputs\n        .property("),
            "a comment inside it":
                self.changed('"parallaxRepo",\n', '"parallaxRepo", // read by the comparison\n'),
        }.items():
            with self.subTest(name):
                self.assertTrue(declares_parallax_repo(build), build)

    def test_a_declaration_without_effect_is_refused(self) -> None:
        declaration = self.DECLARED[
            self.DECLARED.index("    inputs.property(") : self.DECLARED.index("    testLogging")
        ]
        for name, build in {
            "removed": self.changed(declaration, ""),
            "only in raw text": self.changed(declaration, 'val example = """' + declaration + '"""'),
            "commented out line by line":
                self.changed(declaration, re.sub(r"(?m)^", "//", declaration.rstrip("\n")) + "\n"),
            "commented out as a block": self.changed(declaration, "/*\n" + declaration + "*/\n"),
            "moved into doFirst": self.changed(declaration, "doFirst {\n" + declaration + "}\n"),
            "moved to other tasks": self.changed("withType<Test>()", "withType<Copy>()"),
            "moved out of the block": self.changed(declaration, "") + declaration,
            "another variable": self.changed('"PARALLAX_REPO"', '"PARALLAX_REF"'),
            "a constant value":
                self.changed('providers.environmentVariable("PARALLAX_REPO").orElse("")', '""'),
        }.items():
            with self.subTest(name):
                self.assertFalse(declares_parallax_repo(build), build)


if __name__ == "__main__":
    unittest.main()
