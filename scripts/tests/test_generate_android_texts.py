"""The shared texts reach Android without a loss, and the committed files are current."""

import contextlib
import io
import json
import re
import tempfile
import unittest
import xml.etree.ElementTree as ElementTree
from pathlib import Path

from scripts import generate_android_texts as texts

REPO_ROOT = Path(__file__).resolve().parents[2]


def unit(value: str, state: str = "translated") -> dict:
    return {"stringUnit": {"state": state, "value": value}}


def plural(**forms: str) -> dict:
    return {"plural": {form: unit(value) for form, value in forms.items()}}


def count(number: int, **forms: str) -> dict:
    return {"argNum": number, "formatSpecifier": "lld", "variations": plural(**forms)}


def catalog(**entries: dict) -> dict:
    return {
        "sourceLanguage": "en",
        "version": "1.0",
        "strings": {key: {"extractionState": "manual", "localizations": value} for key, value in entries.items()},
    }


def resources(content: str) -> dict:
    result = {}
    for node in ElementTree.fromstring(content):
        if node.tag == "plurals":
            result[node.attrib["name"]] = {item.attrib["quantity"]: item.text for item in node}
        else:
            result[node.attrib["name"]] = node.text
    return result


def shown(content: str, name: str, *arguments: object) -> str:
    """The text that Android shows for arguments, for texts without escapes."""
    def value(match: re.Match) -> str:
        return "%" if match[0] == "%%" else str(arguments[int(match[1]) - 1])
    text = resources(content)[name]
    if isinstance(text, dict):  # English rules
        text = text["one" if arguments[0] == 1 and "one" in text else "other"]
    return re.sub(r"%%|%([0-9]+)\$[sd]", value, text)


class RepositoryTest(unittest.TestCase):
    def test_the_committed_files_are_current(self) -> None:
        with contextlib.redirect_stderr(io.StringIO()) as errors:
            code = texts.run(REPO_ROOT, check=True)
        self.assertEqual(code, 0, errors.getvalue())


class ConversionTest(unittest.TestCase):
    def english(self, value: str) -> str:
        files, _ = texts.generate(catalog(sample={"en": unit(value)}))
        return resources(files["values/shared_texts.xml"])["sample"]

    def test_placeholders_get_a_number_and_the_android_type(self) -> None:
        self.assertEqual(self.english("%@ at %@"), "%1$s at %2$s")
        self.assertEqual(self.english("%2$@ has %1$lld, %3$.1f"), "%2$s has %1$d, %3$.1f")
        self.assertEqual(self.english("%lld%% of %@"), "%1$d%% of %2$s")

    def test_characters_with_a_meaning_in_android_are_escaped(self) -> None:
        self.assertEqual(self.english("Couldn't say \"no\" \\ <b> & more"), "Couldn\\'t say \\\"no\\\" \\\\ <b> & more")
        self.assertEqual(self.english("@home"), "\\@home")
        self.assertEqual(self.english("?"), "\\?")
        self.assertEqual(self.english("one\ntwo"), "one\\ntwo")
        self.assertEqual(self.english(" outer "), '" outer "')

    def test_a_second_language_with_other_plural_forms_and_another_order(self) -> None:
        files, notes = texts.generate(catalog(
            home_counts={
                "en": {
                    **unit("%#@records@ · %#@events@"),
                    "substitutions": {
                        "records": count(1, one="%arg record", other="%arg records"),
                        "events": count(2, one="%arg event", other="%arg events"),
                    },
                },
                "ja": {
                    **unit("%#@events@、%#@records@"),
                    "substitutions": {
                        "records": count(1, other="記録%arg件"),
                        "events": count(2, other="イベント%arg件"),
                    },
                },
            },
            later={"en": unit("Not yet translated")},
            title={"en": unit("%1$@ in %2$@"), "ja": unit("%2$@の%1$@")},
        ))
        self.assertEqual(set(files), {"values/shared_texts.xml", "values-ja/shared_texts.xml"})
        self.assertEqual(resources(files["values/shared_texts.xml"]), {
            "home_counts": "%1$s · %2$s",
            "home_counts_records": {"one": "%1$d record", "other": "%1$d records"},
            "home_counts_events": {"one": "%1$d event", "other": "%1$d events"},
            "later": "Not yet translated",
            "title": "%1$s in %2$s",
        })
        self.assertEqual(resources(files["values-ja/shared_texts.xml"]), {
            "home_counts": "%2$s、%1$s",
            "home_counts_records": {"other": "記録%1$d件"},
            "home_counts_events": {"other": "イベント%1$d件"},
            "title": "%2$sの%1$s",
        })
        self.assertEqual(notes, ["later: no text in ja, both apps show English"])

    def test_languages_with_more_plural_forms_than_english(self) -> None:
        files, _ = texts.generate(catalog(sessions={
            "en": {"variations": plural(one="%lld session", other="%lld sessions")},
            "pl": {"variations": plural(one="%lld sesja", other="%lld sesji", few="%lld sesje", many="%lld sesji")},
            "pt-BR": {"variations": plural(one="%lld sessão", many="%lld de sessões", other="%lld sessões")},
        }))
        polish = resources(files["values-pl/shared_texts.xml"])["sessions"]
        self.assertEqual(list(polish.items()), [
            ("one", "%1$d sesja"), ("few", "%1$d sesje"), ("many", "%1$d sesji"), ("other", "%1$d sesji"),
        ])
        self.assertEqual(
            list(resources(files["values-pt-rBR/shared_texts.xml"])["sessions"]), ["one", "many", "other"]
        )

    def test_a_sentence_with_two_counts_shows_each_count_in_its_place(self) -> None:
        files, _ = texts.generate(catalog(home={
            "en": {
                **unit("%#@records@ · %#@events@"),
                "substitutions": {
                    "records": count(1, one="%arg record", other="%arg records"),
                    "events": count(2, one="%arg event (%%2$d)", other="%arg events"),
                },
            },
            "ja": {
                **unit("%#@events@、%#@records@"),
                "substitutions": {"records": count(1, other="記録%arg件"), "events": count(2, other="イベント%arg件")},
            },
        }))
        for language, expected in (("values", "2 records · 1 event (%2$d)"), ("values-ja", "イベント1件、記録2件")):
            with self.subTest(language=language):
                content = files[f"{language}/shared_texts.xml"]
                parts = (shown(content, "home_records", 2), shown(content, "home_events", 1))
                self.assertEqual(shown(content, "home", *parts), expected)

    def test_folders_of_languages_with_a_script_or_a_numeric_region(self) -> None:
        self.assertEqual(texts.folder("es-419", "en"), "values-b+es+419")
        self.assertEqual(texts.folder("zh-Hans", "en"), "values-b+zh+Hans")
        self.assertEqual(texts.folder("zh-Hant-TW", "en"), "values-b+zh+Hant+TW")


class RefusalTest(unittest.TestCase):
    def refuses(self, pattern: str, **localizations: dict) -> None:
        entry = {key.replace("_", "-"): value for key, value in localizations.items()}
        with self.assertRaisesRegex(texts.TextError, pattern):
            texts.generate(catalog(sample=entry))

    def test_a_placeholder_that_differs_from_english(self) -> None:
        self.refuses("1: d; English has text with placeholders 1: s", en=unit("%@ left"), ja=unit("残り%lld"))
        self.refuses("placeholders none", en=unit("%@ left"), ja=unit("残り"))

    def test_plural_forms(self) -> None:
        self.refuses("en needs one, other", en={"variations": plural(other="%lld days")})
        two = {"variations": plural(one="%lld day", other="%lld days")}
        self.refuses("pl needs one, few, many, other", en=two, pl={"variations": plural(one="%lld", other="%lld")})
        self.refuses("ja needs other", en=two, ja={"variations": plural(one="%lld日", other="%lld日")})
        self.refuses("text with placeholders 1: d", en=two, ja=unit("%lld日"))
        self.refuses("exactly that whole number", en={"variations": plural(one="%lld of %@", other="%lld of %@")})
        self.refuses("exactly that whole number", en={"variations": plural(one="One", other="Many")})
        self.refuses("two types", en={"variations": plural(one="%@ day", other="%lld days")})
        self.refuses("a text with a count needs a translation", en=two, ja={})
        self.refuses("exactly that whole number", en={
            **unit("%#@a@"), "substitutions": {"a": count(1, one="%2$lld", other="%2$lld")},
        })

    def test_the_counts_of_a_sentence_keep_their_name_and_argument(self) -> None:
        def sentence(records: int, events: int) -> dict:
            return {**unit("%#@records@ · %#@events@"), "substitutions": {
                "records": count(records, other="%arg"), "events": count(events, other="%arg"),
            }}

        english = sentence(1, 2)
        for node in english["substitutions"].values():
            node["variations"] = plural(one="%arg", other="%arg")
        self.refuses("counts events: 2, records: 1", en=english, ja=sentence(2, 1))
        only_records = sentence(1, 2)
        del only_records["substitutions"]["events"]
        self.refuses("no forms for the count 'events'", en=english, ja=only_records)
        self.refuses("does not use the count events", en=english, ja={**sentence(1, 2), **unit("%#@records@")})
        self.refuses("does not use the count events", en={**english, **unit("%#@records@ · %%#@events@")})
        self.refuses("the count events twice", en={**english, **unit("%#@events@, %#@records@, %#@events@")})
        self.refuses("argument 2 is a count", en={**english, **unit("%#@records@ · %#@events@ %2$@")})
        self.refuses("the sentence is not", en=english, ja={"substitutions": sentence(1, 2)["substitutions"]})
        self.refuses("two counts use the same argument", en=english, ja=sentence(1, 1))
        english["substitutions"]["events"]["argNum"] = 0
        self.refuses("argNum starts at 1", en=english)
        short = sentence(1, 2)
        short["substitutions"]["events"]["formatSpecifier"] = "d"
        self.refuses("formatSpecifier of a count is lld", en=short)

    def test_texts_that_the_two_apps_would_show_differently(self) -> None:
        self.refuses("Markdown", en=unit("**bold**"))
        self.refuses("unknown placeholder", en=unit("%x"))
        self.refuses("unknown placeholder", en=unit("100%"))
        self.refuses("unknown placeholder", en=unit("%d days"))
        self.refuses("leave a number out", en=unit("%2$@"))
        self.refuses("control characters", en=unit("a\rb"))
        self.refuses("without a placeholder", en=unit("100%%"))
        self.refuses("some placeholders have a number", en=unit("%1$@ %@"))
        self.refuses("two types", en=unit("%1$@ %1$lld"))
        self.refuses("only plural", en={"variations": {"device": {"ipad": unit("a")}}})
        self.refuses("no forms for the count", en=unit("%#@days@"))
        self.refuses("%arg", en=unit("%arg days"))

    def test_an_unknown_language_and_a_missing_english_text(self) -> None:
        self.refuses("add its plural forms", en=unit("a"), sv=unit("b"))
        self.refuses("no English text", ja=unit("b"))
        self.refuses("no English text", en=unit("a", state="new"))

    def test_keys(self) -> None:
        for key in ("Check again", "home.title", "Home"):
            with self.subTest(key=key), self.assertRaisesRegex(texts.TextError, "small letters"):
                texts.generate(catalog(**{key: {"en": unit("a")}}))
        loose = catalog(sample={"en": unit("a")})
        del loose["strings"]["sample"]["extractionState"]
        with self.assertRaisesRegex(texts.TextError, "manual"):
            texts.generate(loose)

    def test_a_count_and_a_text_with_the_same_android_name(self) -> None:
        with self.assertRaisesRegex(texts.TextError, "used twice"):
            texts.generate(catalog(
                home={"en": {**unit("%#@days@"), "substitutions": {"days": count(1, one="%arg", other="%arg")}}},
                home_days={"en": unit("a")},
            ))


class FilesTest(unittest.TestCase):
    def run_quietly(self, root: Path, check: bool) -> tuple[int, str]:
        with contextlib.redirect_stdout(io.StringIO()), contextlib.redirect_stderr(io.StringIO()) as errors:
            code = texts.run(root, check)
        return code, errors.getvalue()

    def test_check_finds_edited_missing_and_left_over_files(self) -> None:
        with tempfile.TemporaryDirectory() as name:
            root = Path(name)
            source = root / texts.CATALOG
            source.parent.mkdir(parents=True)
            source.write_text(json.dumps(catalog(sample={"en": unit("a"), "ja": unit("b")})), encoding="utf-8")
            code, errors = self.run_quietly(root, check=True)
            self.assertEqual((code, errors.count("out of date")), (1, 2))
            self.assertFalse((root / texts.RES).exists())
            self.assertEqual(self.run_quietly(root, check=False)[0], 0)
            self.assertEqual(self.run_quietly(root, check=True), (0, ""))

            edited = root / texts.RES / "values/shared_texts.xml"
            edited.write_text(edited.read_text(encoding="utf-8").replace(">a<", ">c<"), encoding="utf-8")
            self.assertIn("values/shared_texts.xml is out of date", self.run_quietly(root, check=True)[1])

            source.write_text(json.dumps(catalog(sample={"en": unit("a")})), encoding="utf-8")
            self.assertIn("values-ja/shared_texts.xml is out of date", self.run_quietly(root, check=True)[1])
            self.assertEqual(self.run_quietly(root, check=False)[0], 0)
            self.assertFalse((root / texts.RES / "values-ja/shared_texts.xml").exists())
            self.assertEqual(self.run_quietly(root, check=True), (0, ""))

    def test_a_hand_written_file_must_not_define_a_shared_name(self) -> None:
        with tempfile.TemporaryDirectory() as name:
            root = Path(name)
            source = root / texts.CATALOG
            source.parent.mkdir(parents=True)
            source.write_text(json.dumps(catalog(sample={"en": unit("a")})), encoding="utf-8")
            self.assertEqual(self.run_quietly(root, check=False)[0], 0)
            for folder in ("main/res/values", "main/res/values-ja", "labDebug/res/values"):
                native = root / texts.SOURCES / folder / "strings.xml"
                native.parent.mkdir(parents=True, exist_ok=True)
                for node in ('<string name="sample">b</string>', '<item type="string" name="sample">b</item>'):
                    native.write_text(f"<resources>{node}</resources>", encoding="utf-8")
                    with self.subTest(folder=folder, node=node):
                        code, errors = self.run_quietly(root, check=True)
                        self.assertEqual(code, 1)
                        self.assertIn(f"{folder}/strings.xml defines this name too", errors)
                native.write_text('<resources><string name="other">b</string></resources>', encoding="utf-8")
                self.assertEqual(self.run_quietly(root, check=True), (0, ""))

    def test_a_key_that_is_in_the_catalog_twice(self) -> None:
        with tempfile.TemporaryDirectory() as name:
            source = Path(name) / texts.CATALOG
            source.parent.mkdir(parents=True)
            source.write_text('{"strings": {"a": {}, "a": {}}}', encoding="utf-8")
            code, errors = self.run_quietly(Path(name), check=True)
            self.assertEqual(code, 1)
            self.assertIn("twice", errors)


if __name__ == "__main__":
    unittest.main()
