# Localization Process

- **Source language**: English (`en`). All user-facing strings are authored
  in English in code; `ios/project.yml`'s `options.developmentLanguage` is
  `en` and is the single source of truth for the development region — do
  not set a development region anywhere else.
- **Target locales**: `en` only. Settled by owner decision 2026-08-21
  (`DECISIONS.md`, MTG 2026-08-20); this supersedes the 2026-08-19 `en`+`ja`
  reduction, which itself replaced an unratified 5-locale proposal. ASC notes
  and store listings are `en-US` only to match.
  - **The localization mechanism stays in place.** Shipping one locale is not
    licence to hardcode copy: user-facing text still goes through the String
    Catalog (iOS) / string resources (Android), never inline in a view, so
    adding a locale later is configuration rather than a rewrite. The
    design-system rule that components take `LocalizedStringResource` or
    `LocalizedStringKey` (never `String`) is what makes that true.
  - The `ja` entries removed on 2026-08-21, and the `zh-Hans`/`es`/`fr`
    entries removed on 2026-08-19, are recoverable from git history if the
    target set ever widens again. Nothing human-reviewed was lost — every
    removed translation was a machine draft left at `needs_review`.

### Texts that both apps show

A text that the iOS app and the Android app show for the same purpose is
written once, in `texts/SharedTexts.xcstrings`. This also holds for new texts:
when both apps get one, it goes there and not into the two native files. A
check cannot find two new texts that say the same in different words.

To add or change a shared text:

1. Edit the catalog. The key is the Android resource name, such as
   `clock_preflight_retry`. Keep `"extractionState": "manual"`, or Xcode may
   remove the key. Write a comment for translators.
2. Run `python3 scripts/generate_android_texts.py` and commit the XML files
   that it writes (`values/shared_texts.xml`, and `values-<language>/` once
   there is a second language). Do not edit those files by hand.
3. Use the text. iOS: `Text(.SharedTexts.clockPreflightRetry)` or
   `String(localized: .SharedTexts.clockPreflightRetry)`. Xcode makes these
   names from the catalog, so a wrong name or argument type fails the build.
   Android: `stringResource(R.string.clock_preflight_retry)`.

- One count in a text is a plural variation in the catalog and `<plurals>` on
  Android. A sentence with two counts uses the substitutions of the catalog.
  Android then has the sentence as `<string name="key">` and one
  `<plurals name="key_<count>">` for each count, and the caller puts them
  together.
- The script stops on what it cannot convert, such as a missing plural form, a
  placeholder that differs from the English text, Markdown, or a name that a
  hand-written XML file already has. Without a translation both apps show
  English, and the script prints a note. A text with a count must be
  translated in every language that the catalog has, because Android chooses
  the plural form by the language of the device.
- Placeholders are `%@`, `%lld` for whole numbers, and `%f` or `%.1f`.
- For a new language, add its plural forms to `PLURAL_FORMS` in the script.
- Repository sanity fails when the committed XML files are out of date
  (`scripts/tests/test_generate_android_texts.py`).

Texts of one app stay in its own files: steps in the system settings,
permissions, and screens that the other app does not have. The same English
words with another purpose are not a shared text.

### Texts of the iOS app only

This section and "Agent workflow" are for `Localizable.xcstrings`. The advice
on comments, plural forms, joined fragments and the order of arguments holds
for shared texts too.

- **SwiftUI String Catalogs** (`Localizable.xcstrings`), one per target,
  living next to the target's sources (e.g.
  `ios/Beid/Localizable.xcstrings` for the `Beid` target). Xcode
  auto-extracts strings from `Text("...")` and `String(localized:)` call
  sites into the catalog on build — you do not hand-maintain key lists.
- **MUST:** Design-system components that display localizable text take
  `LocalizedStringResource` or `LocalizedStringKey`, never `String`. A shared
  text needs `LocalizedStringResource`, because only that type knows which
  catalog it comes from; a component changes to it with its first shared text,
  and calls with a literal text stay as they are. Genuinely dynamic runtime
  data must use an explicitly named verbatim API so it cannot be mistaken for
  copy.
- **Key conventions** — two allowed forms, chosen by reuse:
  - **Literal English sentence as key** (the default, e.g.
    `Text("Get Started")`) for one-off view copy that appears in exactly one
    place. Cheapest to write and read; if the English changes, the key
    changes with it, which is correct for text with no reuse.
  - **Explicit reverse-DNS-ish key** via
    `String(localized: "welcome.cta.title", defaultValue: "Get Started")`
    for strings that are reused across views, or that are parameterized
    (interpolated values, plurals). Reason: a literal-English key that
    contains a `%@`/`%lld` placeholder is fragile — editing the surrounding
    English sentence silently orphans every existing translation of it,
    because the key *is* the sentence. An explicit key decouples the
    translation unit's identity from its current English wording, so
    translators' work survives English copy edits.
  - Rule of thumb: if you're about to write the same `Text("...")` in a
    second place, or the string takes an interpolated argument, switch it
    to an explicit key.
- **Translator context**: every string whose meaning isn't obvious from the
  English alone (short button labels, ambiguous nouns, anything with a
  placeholder) gets a `comment:` — e.g.
  `String(localized: "Seal", comment: "Verb: the user's action to finalize and store a collected proof, not a noun/wax-seal reference.")`.
  Comments are for translators, not developers; state what the word means
  or does in context, not why the code is structured the way it is.
- **Pluralization**: use String Catalog plural variants (`.stringsdict`-style
  variation keyed by `plural`), not manual `count == 1 ? ... : ...` string
  branching in Swift. Author the base string with a `%lld` (or `%d`)
  placeholder and let each locale supply its own plural rule in the
  catalog — `ja` has no plural forms and just needs the `other` variant
  filled.
- **Never concatenate localized fragments.** `Text(a) + Text(" ") + Text(b)`
  or string-concatenating two `String(localized:)` results breaks word
  order and grammar in most target locales. Compose one full sentence per
  string, using format specifiers for the parts that vary.
- **Format specifiers use positional arguments** for any string with more
  than one interpolated value, e.g.
  `String(localized: "%1$@ found %2$d nearby peers", ...)`, not positional
  `%@ %d` — different locales may need to reorder the arguments in
  translation, which positional specifiers allow and bare ordinal ones
  don't.

### Agent workflow

When an agent adds or changes user-facing copy that only the iOS app shows
(for shared texts, see above):

1. Write the English string in code (literal or explicit key, per the rule
   above), with a translator `comment:` if the meaning isn't self-evident.
2. Build the target once **in Xcode.app** so Xcode syncs the new/changed
   key(s) into `Localizable.xcstrings`. **`xcodebuild` from the CLI does
   not perform this sync** — verified 2026-08-09: the compiler emits
   `.stringsdata` matching your source edits, but the step that merges
   those keys back into the checked-in catalog does not run without
   Xcode.app. The failure is quiet — the build succeeds and the catalog
   silently lacks the key — so do not treat a green CLI build as evidence
   the catalog is in sync. With CLI only, hand-edit
   `Localizable.xcstrings` (it is plain JSON) to match your source edits,
   then rebuild to confirm no regression.
3. In the same PR, fill translations for all target locales in the
   catalog. A machine-drafted translation is acceptable as a starting
   point, but every machine-drafted entry MUST be left in (or set to) the
   catalog's `needs_review` state, not `translated` — `needs_review` is the
   explicit marker that a human/translator pass is still owed.
4. Add this line to the PR description checklist:
   `- [ ] Localized strings: all target locales present in Localizable.xcstrings (needs_review OK, missing OK, broken key NOT OK)`

**Untranslated strings fall back to English automatically** (standard
String Catalog / `Bundle.localizedString` behavior) — a locale missing a
translation for a given key is never a crash or a build failure, only a
review item to close out later. This is what makes "translate in the same
PR, machine-draft acceptable" safe: an incomplete translation degrades
gracefully to English rather than blocking or breaking the build.

### Testing

- Run the app under a specific language without changing the system
  language: Xcode scheme editor → Run → Options → **App Language**, or from
  the CLI, launch args `-AppleLanguages (ja) -AppleLocale ja_JP`.
- Length/truncation checks no longer have a `ja` axis (2026-08-21: `en` only),
  but keep the pseudo-locale check below — it is what catches truncation
  without depending on any one real translation. Historical note: `ja` was
  the longest-string outlier in this set, so the pseudo-locale double-length
  case is now the only guard against that class of bug. CJK glyphs and English-length
  assumptions interact badly, and `ja` is often among the longest
  string-length outliers in this string set (e.g. header labels, primary
  CTAs).
- Also check the **pseudo-locale double-length** case (a string catalog
  variant or debug locale with every string doubled in length, no real
  translation) to catch truncation/wrapping bugs independent of any one
  real language's actual translation quality.
- Check **Dynamic Type** interaction: enable a large accessibility text
  size (Settings → Accessibility → Display & Text Size → Larger Text) while
  on a longer-string locale (`ja` or pseudo-locale) — the two axes compound
  and surface truncation that neither alone would.

### What NOT to localize

- **DemoEvent fixture data** (event names, fake peer labels, etc. in
  `ios/Beid/Models/DemoEvent.swift` and friends): localize it. Treat DemoEvent
  strings as regular user-visible copy rather than internal test fixtures:
  they are what a human sees on the golden walkthrough, and that walkthrough
  is what demos and reviews the product. Do not special-case DemoEvent strings
  out of the catalog.

  **DemoEvent is not reachable in a shipping build, so do not describe it as
  the App Review path.** Release configurations hardwire
  `SensingCoordinator.useDemoEventMode` to a getter returning `false` with a
  no-op setter, so assignments have no effect; `ios/README.md` says the same
  and adds that an App Review walkthrough in a shipping build "needs its own
  deliberate, reviewed release mechanism", which does not exist yet.
  Walkthroughs run from Debug builds. This paragraph previously cited
  `ios/README.md` as authority for the opposite claim, which that file has
  never made.
- Debug-only / developer-facing strings (console logs, `#if DEBUG` internal
  labels, SwiftUI `#Preview` titles) are not user-facing and are not part of
  the target locale set.

### Relationship to DESIGN.md

`DESIGN.md` (design-system contract; landing separately, see its §15
"Copywriting Voice") owns tone and vocabulary in **English** — word choice
("collected"/"sealed", never "minted"), sentence case, no exclamation marks,
the forbidden-term list (`NFT`, `token`, `on-chain`, `gas`, `mint`,
`airdrop`, `web3`), and the error-message formula. Translations MUST
preserve the *register* DESIGN.md establishes (quiet, precise, no
overclaiming) even though the literal forbidden-term list is
English-specific — each target locale needs its own equivalent-term check
(e.g. the "mint" ban maps to `鋳造`/`ミント` in `ja`, not just the English
string "mint"). When DESIGN.md and this section conflict on copy tone vs.
mechanism, DESIGN.md governs tone/vocabulary and this section governs the
localization mechanism — they are not meant to overlap.
