# Beid Design System Contract

This document is the design contract for all beid UI. It is written for two
audiences at once: human designers and AI coding agents. It covers all SwiftUI
UI in `ios/Beid/`, previews, empty states, in-app artwork, and the review
criteria applied to UI PRs.

**[This opening paragraph is itself the exact gap beid#339 was filed
over: it names "all beid UI" as scope in sentence one, then describes
coverage only in SwiftUI/`ios/Beid/` terms — the word "Android" appears
nowhere in it. Left as written per this task's instructions (existing
text is not reworded); see the new "Platform scope" note below and
`docs/decisions/issue-339-design-md-android-scope.md` for whether/how
Android's coverage gets stated here.]**

**Rule language.** Rules use RFC-style keywords:

- **MUST** / **MUST NOT** — hard requirement; violating PRs are rejected.
- **FORBIDDEN** — a concrete, greppable pattern that must not appear.
- **SHOULD** — default; deviation needs a stated reason in the PR.
- **MAY** — explicitly allowed.

**Proposal tags.** Brand-defining values start as
`PROPOSAL — Ken ratification pending` and lose the tag when ratified. On
2026-07-10 Ken ratified the palette direction, the tone thesis, all four
motifs, and the locale set (see §C decision log). Remaining `PROPOSAL` tags
mark the values still genuinely undecided (type ramp choice, exact secondary
hex values). Structural and enforcement rules carry no tag and are not
pending.

> **Annotation 2026-09-22 (owner decision, beid#627).** Flat 2b was
> adopted ([decision record](docs/decisions/issue-627-flat-2b.md)). The
> ratified palette direction is superseded (§5), and the type ramp
> PROPOSAL is superseded by Flat 2b's bundled families (§6).
> The tone thesis, the four motifs and the Japanese term decision were
> not overturned, although the locale set has since narrowed to `en` only
> (§15).

**Flat 2b (2026-09-22).** Where this document says "Superseded
2026-09-22", the old rule is quoted verbatim with its provenance and the
new rule follows. Every such block cites
[`docs/decisions/issue-627-flat-2b.md`](docs/decisions/issue-627-flat-2b.md)
(below: "D-627"), which also holds the numbered **Open items** referenced
throughout.

**Platform scope — open decision (beid#339).** Whether this contract binds
Android as written, or iOS is source-of-truth and Android follows/adapts,
is an owner decision that has **not** been made yet, and it is **not**
decided anywhere in this document. See
[`docs/decisions/issue-339-design-md-android-scope.md`](docs/decisions/issue-339-design-md-android-scope.md)
for the two options and their costs. Independent of how that decision
resolves, every section and rule below now carries one of three labels:
**Platform-neutral**, **iOS-specific mechanism — Android counterpart
named**, or **iOS-only as written — do not apply verbatim to Android**.
These labels classify what a rule's *content* says and whether an Android
mechanism exists for it today; they do not by themselves decide whether
Android is *held* to a "Platform-neutral" rule with the same MUST/FORBIDDEN
weight iOS is — that weighting is exactly the open decision above.

---

## 0. Source of Truth

> **Platform scope:** iOS-specific mechanism — Android counterpart named.
> The "rules vs. values" principle is platform-neutral; the table below
> names concrete iOS files, so each row gets its own Android counterpart
> immediately after it (verified against current Android source, not by
> analogy).
>
> **Flat 2b (2026-09-22; Android foundation 2026-11-18):** the Flat 2b
> authority below bound iOS first (owner: iOS first). Until 2026-11-18
> Android's theme files implemented the superseded values, which was not a
> violation while no Android follow-up was scheduled. On 2026-11-18 the
> owner started that follow-up, design foundation first (DECISIONS.md,
> 2026-11-18). Android's `ui/theme/` now carries the Flat 2b foundation:
> the 13 Library colors and the 17 `DS.Color` roles under iOS's names
> (`Color.kt`); a single appearance with no dark palette (`Theme.kt`); the
> `DS.Space`/`DS.Radius` values, including `pageMargin` 24,
> `emptyBlockVertical`, `emptyBlock` and `nowCard` (`Spacing.kt`); and the
> eight iOS font files bundled byte-identical as static cuts
> (`res/font/`, licences in `assets/licenses/`) with the 17 Library text
> styles and 8 roles under iOS's names and values (`Type.kt`). Two
> typography choices are Android's own, by decision (DECISIONS.md,
> 2026-11-18): line heights take the spec value on every API level, and
> sizes are plain `sp`, without emulating Apple's text-style curves (§6).
> Still missing on Android: some Flat 2b screens
> (missing screens and Flat 2b layouts); the Flat 2b components
> (`Button/Primary`, `Row/List`, `Row/KeyValue`, `Label/Section`,
> `Block/Empty`); the `DS.Size`/`DS.Layout`/`DS.Onboarding`/`DS.Motion`
> tokens that belong to those; and the behavior changes (a user-started
> scan on Home, background sensing after Close). The bindingness question
> in `docs/decisions/issue-339-design-md-android-scope.md` is not decided
> by this change either.

DESIGN.md documents **rules**; repo artifacts hold **values**.

**Flat 2b is the design authority (owner decision 2026-09-22, beid#626 /
beid#627, [D-627](docs/decisions/issue-627-flat-2b.md)).** Figma file
`xf2uFHceIYg0h0gJndUkmI` ("Beid - Native"):

- **Flat 2b — Library** (node `189-2`) is the authority for **values**:
  the color variable collection `Flat 2b / Color`, the text styles, and
  the components.
- **The 1.1 screen specification** is the authority for **layouts and
  behavior**: Fixed v2 is the base, with v3–v5 deltas applied in order.
  The final specification wins when an earlier screen disagrees. Where the
  shipped 1.1 app differs from it on purpose, the shipped behavior stands
  and the specification follows later (maintainer decision 2026-12-11,
  §17 C; the differences are recorded in §§11 and 15). Now owns
  current actions; Records owns saved records and events. On iOS, each
  nearby candidate card carries its own full-width `Join` button and the
  card content does not join (`ios/Beid/Views/CollectionHomeView.swift:413`;
  the card-as-control of #858, 2026-11-23, was replaced on 2026-11-30, see
  "Now guidance exception (iOS, #930)" below). The button is enabled after
  registry verification, and the card retains the 20pt
  `DS.Radius.nowCard`. Now's instruction tile is the
  specification's DO THIS NOW tile shown without that label, as plain text
  with no fill or border (`ios/Beid/Views/CollectionHomeView.swift:759`).
  Records shows one Attendance per event, preserving its stored recording
  sessions inside the existing detail routes.
- The earlier Flat 2b Screens and Liquid Glass-era Fixed layouts are
  historical input only; the latter is distinct from the Fixed v2 base.
- The product name is **beid**. "SenseProof" on the Flat 2b board and in
  its spec is the designer's mistake, not a rename (owner, 2026-09-22).

| Artifact | Canonical for |
| --- | --- |
| Figma "Flat 2b — Library" (`189-2`) | Design values: colors, text styles, components |
| The 1.1 screen specification, Fixed v2 plus v3–v5 deltas | Screen layouts and behavior |
| `ios/Beid/DesignSystem/Tokens.swift` | The `DS` namespace: all color/space/radius/size/font/motion tokens and artwork generators — what ships, and the only place code reads values |
| `ios/Beid/DesignSystem/Colors.xcassets` | Color values: the 13 Library variables, each a single-appearance colorset named after its Library variable (since #628, §4/§5). The app does not follow the OS appearance: the app target's Info.plist sets `UIUserInterfaceStyle` to `Light` (#632, §14) |
| `.swiftlint.yml` (repo root) | Enforcement rules for banned raw values |
| DESIGN.md (this file) | Semantics, usage rules, tone, review criteria |
| Figma "Minimal v4" board | Historical visual input only (superseded by Flat 2b, 2026-09-22) |

**Library → repository mapping.** DS token and component *names* are not
decided here: §4's rule (names describe role, not appearance) still
applies, so Library names such as `semantic/red` do not become `DS` names
verbatim.

| Library | Repository home | Decided in |
| --- | --- | --- |
| Color collection `Flat 2b / Color` (13 variables, §5) | `DS.Color` + `Colors.xcassets`; also the fate of the 8 old color tokens with no Flat 2b counterpart | #628 (names and fates: §5) |
| Text styles (Display / Title / Body / Label Mono, §6) | `DS.Font` + bundled font files | #629 |
| `Button/Primary` | SwiftUI primary-button component (replaces the §10 CTA pattern) | not assigned to an issue yet (none of #628–#644 names it) |
| `Row/List`, `Row/KeyValue`, `Label/Section` | SwiftUI row / key-value / section-label components | not assigned to an issue yet (none of #628–#644 names it) |
| `Block/Empty` | `BeidEmptyBlock` (`ios/Beid/DesignSystem.swift`), the dashed empty-state frame (§8) | #630 (2026-09-23) |
| `Bar/Nav` | Text-only navigation row — **not built** since Flat 2b v2 (2026-10-15): the navigation bar is the OS's (§12) | #631, #732 |
| `Sigil/Mini` | The mini form of the Sigil generator | #633 |

Not components in the Library (raw nodes, spec §7): the sensing graph,
the window bar, the timeline bar, the stacked bar chart, the black
now-sensing card, the session row and the Account sheet. Their homes are
decided by #634 (graph, window bar), #635 (card), #639/#640 (timeline,
chart, session row) and #642 (sheet).

**What was read, and when.** Figma is not versioned in this repository,
so a later disagreement must be traceable to a Figma edit rather than
argued from memory. The file was read on **2026-09-22** through the
Figma API (`get_metadata` / `get_variable_defs`) while this change was
prepared:

- File key `xf2uFHceIYg0h0gJndUkmI`; "Flat 2b — Library" node `189-2`;
  "Flat 2b — Screens" node `183-2`.
- Library components (7): `Button/Primary` (Size=Large 354×56,
  Size=Small 140×52), `Row/List`, `Row/KeyValue`, `Block/Empty`,
  `Label/Section`, `Bar/Nav`, `Sigil/Mini`.
- Color variables: all 13 read directly; they match spec §3.1 exactly
  (listed in §5).
- Text styles observed under "Flat 2b/": Display/60, Display/46,
  Display/Number 40, Display/Address 34, Title/19, Title/17, Title/16,
  Title/15, Body/15, Body/13, Label/Mono 11, Label/Mono 10, Label/Mono 10
  tight, Label/Mono 9, Label/Mono 11 time. Families and weights match spec
  §3.2 (Bricolage Grotesque ExtraBold 800, DM Sans Bold 700 and Regular
  400, DM Mono Medium 500). Letter spacing matches (Mono 8, Mono 9 and 10
  tight 6, Mono 11 time 0; Display −2 / −1.5 / −1). **Not observed** in
  the frames read: Display/52 and Label/Mono 13 value; they are in the
  spec only. Line heights are not stated beyond the spec (the API reports
  mixed units).
- Screens: 22 top-level frames at read time, not 18 — the spec's 18 plus
  four under the heading "メニュー整理で追加した画面" (screens added in a
  menu reorganization): 04c Events — Clock warning, 05c Sensing — Signal
  Lost, 13 Enter Event Code, 14 Venue (iOS). Their existence does not
  settle #644.
- The live copy already differs from the spec copy in places. Both are
  recorded; neither is chosen here:
  - 06: the frame is named "06 Sensing — Sealed" and reads "SEALED · 6
    WINDOWS" / "Proof sealed · 10:00 – 10:30" (spec: "VERIFIED · 6
    WINDOWS").
  - 07: reads "SEALED · VERIFYING" (spec: "VERIFIED ON-CHAIN").
  - 09: still reads "TOKEN ID" and a STATUS value "Verified on-chain".
  - 10 Account Sheet: the Figma code-entry row is **Join event**. The
    frame also shows Bluetooth, How sensing works, What we send, a
    "VENUE · ORGANIZER" group (Broadcast this venue, Serve signed proofs),
    Disconnect wallet, and a "SENSEPROOF 1.0 · 4C99036" footer (the spec
    has 3 rows).
  - 01 Welcome and 10's footer still show "SENSEPROOF" (the product name
    is beid; see above).
- The values in §5/§6 are unaffected: the Library values match the spec.
- `Block/Empty` (node `190:53`) was read again on **2026-09-23** through
  the Figma API for #630: stroke `line-dashed` (a variable alias), weight
  1, align INSIDE, dash pattern [4, 4]; corner radius 16; padding 24
  horizontal and 40 vertical; item spacing 10; no fills. Its
  component description: 「空状態ブロック。破線1px・角丸16。タイトルは等幅大文字、本文は2行まで。」
  `DS.Size.emptyBlockDash` (4) comes from this read.

The spec's own open questions (spec §10: window length, peer cap, the
Rejected report state, AVG SIGNAL display, the Account address typeface,
dark mode) are cross-referenced as **Open item 7** in D-627, owned by
#626 and the screen issues. None is decided here. If a Rejected state is
ever shown as red text on `bg`, it fails AA (3.41:1, §5).

**Android counterparts** (verified against
`android/app/src/main/kotlin/org/levarac/beid/ui/theme/` and
`ui/designsystem/`, 2026-09-07; the theme rows rechecked 2026-11-18):

- `Tokens.swift`'s `DS` namespace → split across three files rather than
  one namespace: `ui/theme/Color.kt` (`BeidPalette` primitives +
  `BeidColorScheme`), `ui/theme/Spacing.kt` (`BeidSpacing`/`BeidRadius`/
  `BeidSize`), `ui/theme/Type.kt` (`BeidFont.Library` styles and
  `BeidFont` roles, mapped into Material3 as `BeidTypography`). Screens
  read through `BeidTheme.colors.*` (`ui/theme/Theme.kt`), the Compose
  analogue of `DS.*` usage.
- `Colors.xcassets`'s colorsets → no asset-catalog equivalent exists on
  Android. `BeidPalette` in `Color.kt` holds the 13 Library colors as
  single `Color(0x...)` constants, and `BeidAppTheme` in `Theme.kt`
  provides the one `BeidColors` scheme — no dark branch (2026-11-18).
- `.swiftlint.yml` → **does not exist yet.** No detekt or ktlint
  configuration exists anywhere under `android/` as of this writing. See
  §16's new enforcement-asymmetry note below — this is not a missing-file
  detail, it is the same gap stated at the enforcement-layer level.
- DESIGN.md (this row) → itself platform-neutral, contingent on the open
  scope decision above.
- Figma "Minimal v4" board → iOS-only as written (see the note on the
  board immediately below); no Android-specific visual input exists in
  this document today.

> **Superseded 2026-09-22 (owner decision, beid#627,
> [D-627](docs/decisions/issue-627-flat-2b.md)).** Flat 2b replaces this
> note: the Library and Screens nodes above are now the authority, not
> historical input. "SenseProof" was never an earlier product name; it is
> the designer's mistake. Previously (authored in `14ebd53`, 2026-07-10,
> with the "historical visual input, not authority" wording from `b65d5c9`,
> 2026-08-08, both NAOE Kenichi; kept for history):
>
> Note on the Figma board: the mock (branded "SenseProof", an earlier name)
> anchors a light minimal look with a blue, Bluetooth-centric accent. This
> document's palette (§5) deviates from that blue deliberately; Ken resolved
> the tension **against** blue on 2026-07-10 (deep ink + quiet teal + violet
> seal adopted). Figma remains historical visual input, not authority for the
> current flow: ratified `docs/specs/` redesigns and the component/screen
> inventory in §§10–11 govern when they differ. Its colors are not tokens.

> **Platform scope:** iOS-only as written. This note is entirely about an
> iOS-only historical mock (SwiftUI-era naming, an iOS palette resolution);
> it makes no claim about Android and none is implied. See #104's
> discussion in `docs/decisions/issue-339-design-md-android-scope.md` for
> whether bringing Android into this document's scope changes that issue's
> reach.

> **Superseded 2026-09-22 (owner decision, beid#627,
> [D-627](docs/decisions/issue-627-flat-2b.md)).** `Tokens.swift` keeps
> the pre-Flat 2b values until #628 lands, so this rule cannot stand
> unchanged. Previously (initial contract, `14ebd53`, NAOE Kenichi,
> 2026-07-10; structural per §C):
>
> - MUST: When this document and `Tokens.swift` disagree on a value, the code
>   is right and this document has drifted — fix the document, and treat the
>   drift as a bug. **[Android counterpart: the same principle, against
>   Android's token homes — `Color.kt`/`Spacing.kt`/`Type.kt` — when this
>   document and those files disagree.]**

- MUST (transition): Until #628, #629, #630, #631 and #632 have landed,
  code that still carries superseded values or components is migration
  debt tracked in those issues, not evidence that this document drifted.
- MUST (steady state, confirmed 2026-09-22): The Flat 2b Library is the
  design authority for values. `Tokens.swift` is canonical for what ships
  and is the only place code reads values. A mismatch between the Library
  and `Tokens.swift` after the migration is a defect to file as an issue,
  not something resolved automatically in either direction. This document
  holds no values of its own, so a mismatch between this document and
  `Tokens.swift` is still fixed in the document.
- MUST: Token excerpts in this document are illustrative; never copy values
  from prose into code. **[Platform-neutral as a principle; applies
  identically once Android values are cited in this document.]**
- FORBIDDEN: Raw color/font/spacing/radius/duration values anywhere in
  `ios/Beid/**` outside `ios/Beid/DesignSystem/`. **[iOS-specific mechanism
  — Android counterpart: the equivalent path-shaped rule would be raw
  values anywhere in `android/app/src/main/kotlin/org/levarac/beid/**`
  outside `ui/theme/` and `ui/designsystem/`. Naming this rule for Android
  is a content classification only — §16's new note states plainly that no
  lint mechanism currently checks it there.]**

## 1. Product Design Thesis

> **Platform scope:** Platform-neutral. The thesis, the "MUST NOT feel
> like" list, and the guest-first wallet-optional requirement are product
> statements about the app, not about SwiftUI — nothing here names an
> iOS API or file.

Ratified (Ken, 2026-07-10) — thesis wording adopted as-is.

> Beid is a quiet field instrument for remembering who was really there.
> It senses, verifies, and seals encounters at real-world events. It should
> feel precise, calm, physical, and slightly ceremonial — like a good
> measuring tool that occasionally performs a small ritual when something
> real is captured.

Beid MUST NOT feel like:

- a crypto dashboard or wallet chrome (no balances, gas, jargon-forward UI),
- a social feed (no engagement loops, badges-as-gamification, streaks),
- a generic event app (no confetti-by-default, no marketing gradients),
- a leaderboard.

For 1.1, Welcome uses Continue and enters Bluetooth setup without a wallet
step. Onboarding and sensing MUST remain coherent without a wallet.

> **Owner resolution, 2026-09-26 (Open item 2,
> [D-627](docs/decisions/issue-627-flat-2b.md)).** Wallet-optional
> onboarding is settled. The MUST above remains binding: 01 Welcome uses
> the guest-first Get Started route, and wallet connection is optional.
> **Superseded for 1.1:** Continue enters Bluetooth setup with no wallet
> step; wallet controls do not belong to onboarding or sensing.

## 2. Non-Negotiables

> **Platform scope:** the *intent* behind every rule below is
> platform-neutral (tokens-not-literals, accessible hit targets, Dynamic
> Type, dark mode, labeled icons, color-plus-symbol, standard containers,
> a capped decorative-symbol size, a documented-exception process). Rules
> 1–4 and 11 name iOS APIs as their *current expression* — Android
> counterparts are named per-rule below. Rule 5's exact number is iOS-only
> as written (see below). None of rules 1–13 has any automated check on
> Android today (§16's new note); on iOS, rules 1–4 have lint plus the
> author's own review, rules 5–12 have only the author's own review, and
> rule 13 alone is test-backed (below) — the independent-review gate
> described later in this document is currently suspended repo-wide
> (`docs/review-gate-suspended.md`).

Rules 1–4 are lint-backed for their *common surface forms*
(`.swiftlint.yml` catches the direct call-site patterns — roughly the 80%
case); values reached through expressions, wrappers, or indirection are
review-level (§16 lists the known long tail). Rules 5–12 are review-level
checks against running UI, previews, or PR metadata — auditable, but not
by grep alone. Rule 13 is in neither category: it is **test-backed**.
`ios/BeidTests/SignalStrengthNeverRecordedTests.swift` (beid#652) goes red
if signal strength reaches persistence, signature input or the submission
payload. That test is the guard; rule 13 records what it guards, and this
document enforces nothing.

1. MUST: All colors in Views come from `DS.Color.*`. FORBIDDEN: `Color(red:`,
   `Color(hue:`, `Color(hex:`, `Color.white/.black/.blue/...`, shorthand
   member colors in `.tint(.blue)` / `.foregroundStyle(.orange)` / `.fill(.green)`,
   and `#RRGGBB` literals — anywhere outside `DesignSystem/`. **[Android
   counterpart: colors come from `BeidTheme.colors.*` (`ui/theme/Color.kt`);
   FORBIDDEN would be `Color(0x...)`/`Color(red = ...)`/Material default
   colors (`Color.White`, `MaterialTheme.colorScheme.*` used as a color
   source instead of `BeidTheme.colors.*`) outside `ui/theme/`. No lint rule
   enforces this on Android today — see §16.]**
2. MUST: All fonts in Views come from `DS.Font.*`. FORBIDDEN: `Font.system(`,
   `.font(.title3...)` shorthand, `.font(.custom(` outside `DesignSystem/`.
   The two native Bluetooth primary actions use system typography (§10).
   **[Android counterpart: fonts come from `MaterialTheme.typography.*` as
   configured by `BeidTypography` (`ui/theme/Type.kt`); FORBIDDEN would be
   a literal `fontSize = N.sp`/`TextStyle(...)` constructed inline outside
   `ui/theme/`.]**
3. MUST: Use `DS.Space.*` for spacing and padding, with the exceptions
   in §7. Numeric literals other than `0` and `1` are FORBIDDEN outside
   `DesignSystem/` and `EventCodeEntryView.Layout` for these values.
   **[Android counterpart: `BeidSpacing.*`
   (`ui/theme/Spacing.kt`); same `0`/`1.dp` hairline exception.]**
4. MUST: Corner radii use `DS.Radius.*`. **[Android counterpart:
   `BeidRadius.*` (`ui/theme/Spacing.kt`) — verified this file also carries
   `BeidRadius.glyph` (24dp). #628 folded `BeidDesign.Radius.glyph` into
   `DS.Radius.glyph`, and #631 removed it from `Tokens.swift` with the
   icons, so `BeidRadius.glyph` is an Android-only token; every other
   `DS.Radius` value, `emptyBlock`/`nowCard` included, has had an equal
   `BeidRadius` value since 2026-11-18 (§8).]**
5. MUST: Every interactive element has a hit region ≥ 44×44 pt
   (`DS.Size.minHitTarget`). **[iOS-only as written: 44×44pt is Apple's
   Human Interface Guidelines minimum, not a unit-converted number.
   Android's own platform accessibility minimum is 48×48dp (Material
   Design) — a different value, not the same value in different units.
   Android has no named token equivalent to `DS.Size.minHitTarget` today:
   `BeidPrimaryButton` hardcodes `heightIn(min = 52.dp)` and
   `BeidSecondaryButton` hardcodes `heightIn(min = 44.dp)`
   (`ui/designsystem/BeidButtons.kt`) — the secondary button's 44dp is
   below Android's own 48dp platform minimum, not just below a
   not-yet-ported iOS number. Flagged here as a discovered fact, not
   fixed — out of scope for this docs-only change.]**
   *Flat 2b note (2026-09-22): unchanged, and it binds the new text-only
   controls (`← EVENTS`, `CLOSE`, `COPY`, …) — an 11pt label still needs a
   44×44pt hit region (§12, #631).* *Flat 2b v2 (2026-10-15): navigation
   items are OS-standard again (§12), so this binds the in-content text
   controls (`COPY`, `PASTE`, `OPEN →`, …).*
6. MUST: All text uses Dynamic Type-compatible fonts (every `DS.Font.*` role
   is built on text styles, not fixed sizes). **[Android counterpart: every
   `BeidTypography` role is a Material3 `TextStyle` reached via
   `MaterialTheme.typography.*`, which scales with the user's Android font
   size setting as plain `sp` — Android does not emulate the Apple
   text-style curves `DS.Font` scales on (DECISIONS.md, 2026-11-18; §6) —
   see `Type.kt`'s own role-mapping table.]**
7. MUST: Every screen renders correctly in the single Flat 2b appearance,
   whatever the OS dark-mode setting is; the app does not follow it (§14,
   #632).

   > **Superseded 2026-09-22 (owner decision, beid#627,
   > [D-627](docs/decisions/issue-627-flat-2b.md)).** Previously (initial
   > contract, `14ebd53`, NAOE Kenichi, 2026-07-10; structural per §C):
   >
   > 7. MUST: Every screen renders correctly in light and dark mode; all
   >    `DS.Color.*` tokens are adaptive asset colors. **[Android counterpart:
   >    the *outcome* (every screen correct in both modes) is platform-neutral;
   >    the *mechanism* differs — Android has no adaptive asset-catalog
   >    equivalent (see §0's new note above), so "adaptive asset colors" as
   >    written does not apply verbatim. Android's actual mechanism is
   >    `BeidAppTheme`'s `if (darkTheme)` branch over `LightBeidColors`/
   >    `DarkBeidColors` (`ui/theme/Theme.kt`).]**
8. MUST: Icon-only buttons have `.accessibilityLabel`. **[Android
   counterpart: `contentDescription` on the `Icon`/`IconButton`, e.g. the
   analogue of `CollectionHomeView`'s "person.crop.circle" account button
   needing "Account" as its accessibility label (§13).]**
   Text controls whose labels read badly aloud also MUST have accessible
   labels (§12 and §13).
9. MUST: State is never conveyed by color alone (verified/warning states pair
   color with a symbol and/or text). **[Platform-neutral principle;
   Android's `BeidStatusPill` already follows it — see §10.]**
   *Flat 2b note (2026-09-22): unchanged, and it binds the semantic status
   dots — every red/amber/green dot is paired with a text label (§5).*
10. MUST: Standard SwiftUI containers first — `NavigationStack`, `TabView`,
    `.sheet`, `.fullScreenCover`, `.alert`, `.confirmationDialog` — before
    any custom chrome. **[iOS-specific mechanism — Android counterpart:
    Compose Navigation (`NavHost`/`composable`, as `AppNavHost.kt` already
    uses), `AlertDialog`, `ModalBottomSheet` before custom chrome. Note:
    Android's current `AccountScreen` is a plain nav-graph destination
    (`Scaffold` + `Column`), not a `ModalBottomSheet` — see §11's Android
    note on the Account pattern for why this is a real shape difference,
    not just an unported detail.]**
11. FORBIDDEN: Decorative `Image(systemName:)` larger than 32 pt (see §12).
    **[iOS-specific mechanism — Android counterpart: the same 32pt/32dp cap
    on a decorative `Icon`/`ImageVector` — see §12's fuller treatment.]**
    *Flat 2b note (2026-09-22): the cap is moot under Flat 2b's no-icons
    rule (§12, #631); symbols still in code until #631 lands remain bound
    by it.*
12. MUST: Any deviation from this document links a decision record in the PR
    (`DesignException: <link or rationale>`). **[Platform-neutral process
    rule; not tied to any iOS API.]**
13. MUST: Signal strength (BLE RSSI) is
    **used for display only, never for any decision** (beid#652). It MAY
    reach the sensing-time drawing (§10's sensing-graph entry, #634) and
    nothing else. FORBIDDEN: signal strength — or any value derived from
    it — in records, in signature input, or in the submission payload.
    **[Android counterpart: the same constraint. Android's radar
    (`SensingRadar`) takes its ring from the shared `radarRing`, and signal
    strength goes nowhere else.]**
    *Backed by `ios/BeidTests/SignalStrengthNeverRecordedTests.swift`
    (beid#652), which goes red if signal strength reaches persistence,
    signature input or the submission payload. The test is the primary
    guard; this rule is the second one, and it is second.*

## 3. Tone and Manner

> **Platform scope:** Platform-neutral for the motif *names and
> meanings*, the do/don't formula, and the voice-register principles —
> none of that is SwiftUI-specific. The "UI use" column and the voice
> registers below name concrete iOS view identifiers as *today's*
> instances of each motif; Android's current screen graph does not have
> one-to-one matching views for several of them (no dedicated
> `SensingView`/`EventFoundView`/`RecordingView`/`CollectionHomeView`/
> `ItemDetailView`/`AccountSheetView` — see §11's Android notes for the
> verified current shape). Treat the motif column as "where this idea
> currently lives on iOS," not as a claim that Android has a matching view
> by that name.

Adjectives don't constrain agents; named motifs do. Each motif names a
recurring visual idea, where it applies, and what it must not decay into.

Ratified (Ken, 2026-07-10) — all four motif names and definitions adopted
as-is.

| Motif | Meaning | UI use | Avoid |
| --- | --- | --- | --- |
| **Encounter Field** | Nearby devices observed over time | `SensingView` pulse rings, proximity/sensing states, scan-flow backgrounds | Radar/sonar clichés, sci-fi neon, spinning sweeps |
| **Record Seal** | An encounter became durable | `RecordingView` entrance ceremony, record card/detail artwork | Generic checkmark-only success, confetti |
| **Ledger Trace** | A verifiable record exists behind this artifact | Metadata rows in `ItemDetailView`, monospaced Record ID | Blockchain jargon, wallet chrome, explorer-link prominence |
| **Event Artifact** | A record is a collectible memory of a real event | `RecordsHomeView` tiles, event recap | NFT-marketplace aesthetics, price/rarity framing |

Concrete do/don't pair (the Records empty state in `RecordsHomeView`):

```
DO:
Empty state uses BeidEmptyState with the dashed DS frame (§10),
title "No records yet",
body "Saved records appear here after sensing.",
grouping remains available in the navigation-bar menu,
background DS.Color.surfaceCanvas.

DON'T:
Image(systemName: "tray") at 48 pt,
generic title "No data",
system blue accent,
or any wallet/crypto iconography.
```

**[Android note: no collection-home empty state exists yet on Android
(no `CollectionHomeView` counterpart — §11). Android's closest analogue,
`RecordsScreen`'s empty state, uses a plain centered `Text` with no icon
and no CTA at all (verified, `RecordsScreen.kt`) — it is not this do/don't
pair's target. For the historical CTA comparison, Android's join
button string is `"Join event"` (`event_join_button`,
`strings.xml`). iOS's `"Sense Event"` button no longer exists (removed
in #635): Now listens for nearby events by itself and offers `"Enter
event code"` (`ios/Beid/Views/CollectionHomeView.swift:283,337`), so
there is no grandfathered string left for the two platforms to share or
differ on; see #24's treatment in
`docs/decisions/issue-339-design-md-android-scope.md`.]**

> **Annotation 2026-09-22 (Flat 2b, beid#627,
> [D-627](docs/decisions/issue-627-flat-2b.md)).** The former example used
> `encounter-field-empty`; Flat 2b replaced that asset with 04b's dashed
> empty block (§8, §12; #635). The current pair above reflects Records
> after #889: its saved-record explanation and toolbar grouping replace
> the historical first-record prompt and "Sense Event" CTA. Specific
> copy, no generic "No data", no system blue, and no wallet/crypto
> iconography remain the rules.
> The four motifs themselves are unchanged. **Open item 6:** the Flat 2b
> sensing graph's concentric rings sit next to Encounter Field's "avoid
> radar/sonar clichés"; that is open, not settled (#634).

Voice registers by moment:

- **Sensing** (`SensingView`, `EventFoundView`): calm, factual, present tense.
  "Listening for nearby events." No exclamation marks.
- **Recording and completion** (`RecordingView`, `SensingSealedView`):
  calm, factual recording status. After a successful stop, “Record saved”
  is the navigation title and starts the subtitle when a time range is
  available. Explain that the Record stays on the device.
- **Recovery** (`SignalLostView`, `BluetoothOffView`): plain instructions,
  no blame, always a way forward.

**[Android note: the voice-register *principle* for each moment is
platform-neutral. Structurally, Android renders Sensing/
EventFound/Recording/SignalLost in one live panel on the Sensing details
page (`ScanFlowScreen`, `ScanFlowScreens.kt`)
rather than one view per moment, so "which screen this register applies
to" does not map view-for-view to iOS — see §11.]**

## 4. Token Architecture

> **Platform scope:** the three-tier *architecture* (primitive → semantic
> → component convention) is platform-neutral. The file names in tier 1
> and the "MUST edit `Tokens.swift`" rule are iOS-specific mechanism — see
> the Android counterparts below each. Android's three tiers verified
> present: primitives (`BeidPalette` in `Color.kt`), semantic tokens
> (`BeidTheme.colors.*`, `BeidSpacing`/`BeidRadius`/`BeidSize`,
> `BeidTypography`), component conventions (§10, e.g. `BeidPanel` uses
> `BeidRadius.card`).

Three tiers:

1. **Primitive values** — hex components in `Colors.xcassets`, numeric
   constants in `Tokens.swift`. Never referenced directly by Views. The
   color primitives are the 13 Flat 2b Library variables (§5), each stored
   as a single-appearance colorset named after its Library variable
   (`ink`, `bg`, `sub`, `line`, `lineDashed`, `tile`, `chartMuted`,
   `onInkSub`, `onInkLine`, `onInkIdle`, `semanticRed`, `semanticAmber`,
   `semanticGreen`; #628). Primitive names follow the Library rather than
   the role-naming rule below, because only `DS.Color` reads them.
   **[Android counterpart: `BeidPalette` in `ui/theme/Color.kt` — the
   `internal object` holding raw `Color(0x...)` constants, never referenced
   directly by screens (verified: screens read `BeidTheme.colors.*`, not
   `BeidPalette.*`).]**
2. **Semantic tokens** — the `DS.*` namespace (`DS.Color.statusOn`,
   `DS.Space.m`, `DS.Size.minHitTarget`, `DS.Font.sectionTitle`,
   `DS.Motion.proofResolve`, `DS.Onboarding.welcomeTitleGap`). This
   is the only tier Views may use, with the spacing exceptions in §7.
   `DS.Color` names a role. Several roles may point at one primitive
   (`textPrimary` and `actionPrimary` are both `ink`, §5). **[Android counterpart:
   `BeidTheme.colors.statusOn`, `BeidSpacing.m`, `BeidTypography`'s
   roles via `MaterialTheme.typography.*`. Two gaps verified, not
   invented: Android has no named token equivalent to `DS.Size.minHitTarget`
   (§2 rule 5) and no motion-token namespace equivalent to `DS.Motion.*`
   exists under `ui/theme/` — Android's motion/spring usage (§9) is not
   yet centralized the way `DS.Motion` centralizes iOS's.]**
3. **Component conventions** — per-component token bindings documented in
   §10 (e.g. proof cards use `DS.Radius.card`). **[Android counterpart:
   the same §10 component list, e.g. `BeidPanel`/`BeidNumberedStepList`
   use `BeidRadius.card` — verified in `ui/designsystem/BeidPanel.kt` and
   `BeidNumberedStepList.kt`.]**

Rules:

- MUST: New semantic tokens are added by editing `Tokens.swift` (+ a colorset
  in `Colors.xcassets` for colors) *and* the token table in §17 in the same PR.
  **[Android counterpart: editing the relevant `ui/theme/*.kt` file (there
  is no per-color "colorset" step to mirror, since Android has no
  asset-catalog equivalent — see §0) and the §17 token table in the same
  PR — a rule this document does not yet state for Android because §17's
  table today has no Android column (see §17's own note below).]**
- MUST: Token names describe role, not appearance (`statusOn`, not
  `semanticGreen`). **[Platform-neutral naming principle; Android's existing
  names already follow it (the 17 `DS.Color` role names, e.g. `statusOn`,
  `actionPrimary` — verified `Color.kt`, 2026-11-18).]**
- SHOULD: Prefer reusing an existing semantic token over adding a near-
  duplicate; introduce a new one only when the *role* is genuinely new.
  **[Platform-neutral.]**
- MAY: Introduce a DTCG `tokens.json` upstream source later if design-tool
  sync becomes real; until then Swift + xcassets are canonical. **[iOS-only
  as written: names a specific future iOS-side format; no Android claim is
  made or implied.]**

## 5. Color

> **Platform scope:** iOS-specific mechanism — Android counterpart named.
> The palette direction, hex values, and role/allowed/forbidden semantics
> are platform-neutral content; "adaptive asset colorset" is an iOS-only
> mechanism (§0). Verified against `ui/theme/Color.kt` (2026-11-18):
> Android's `BeidPalette` holds the 13 Library colors below with the same
> hex values, and `BeidColorScheme` the 17 `DS.Color` roles under the same
> names, each mapped onto the same primitive as on iOS. The old roles #628
> removed on iOS (`surfaceRaised`, `signalActive`, `signalWarning`,
> `proofSeal`, `labelOnWarning`, `labelOnSeal`) were removed on Android on
> 2026-11-18, their uses moved as the #628 list below says;
> `DS.Color.statusCaution` never had an Android counterpart.
>
> **Flat 2b (2026-09-22; Android 2026-11-18):** the Flat 2b palette below
> bound iOS first (owner: iOS first); Android has carried it since
> 2026-11-18 (§0). An Android use the #628 list did not settle was
> decided on 2026-11-18 (DECISIONS.md): the dot of `BeidStatusPill`'s
> Android-only `Neutral` tone is `textPrimary`, with the meaning carried
> by its label.

**Flat 2b palette (owner decision 2026-09-22, beid#627,
[D-627](docs/decisions/issue-627-flat-2b.md)).** Principles (spec §2):

- **The live-session panel is ink; page and navigation appearance remain stable.**
  On Now and Sensing, a compact, clearly bounded ink panel carries the live
  session through listening, detection, recording and signal loss. Only its
  labels and measurements change with the phase. Page, navigation bar,
  status bar and tab bar remain light. Stop stays on the light page, outside
  scrolling content, using the normal primary button. The iOS Account sheet
  uses the system grouped background throughout (beid#1102).
- **Black, white and grays only**, plus **three semantic colors**:
  red = destructive / off, amber = verifying / pending, green = active / on.
  The iOS dots below also mark errors and warnings.
- **No per-event colors.** An event's identity is its Sigil's shape (§12,
  #633), never a hue.

Library variables (collection `Flat 2b / Color`). Hex values are
illustrative (§0: never copy values from prose into code). The primitive
colorset carries the Library variable's name (§4 tier 1); the DS tokens
are named by role (§4), so one variable may back several tokens (#628).

| Library variable | Hex | Role | Allowed use | Forbidden use | DS token |
| --- | --- | --- | --- | --- | --- |
| `ink` | `#0B0B0F` | Ink; the "now" ground | Text, primary button fill, live-session panel and sheet ground, Sigil | Decorative fills unrelated to "now" | `textPrimary` (text and marks on the page ground); `actionPrimary` (`Button/Primary` Tone=Primary fill, app-level tint); `labelOnActionInverse` (label on an `actionInverse` fill) |
| `bg` | `#FFFFFF` | Page ground | Screen ground; text and Sigil on `ink` | — | `surfaceCanvas` (page ground); `labelOnActionPrimary` (label on an `actionPrimary` fill); `actionInverse` (`Button/Primary` Tone=Inverse fill, on ink panels and the ink sheet) |
| `sub` | `#6E6E78` | Secondary text on `bg` | Secondary text, section labels | Primary CTAs | `textSecondary` |
| `line` | `#ECECF1` | Hairline | 1 pt row and list dividers | Text | `strokeHairline` |
| `line-dashed` | `#C9C9CF` | Empty-state frame | Dashed 1 pt empty-block frame | Text | `strokeEmptyState` |
| `tile` | `#F2F2F4` | Gray tile | Timeline track, gray tiles, the open row in Records (§11) | Text | `surfaceTile` |
| `chart-muted` | `#D9D9DE` | Chart "detected" | "Detected" bars in charts | Text | `chartDetected` |
| `on-ink/sub` | `#8E8E96` | Secondary text on `ink` | Secondary text on black, past window bars with detections | Text on `bg` | `textSecondaryOnInk` |
| `on-ink/line` | `#2A2A31` | Hairline on `ink` | Dividers, graph rings, empty or future window bars on black | Text | `strokeHairlineOnInk` |
| `on-ink/idle` | `#5C5C66` | Idle node on `ink` | Detected-only nodes on black | Text | `graphNodeIdle` |
| `semantic/red` | `#FF453A` | Destructive / off | Disconnect wallet; Bluetooth OFF dot and symbol; iOS code-entry problems; Venue broadcast problems | Any other meaning; text on `bg` | `statusOff` |
| `semantic/amber` | `#FF9F0A` | Verifying / pending | Report VERIFYING dot; iOS clock warnings, unsent records and unsaved pack | Any other meaning; text on `bg` | `statusPending` |
| `semantic/green` | `#30D158` | Active / on | Bluetooth ACTIVE dot | Any other meaning; text on `bg` | `statusOn` |

That is 17 `DS.Color` tokens over 13 primitives. `surfaceCanvas`,
`textPrimary`, `textSecondary`, `strokeHairline` and `actionPrimary` kept
their names; `statusOn` and `statusOff` kept their names and took the
green and red values; the other ten are new.

**Removed by #628 (2026-09-23)** — old tokens with no Flat 2b counterpart,
and where their uses went:

- `signalActive` — Flat 2b has one ink and no motif accents, so screen
  tints use `actionPrimary`. The Sensing line uses a `statusOn` dot.
- `signalWarning` — screen tints use `actionPrimary`. Its dots:
  `BeidStatusPill` `.sensingPaused` uses `statusPending` (waiting for the
  signal to return; nothing was turned off); the venue radio's `.failed`
  uses `statusOff` (the radio is not transmitting; the paired text says
  why).
- `proofSeal` — tints use `actionPrimary`; text and icons use
  `textPrimary`. A sealed record is none of on / pending / off.
- `statusCaution` — error text and warning icons use `textPrimary`: Flat
  2b has no "error" color, and red text on `bg` fails AA (3.41:1). The
  radio's `.waitingForBluetooth` and `.advertisingRequested` dots use
  `statusPending`, its `.stopped` dot `statusOff`. On iOS, a
  refused event code and the problems that Venue broadcast reports (link,
  camera, saved pack, refresh, Bluetooth) use `statusOff` dots, and the rule
  below the refused code or link takes the same color, as does the small
  cross on the Bluetooth off illustration. Venue broadcast on Android uses the
  same dots, but its link field keeps its border color. An unsaved pack and, on
  Now, records waiting to be sent, a clock out of sync and an unavailable
  clock check use `statusPending` dots, as does Signal lost on Sensing. Other refusals and failures outside the listed
  states use `textPrimary`.
- `labelOnWarning` — no warning fill remains; the CTA label is
  `labelOnActionPrimary`.
- `labelOnSeal` — it already had no call sites.
- `surfaceRaised` — its light value was `bg`'s, and Flat 2b has no raised
  elevation (§8); its one use takes `surfaceCanvas`.

`statusOn` and `statusOff`, the other two of the eight old tokens #628 had
to decide, were mapped rather than removed: they are now `semantic/green`
and `semantic/red`. Dots keep them; their text uses moved to
`textPrimary`, and `statusOff`'s neutral-gray "not yet available" text
moved to `textSecondary` (the old `statusOff` was already a neutral gray,
close to `sub`).

Contrast, **measured** (WCAG 2.x relative luminance, 2026-09-22; spec §9's
two stated figures are wrong — see D-627):

| Pair | Ratio | | Pair | Ratio |
| --- | --- | --- | --- | --- |
| `ink` on `bg` | 19.64:1 | | `semantic/red` on `ink` | 5.77:1 |
| `sub` on `bg` | 5.04:1 | | `semantic/amber` on `ink` | 9.56:1 |
| `sub` on `tile` | 4.51:1 | | `semantic/green` on `ink` | 9.72:1 |
| `on-ink/sub` on `ink` | 6.04:1 | | `semantic/red` on `bg` | 3.41:1 |
| `ink` on `tile` | 17.57:1 | | `semantic/amber` on `bg` | 2.06:1 |
| | | | `semantic/green` on `bg` | 2.02:1 |

Rules:

- MUST: Only the Library colors above, through the `DS.Color.*` tokens
  named in the table. No per-event or per-proof hue.
- MUST: Use each semantic color only for the states listed in this section
  and in §17.
- MUST (forced by §13's AA MUST, which is unchanged): semantic colors are
  **indicators**. A semantic color may be **text only on `ink`**, where it
  passes AA (e.g. "Disconnect wallet" in red on the black Account sheet).
  On `bg` it is a non-text indicator (a dot, or the rule and the cross named
  above), always paired with a text
  label (§2 rule 9). Amber and green dots on `bg` are also under 3:1, so
  the paired text carries the meaning.
- Call sites follow this as **dots carry color, words carry meaning**:
  `statusOn`, `statusPending` and `statusOff` color a status dot (or a
  shape standing in for one) and never text on `bg`; the word beside the
  dot uses `textPrimary` or `textSecondary`. They may color text only on
  `ink`, where the ratios above pass §13's AA MUST.
- MUST: The primary CTA is an `ink` fill with a `bg` label (§10,
  `Button/Primary` Tone=Primary): `actionPrimary` with
  `labelOnActionPrimary`.
- `sub` on `tile` passes AA with almost no margin (4.51:1); a change to
  either value puts §13's AA MUST at risk.
- Open item 4 (D-627): `chart-muted` bars on `bg` (1.41:1) and
  `on-ink/idle` nodes on `ink` (2.97:1) are under WCAG 1.4.11's 3:1 for
  non-text. Frame 11 locally blends `textSecondary` at 75% on white
  (approximately `#92929A`, 3.09:1) for observed bars; the shared
  `chart-muted` token and the radar styling remain unchanged (#634, #640).

> **Superseded 2026-09-22 (owner decision, beid#627,
> [D-627](docs/decisions/issue-627-flat-2b.md)).** The ratified palette
> direction and the token table below are replaced by the Flat 2b palette
> above. The direction was added in `8076f04` (NAOE Kenichi, 2026-07-10)
> and has an explicit §C "Ken ratification" row (2026-07-10); the table's
> structure dates from the initial contract (`14ebd53`) and its secondary
> hexes stayed `PROPOSAL`. Overturned on the owner's authority without
> Ken's sign-off; Ken is to be informed afterwards. The table still
> describes today's `Tokens.swift`/`Colors.xcassets` and is migration debt
> until #628. Previously:
>
> Direction ratified (Ken, 2026-07-10): deep ink background + quiet teal
> (`#18C7A7` family) + violet proof seal — the Figma Minimal v4 blue is
> resolved **against**. Exact secondary hex values (surfaces, text, hairline,
> `actionPrimary`, dark variants) remain
> `PROPOSAL — Ken ratification pending`; roles and structure are not pending.
>
> | Token | Light | Dark | Role | Allowed use | Forbidden use |
> | --- | --- | --- | --- | --- | --- |
> | `DS.Color.surfaceCanvas` | `#F7F4EE` | `#111315` | Root background | Screen roots, scroll backgrounds | Buttons, icons |
> | `DS.Color.surfaceRaised` | `#FFFFFF` | `#1B1E20` | Cards, sheets | Proof cards, event cards, sheet surfaces | Full-screen backgrounds |
> | `DS.Color.textPrimary` | `#1A1C1E` | `#ECEDEE` | Primary text | Titles, body | Decorative fills |
> | `DS.Color.textSecondary` | `#5C6165` | `#9BA1A6` | Supporting text | Subtitles, metadata | Primary CTAs |
> | `DS.Color.actionPrimary` | `#2A2E33` | `#E8EAEC` | Neutral primary action | CTA tint on screens with no motif accent; app-level accent | Motif moments (sensing/ceremony/recovery) |
> | `DS.Color.signalActive` | `#18C7A7` | `#62E8D0` | Live sensing signal | Sensing pulse, event-found state, one key accent per sensing screen | Body text, large fills |
> | `DS.Color.signalWarning` | `#C7841A` | `#E8B562` | Degraded/lost signal | `SignalLostView`, `BluetoothOffView` accents | Errors that aren't signal-related |
> | `DS.Color.proofSeal` | `#6E5AEF` | `#9D8CFF` | Sealed proof artifacts | Recording/proof entrance, seal artwork, proof accents | Generic links, nav tint |
> | `DS.Color.labelOnWarning` | `#1A1C1E` | `#111315` | CTA label on `signalWarning` fill | Prominent-button labels on recovery screens | Anything except labels sitting on a `signalWarning` fill |
> | `DS.Color.labelOnSeal` | `#FFFFFF` | `#111315` | CTA label on `proofSeal` fill | Prominent-button labels at ceremony moments | Anything except labels sitting on a `proofSeal` fill |
> | `DS.Color.strokeHairline` | `#E3DFD6` | `#2A2E31` | Hairlines | Dividers, card strokes | Text |
> | `DS.Color.statusCaution` | `#B23A2E` | `#E2897C` | Non-signal caution/error state | Declined/timed-out/failed wallet-signature status (`ItemDetailView` signature controls) | BLE signal issues (use `signalWarning` instead) |
> | `DS.Color.statusOn` | `#1E7E34` | `#30D158` | Binary on/off status, "on" | Bluetooth-active badge (`AccountSheetView`) | BLE signal quality (use `signalWarning`), wallet-signature status (use `statusCaution`), sensing-screen accent (use `signalActive`) |
> | `DS.Color.statusOff` | `#6B7075` | `#83898F` | Binary on/off status, "off" | Bluetooth-off badge (`AccountSheetView`) | Same as `statusOn`'s forbidden uses — this pair is for a neutral toggle state only, not an alarm |

- MUST: Colors are single-appearance values (§14); the app does not follow
  the OS dark-mode setting. The colorsets have had no dark variants since
  #628; the app target's Info.plist sets `UIUserInterfaceStyle` to
  `Light`, and the illustrations and previews have no dark variants (#632,
  §14).

> **Superseded 2026-09-22 (owner decision, beid#627,
> [D-627](docs/decisions/issue-627-flat-2b.md)).** Previously (initial
> contract, `14ebd53`, NAOE Kenichi, 2026-07-10; structural per §C):
>
> - MUST: Every color is an adaptive asset colorset (light + dark) exposed
>   through `DS.Color.*`. High-contrast variants SHOULD be added to the same
>   colorsets when the palette is ratified. **[iOS-only mechanism as
>   written — Android has no colorset to add to (§0). Android counterpart:
>   every color is a `*Light`/`*Dark` pair in `BeidPalette`, exposed through
>   `BeidTheme.colors.*`; a future high-contrast pass would add variant
>   fields to `BeidColorScheme` rather than a colorset.]**

- Flat 2b has no motif accents: there is one ink, and the three semantic
  colors have the uses listed above.

> **Superseded 2026-09-22 (owner decision, beid#627,
> [D-627](docs/decisions/issue-627-flat-2b.md)).** Previously (revision
> round 1, `79cd005`, NAOE Kenichi, 2026-07-10; §C status "Adopted
> (structural; PROPOSAL tags unchanged)"). Today's code still applies this
> map; it is migration debt until #628:
>
> - MUST: Exactly **one** motif accent per screen, mapped by moment:
>   `signalActive` on sensing screens (`SensingView`, `EventFoundView`),
>   `proofSeal` on `RecordingView` and proof artwork, `signalWarning` on
>   recovery screens (`SignalLostView`, `BluetoothOffView`). Screens outside these moments
>   (onboarding, home, account) have **no** motif accent — their CTAs and
>   controls tint with `DS.Color.actionPrimary`. **[The one-accent-per-screen
>   principle is platform-neutral; the named views are iOS's current screen
>   graph, not Android's — see §11's Android notes. Verified consistent with
>   the principle: Android's `BluetoothOffScreen` passes `signalWarning`/
>   `labelOnWarning` explicitly to every warning-accented element on that
>   screen (`BluetoothOffScreen.kt`'s own kdoc explains this is because
>   Compose has no ambient `.tint()` to inherit from, unlike SwiftUI).]**

Rules carried over from before Flat 2b (still in force; the token names
they cite are the current ones, since #628):

- MUST NOT: System default blue as an *implicit fallback* — every tintable
  control gets an explicit `DS.Color.*` tint, and the app-level accent is
  `actionPrimary`. FORBIDDEN: `.tint(.blue)` (a retired scaffold pattern,
  not precedent). **[Android counterpart: no default Material3 blue as an
  implicit fallback; `BeidAppTheme`'s single `lightColorScheme` (built by
  `beidMaterialColorScheme` in `Theme.kt`) wires
  `primary = colors.actionPrimary` explicitly, consistent with this rule
  as verified 2026-11-18 — not a gap.]**
- MAY: System semantic colors (`.primary`, `.secondary`, `Color(.systemRed)`)
  inside `DesignSystem/` as implementation details of a token — never
  directly in Views. **[Android counterpart, as a principle: Material3
  semantic colors (`MaterialTheme.colorScheme.*`) MAY appear inside
  `ui/theme/`/`ui/designsystem/` as a token's implementation detail, never
  directly in `ui/screens/`.]**
- MUST: Prominent CTA labels never rely on the button style's default
  white. Label pairing per fill (see `BeidPrimaryButton`, whose default
  label color is `labelOnActionPrimary`): `actionPrimary` →
  `labelOnActionPrimary` (`Button/Primary` Tone=Primary), `actionInverse`
  → `labelOnActionInverse` (Tone=Inverse). A new fill MUST add its on-fill
  label token first. Any fill value change MUST re-check ≥4.5:1
  label-on-fill contrast in the single appearance (§14).
  **[Android already has a component of the same name: `BeidPrimaryButton`
  (`ui/designsystem/BeidButtons.kt`) requires `containerColor`/
  `contentColor` as non-defaulted parameters, for the same "no default
  tint" reason stated in its own kdoc — verified consistent with this rule
  today.]**

  > **Superseded by #628 (2026-09-23).** `proofSeal`, `signalWarning`,
  > `signalActive`, `labelOnSeal` and `labelOnWarning` were removed (above),
  > so the pairings that named them no longer describe any fill. The
  > principle (explicit label color, never the style default) is unchanged.
  > Previously (verbatim, with its 2026-09-22 Flat 2b note):
  >
  > Label pairing per fill (see `BeidPrimaryButton`):
  > `actionPrimary` → `surfaceCanvas` (fill inversion), `proofSeal` →
  > `labelOnSeal`, `signalWarning` → `labelOnWarning`. `signalActive` is a
  > sanctioned CTA tint per the §10 accent map but no sensing screen has a
  > primary CTA today — whoever introduces one MUST add its on-fill label
  > token first (ink-style measures ~8:1/12:1; the inversion default fails
  > at ~2:1). Any fill hex change (including ratifying this PROPOSAL
  > palette) MUST re-check ≥4.5:1 label-on-fill contrast in both modes.
  >
  > *Flat 2b note (2026-09-22): the principle (explicit label color, never
  > the style default) stands. Under Flat 2b the Tone=Primary pairing is
  > `ink` fill → `bg` label; the `proofSeal`/`signalWarning`/`signalActive`
  > pairings describe today's code and are migration debt until #628. "In
  > both modes" now means the single appearance (§14).*
- MUST: A record's appearance is its **Sigil**, drawn deterministically
  from observation data, with no image assets (spec §5; #633). Same data,
  same Sigil.
- `DS.Artwork.proofCardGradient(seed:)` in `Tokens.swift` MUST NOT be
  extended, copied or given new call sites.

> **Superseded 2026-09-22 (owner decision, beid#627,
> [D-627](docs/decisions/issue-627-flat-2b.md)).** Previously (revision
> round 1, `79cd005`, NAOE Kenichi, 2026-07-10; §C status "Adopted
> (structural; PROPOSAL tags unchanged)"):
>
> - The per-proof generated gradient is a *data-driven* artwork generator,
>   not a token: `DS.Artwork.proofCardGradient(seed:)` in `Tokens.swift` is
>   its canonical home and the only sanctioned source of `Color(hue:)`.
>   `ProofCardView` and `ItemDetailView` call that generator directly; a local
>   copy of the same math would reintroduce the retired scaffold debt.
>   **[iOS-only as written today: no artwork-generator equivalent exists
>   under `ui/theme/`/`ui/designsystem/` — verified no `hue`/gradient
>   generator anywhere in `android/app/src/main/kotlin`. This is a missing
>   mechanism, not a renamed one; §10's `ProofCardView`/`ItemDetailView`
>   entries have no Android screen to point at yet either (no Android
>   `CollectionHomeView`/`ItemDetailView`, per §11).]**

## 6. Typography

> **Platform scope:** iOS-specific mechanism — Android counterpart named.
> The ramp's *roles* and constraints are platform-neutral; `DS.Font`
> itself is an iOS namespace. `ui/theme/Type.kt`'s own kdoc already states
> a role-for-role Material3 mapping, verified below.
>
> **Flat 2b (2026-09-22; Android 2026-11-18):** the Flat 2b ramp bound
> iOS first. Since 2026-11-18 Android bundles the same eight font files
> (`res/font/`) and carries the 17 Library styles (`BeidFont.Library`) and
> the 8 roles (`BeidFont.<role>`) with iOS's names and values in
> `Type.kt`; the Android counterpart after the ramp gives the Material3
> mapping and the two choices that are Android's own.

**Flat 2b type (owner decision 2026-09-22, beid#627,
[D-627](docs/decisions/issue-627-flat-2b.md)).** Three families, all
Google Fonts under the SIL Open Font License, bundled with the app
(#629):

- **Bricolage Grotesque ExtraBold** for titles and numbers.
  Each bundled static Display cut uses `opsz` equal to its
  base size (60 / 52 / 46 / 40 / 34), matching the rendered Figma widths
  (#643, 2026-09-26). The earlier opsz-14 assumption for Display was wrong.
- **DM Sans** Bold / Regular — titles and body.
- **DM Mono** Medium — labels.

Ramp (Library text styles "Flat 2b/…"; sizes are **base sizes at the
default content size**; see the Dynamic Type rules below). Values from
spec §3.2; §0 records which styles were observed in Figma.

| Library style | Family | Base size | Tracking | Line height | Role |
| --- | --- | --- | --- | --- | --- |
| Display/60 | Bricolage Grotesque ExtraBold | 60 | −2% | 100% | Now's state heading in a wide window (§11); event name in the full-screen venue broadcast |
| Display/52 | 〃 | 52 | −2% | 100% | Welcome and Enter event code titles; remaining time or problem in the full-screen venue broadcast |
| Display/46 | 〃 | 46 | −1.5% | 100% | Screen titles (event name, Session 1, Report #2) |
| Display/Number 40 | 〃 | 40 | −1% | auto | Sensing figures |
| Display/Address 34 | 〃 | 34 | −1% | auto | Event code field; message lines in the full-screen venue broadcast |
| Title/19 · 17 · 16 · 15 | DM Sans Bold | 19–15 | 0 | auto | Row titles, buttons, key-value values |
| Body/15 · 13 | DM Sans Regular | 15 / 13 | 0 | 140% | Body copy |
| Label/Mono 11 · 10 · 9 | DM Mono Medium | 11 / 10 / 9 | +8% (9: +6%) | auto | **Uppercase.** Section labels, nav, meta, status |
| Label/Mono 10 tight | DM Mono Medium | 10 | +6% | auto | In-row meta (IDs, session numbers) |
| Label/Mono 11 time · 13 value | DM Mono Medium | 11 / 13 | 0 | auto | Times, addresses, abbreviated Record ID |

Flat 2b rules:

- **iOS navigation titles (#856, maintainer decision 2026-11-23).** Native
  navigation bars use the iOS system font for both large and inline titles
  in standard, scroll-edge, compact, and compact scroll-edge appearances.
  Leave the title font attributes unset so UIKit supplies its defaults.
- MUST: Every Flat 2b style is defined in `DS.Font` with
  `Font.custom(_:size:relativeTo:)`, so the base size scales with a text
  style. `Font.custom` stays inside `DesignSystem/` (§2 rule 2). That
  constraint governs app code; the test target may construct a comparison
  font, which is how #629 asserts that a Display style stays on a flatter
  curve than `.body` (it is the only way to build the same face on a
  different curve).
- **Text styles (#629, 2026-09-23).** Each style takes the Apple text
  style whose *default* size is nearest its base size, so the Dynamic Type
  multiplier starts near 1: Title/19 → `.title3`, 17 → `.headline`, 16 →
  `.callout`, 15 → `.subheadline`; Body/15 → `.subheadline`, 13 →
  `.footnote`; Label/Mono 13 value → `.footnote`, and Mono 11, 11 time, 10,
  10 tight and 9 → `.caption2`. **Every Display style is the exception: all
  five take `.largeTitle`**, the flattest accessibility curve available.

  What `UIFontMetrics.scaledValue` actually does (measured on iOS 26.5, and
  *not* what an earlier draft of this bullet claimed): for a given (text
  style, content size category) it applies a **single constant multiplier**
  to any base size, quantised to 1/3 pt. That multiplier is **not** the
  ratio of the text style's own preferred sizes — `.largeTitle`'s own size
  goes 34 → 52 at AX3, a ratio of 1.53, while the multiplier it scales by
  is about 1.49. Measured at AX3: `.largeTitle` about 1.49, `.body` about
  2.18, `.caption2` about 2.69. The multiplier falls as the text style's
  own size rises, which is why `.largeTitle`, the largest text style, is
  the flattest curve available. (Only those three styles were measured;
  the trend is stated, not measured, for the rest of the ramp.)

  Consequence, measured on iOS 26.5: Display/60 reaches **89.33 pt at AX3**
  and **102.33 pt at AX5**. The same 60 pt on `.body`'s curve would reach
  **131.0 pt at AX3** and **169.0 pt at AX5**, which the AX3 MUST below
  would not survive.
- MUST: Mono labels are uppercase (spec §3.2). In code this is the three
  *label* styles only — Mono 11, 10 and 9. The three *value* styles (Mono
  13 value, 11 time, 10 tight) are deliberately not uppercased: they carry
  addresses, times and IDs, and an EIP-55 address encodes its checksum in
  the letter case of its hex digits, so uppercasing one is a correctness
  bug, not a style choice (#629). See §15 for button wording and §12
  for the display style of in-content text controls.
- **Tabular figures (#629, 2026-09-23):** `Display/Number 40` only. Those
  are the digits that change while someone is watching them, and
  proportional digits make the figure jitter sideways as it counts. DM Mono
  needs no such setting: it is already monospaced. Two other live numbers
  use tabular digits: the numbers of the large Sensing panel (beid#1160), and
  the remaining time on the full-screen venue broadcast (§11, beid#1162),
  `Display/52` with monospaced digits set at the call site.
- **Language (owner decision 2026-09-22, settled item B in D-627):** the
  UI is English-only, so the three families having no Japanese glyphs is
  not a gap. This matches the existing locale policy — target locales are
  `en` only since the owner decision of 2026-08-21
  (`docs/localization-process.md`), and `ios/Beid/Localizable.xcstrings`
  holds `en` only. It is not a new policy, and it does not relax §15's
  String Catalog MUST.
- The Dynamic Type and AX3 MUSTs below are unchanged and bind the bundled
  fonts. Flat 2b's row and button heights (spec §3.3: list row 92, KV 44,
  session 48, report 60, proof 72, primary button 56) are **minimum**
  heights, because fixed-height containers around text remain FORBIDDEN.

> **Superseded 2026-09-22 (a PROPOSAL, not an overturned rule;
> [D-627](docs/decisions/issue-627-flat-2b.md)).** The ramp line below was
> never ratified; Flat 2b replaces it. Previously (initial contract,
> `14ebd53`, NAOE Kenichi, 2026-07-10):
>
> `PROPOSAL — Ken ratification pending` (ramp choice: system SF Pro + SF Mono
> for ledger traces; no custom brand font in this phase)

Current code (2026-09-23, #629 landed — `DS.Font` is two tiers, the same
shape #628 gave `DS.Color`; §4). Tier 1 is `DS.Font.Library`: 17
`DS.Font.Style` constants, one per ramp row above, named after the Library
because only `DS.Font` reads them. Tier 2 is the eight role tokens Views
use. `DS.Font.Style` carries the face's PostScript name, the base size, the
text style, tracking, line height, case and tabular digits.

Tier 1 — `DS.Font.Library` (base size and text style; families, tracking
and line heights are the ramp table above):

| Library style | `DS.Font.Library` | Base size | Text style |
| --- | --- | --- | --- |
| Display/60 | `display60` | 60 | `.largeTitle` |
| Display/52 | `display52` | 52 | `.largeTitle` |
| Display/46 | `display46` | 46 | `.largeTitle` |
| Display/Number 40 | `displayNumber40` | 40 | `.largeTitle` (tabular digits) |
| Display/Address 34 | `displayAddress34` | 34 | `.largeTitle` |
| Title/19 | `title19` | 19 | `.title3` |
| Title/17 | `title17` | 17 | `.headline` |
| Title/16 | `title16` | 16 | `.callout` |
| Title/15 | `title15` | 15 | `.subheadline` |
| Body/15 | `body15` | 15 | `.subheadline` |
| Body/13 | `body13` | 13 | `.footnote` |
| Label/Mono 11 | `labelMono11` | 11 | `.caption2` (uppercase) |
| Label/Mono 10 | `labelMono10` | 10 | `.caption2` (uppercase) |
| Label/Mono 9 | `labelMono9` | 9 | `.caption2` (uppercase) |
| Label/Mono 10 tight | `labelMono10Tight` | 10 | `.caption2` |
| Label/Mono 11 time | `labelMono11Time` | 11 | `.caption2` |
| Label/Mono 13 value | `labelMono13Value` | 13 | `.footnote` |

One style is not in the Library: `DS.Font.largeSensingNumber` (beid#1160), the
two numbers in the large Sensing panel. It is Display/Number 40 at 52 points:
the bundled 52-point cut, −1% tracking, line height auto, tabular digits,
`.largeTitle`. iOS only.

Tier 2 — the roles Views use. Names and call sites are unchanged from the
superseded SF Pro ramp; #629 re-pointed them, so no View changed:

| Token | Library style | Role | Constraint |
| --- | --- | --- | --- |
| `DS.Font.screenTitle` | `display46` | Screen title | Max one per screen |
| `DS.Font.sectionTitle` | `title19` | State/section titles | |
| `DS.Font.cardTitle` | `title17` (the Library's `Row/List` title) | Card and row titles | `lineLimit(1)` + truncation on cards |
| `DS.Font.body` | `body15` | Body copy | |
| `DS.Font.supporting` | `body13` | Supporting copy, including the Bluetooth note or instruction | Pair with `textSecondary` |
| `DS.Font.meta` | `body13` | Dates, counts, fine print | Deliberately not a mono label style — see below |
| `DS.Font.ledgerMono` | `labelMono13Value` | Addresses, hashes and proof IDs, with these exceptions: full report IDs and observation digests use `body13`; shortened digests use `labelMono11Time` in Report detail and Venue broadcast and `labelMono10Tight` in report rows | Ledger Trace motif only; never uppercased |
| `DS.Font.cta` | `title16` (the Library's `Button/Primary` label) | Primary CTA labels, with the native Bluetooth exception in §10 | Label color per §5's CTA-label rule (never the style default white) |

`meta` is `Body/13`, not a mono label style, on purpose: the Library's mono
labels are uppercase, and `meta`'s 44 call sites carry sentence-case copy
that #629 does not re-author. A mono meta role belongs with the screen
issues.

**TRANSITIONAL GAP (#629, 2026-09-23).** A role token is a
`SwiftUI.Font`, so a plain `.font(DS.Font.body)` call site — still used by
legacy screens — gets **family, size, Dynamic Type and tabular figures,
and none of tracking, line height or case**. Those three reach a view only
through `beidTextStyle(_:)`, the full-style modifier in `Tokens.swift`,
which the screen issues adopt. Concretely: `screenTitle`'s −1.5% tracking
and Body's 140% line height are **not** applied at plain-font call sites.
Screens using `beidTextStyle(_:)`, including onboarding, receive those full
settings. No mono label role exists yet. This is a known, named gap, not a
claim that the ramp is fully wired.

**Display 100% line height (#661, 2026-09-26).** Display/60 · 52 · 46
ask for a 100% line height, but Bricolage Grotesque's own line height is
1.2 em (hhea 930/−270 over 1000 upem), so 100% needs *negative* extra
spacing. `beidTextStyle(_:)` uses
`View.lineHeight(.exact(points:))` at the Dynamic Type-scaled point size,
matching the Library's 100% Display line box. SwiftUI's other line-height
control is `View.lineSpacing(_:)`, which writes
`EnvironmentValues.lineSpacing` and is additive; UIKit documents the
underlying `NSParagraphStyle.lineSpacing` as "always nonnegative"
(`NSParagraphStyle.h`, iPhoneSimulator27.0 SDK). The Library value remains
1.0 in `DS.Font.Library`, while `DS.Font.Style.lineSpacing(atPointSize:)`
clamps at 0, so `lineSpacing` alone would leave Display at Bricolage's
1.2 em. The app's minimum is iOS 26.0 (`ios/project.yml`), so every
supported system takes the exact-height path.

> **Superseded by #629 (2026-09-23).** The table below described the SF Pro
> ramp that `DS.Font` carried until #629 replaced it, and is kept for
> provenance only. Every role above kept its name; the *values* changed
> from `Font.system(...)` to bundled `Font.custom(...)` Library styles, and
> `DS.Font.ceremonyTitle` was **removed**: it had no Swift call site
> (`git grep -w ceremonyTitle` found only documentation), and a role with
> no caller is a guess about a screen nobody has built. #637 may add one.
> Previously (verbatim):
>
> Current code (migration debt until #629 — the table describes today's
> `DS.Font`, not the Flat 2b target):
>
> Ramp (all Dynamic Type text styles, defined in `DS.Font`):
>
> | Token | Style | Role | Constraint |
> | --- | --- | --- | --- |
> | `DS.Font.screenTitle` | `.largeTitle` bold | Screen title | Max one per screen |
> | `DS.Font.ceremonyTitle` | `.title` bold | "Record Collected" entrance in `RecordingView` | Ceremony moments only |
> | `DS.Font.sectionTitle` | `.title3` semibold | State/section titles | |
> | `DS.Font.cardTitle` | `.subheadline` semibold | Card titles | `lineLimit(1)` + truncation on cards |
> | `DS.Font.body` | `.body` | Body copy | |
> | `DS.Font.supporting` | `.subheadline` | Supporting copy | Pair with `textSecondary` |
> | `DS.Font.meta` | `.caption` | Dates, counts | |
> | `DS.Font.ledgerMono` | `.footnote` monospaced | Addresses, hashes, proof IDs | Ledger Trace motif only |
> | `DS.Font.cta` | `.headline` | Primary CTA labels | Label color per §5's CTA-label rule (never the style default white) |

**Android counterpart** (verified `ui/theme/Type.kt`, 2026-11-18): the
17 Library styles are `BeidFont.Library.*` and the 8 roles `BeidFont.*`,
with iOS's names and values. The roles map into Material3's
`BeidTypography`: `screenTitle` → `headlineLarge`, `sectionTitle` →
`titleLarge`, `cardTitle` → `titleMedium`, `body` → `bodyLarge`,
`supporting` → `bodyMedium`, `meta` → `labelSmall`, `ledgerMono` →
`bodySmall`, `cta` → `labelLarge`. Reached as `MaterialTheme.typography.*`,
the same way `DS.Font.*` is reached on iOS. The seven Material3 slots with
no `DS.Font` role were set on 2026-11-18 (DECISIONS.md) to the style of
the iOS screen that corresponds to each caller: `headlineMedium` →
`display52`, `headlineSmall` → `title19`, `titleSmall` → `title15`,
`displayMedium` → `display46`, `displaySmall` → `displayNumber40`,
`displayLarge` → `display60`, `labelMedium` → `body13`; a slot with no
caller holds a provisional value. Unlike a plain `.font(DS.Font.role)` call
site on iOS (the TRANSITIONAL GAP above), a slot carries the whole Library
style, tracking and line height included; case cannot travel through a
slot, and no slot maps to an uppercase style. Two choices are Android's
own (DECISIONS.md, 2026-11-18): line height is the spec value on every API
level (Compose `em` with `LineHeightStyle`), with no counterpart to the
iOS 17–25 limit #661 recorded; and sizes are plain `sp`, scaled by the
system font-size setting, without emulating the Apple text-style curves.
`ceremonyTitle`, removed on iOS by #629, has no Android counterpart
either.

Rules:

- MUST: All fonts support Dynamic Type (text styles, never fixed point sizes).
  **[Android counterpart: every `BeidTypography` role is a Material3 role,
  which scales with the Android system font-size setting — see §2 rule
  6.]**
- MUST: Layouts survive AX3 text sizes: multiline text wraps, never clipped;
  fixed-height containers around text are FORBIDDEN. **[Android
  counterpart: layouts must survive Android's largest font-scale setting
  the same way; `Modifier.height(fixed)` around text is the equivalent
  FORBIDDEN pattern. Not independently verified against every Android
  screen in this pass — a review-level check, same as iOS.]**
- SHOULD: Long event names truncate with `lineLimit` on cards, wrap on
  detail screens. **[Android counterpart: `Text(..., maxLines = 1,
  overflow = TextOverflow.Ellipsis)` on cards — `BeidHeroHeader` already
  does this (`maxLines = 2`, `TextOverflow.Ellipsis`, verified
  `BeidHeroHeader.kt`), wrap (no `maxLines`) on detail screens.]**
- FORBIDDEN in Views: `.font(.system(size: N))`. A system-symbol fallback
  may size itself inside `DesignSystem/`, but it must still respect §12's
  32 pt decorative-symbol cap. **[Android counterpart: a literal
  `fontSize = N.sp` outside `ui/theme/`/`ui/designsystem/` — see §2 rule
  2's Android note.]**

## 7. Spacing, Layout, Safe Areas

> **Platform scope:** iOS-specific mechanism — Android counterpart named.
> Verified `ui/theme/Spacing.kt` (2026-11-18): Android's `BeidSpacing`
> carries the same values as `DS.Space`, in dp instead of pt (`xs 4.dp /
> s 8.dp / m 16.dp / l 24.dp / xl 32.dp / xxl 48.dp`, `pageMargin 24.dp`,
> `emptyBlockVertical 40.dp`). Until 2026-11-18 Android's `pageMargin` was
> `32.dp` and it had no `emptyBlockVertical`.

4 pt base scale in `DS.Space`: `xs 4 / s 8 / m 16 / l 24 / xl 32 / xxl 48`,
plus `DS.Space.pageMargin` (24) for full-width content and bottom CTAs,
and `DS.Space.emptyBlockVertical` (40), the vertical padding of the
`Block/Empty` empty state (§8).

> **Flat 2b note (2026-09-22, beid#627,
> [D-627](docs/decisions/issue-627-flat-2b.md)):** Flat 2b sets the page
> margin to 24 (content width 354 on a 402-wide screen). #628 changed
> `DS.Space.pageMargin` from 32 to 24 (2026-09-23).
>
> **Token fold (#628, 2026-09-23).** `BeidDesign` in
> `ios/Beid/DesignSystem.swift` used to carry its own duplicate spacing,
> radius, size and animation scales. They were folded into `DS`:
> `Spacing.screenHorizontal` (24) → `DS.Space.pageMargin`,
> `Spacing.section` (24) → `DS.Space.l`, `Spacing.compact` (8) →
> `DS.Space.s`, and `Spacing.content` (14) → `DS.Space.m` (16, a 2pt
> change); the radius, size and animation folds are in §8, §17 A and §9.
> `BeidDesign` now holds only `haptic(_:)`, which is feedback behavior, not
> a design value. Tokens live only in `DS`.

- MUST: Use `DS.Space.*` for spacing and padding except for `0`, `1`,
  Welcome's `DS.Onboarding` gaps and the measured distances in
  `EventCodeEntryView.Layout`.
  **[Android counterpart: `BeidSpacing.*` — see §2 rule 3.]**
- MUST: On state screens in compact width, full-width primary CTAs sit at
  the bottom with horizontal padding `DS.Space.pageMargin` (the pattern in
  `WelcomeView` and `BluetoothDeniedView`). In a regular-width window,
  Welcome and Bluetooth denied stand their text and CTA together as one group
  centered from top to bottom (`DS.Space.l` between the last text and the CTA,
  never more than 48 points) when both fit without scrolling. When they do not
  (short windows, large text sizes) the CTA stays fixed at the bottom edge and
  the text scrolls above it, with the spacing the screen had before at its
  ends. `BeidFootedScroll` makes the choice by comparing the content's natural
  height (measured on a copy of the content, which depends only on the width)
  plus the gap and the CTA, with their real margins, against the height on
  offer, so it cannot flip back and forth. The CTA keeps its identity and
  action across the change (beid#1161). Sheets, other regular-width layouts, and secondary
  actions MAY deviate with a stated reason.
  **[Android counterpart: verified in `WelcomeScreen`/`BluetoothOffScreen`
  — both use `BeidScreen`'s `footer` slot with `BeidSpacing.pageMargin`
  horizontal padding, matching this pattern. Android is phone-only today
  (no regular-width/tablet layout class in this codebase), so the "regular
  width" deviation clause has no Android instance yet — not a violation,
  just an unexercised case.]**
- MUST: The iOS Sensing screen reserves the fixed Stop footer's measured
  height outside the scrolling content at every width and Dynamic Type
  size. The last line and its controls scroll fully into view above the
  footer. Footer controls stay visible while the content scrolls.
- MUST: Respect safe areas; content never hides behind home indicator or
  notch. Keyboard avoidance uses standard SwiftUI behavior. **[Android
  counterpart: respect system window insets (status bar, navigation bar,
  display cutouts) — `Scaffold`'s `innerPadding`, which `EventJoinScreen`/
  `AccountScreen`/`ManualEventCodeScreen` already thread through
  (verified). Keyboard avoidance uses standard Compose/`Scaffold` behavior.]**
- SHOULD: Records grids use `DS.Space.l` (24) gutters, matching the
  `RecordsHomeView` `LazyVGrid` in `CollectionHomeView.swift`. The former
  16-point recommendation did not match the implementation. **[iOS-only as written: no
  `CollectionHomeView`/grid layout exists on Android today (§11) — the
  gutter *value* recommendation (`BeidSpacing.l`) would carry over to a
  future Compose `LazyVerticalGrid`, but there is no current screen this
  rule governs.]**
- SHOULD: Vertical rhythm inside a state screen (icon → title → body → CTA)
  uses `DS.Space.l` (24) as the default stack spacing. **[Android
  counterpart: `Arrangement.spacedBy(BeidSpacing.l)` — verified as the
  actual spacing `BeidStateScreen`/`BeidScreen` use internally
  (`ui/designsystem/BeidStateScreen.kt`, `BeidScreen.kt`).]**

### Adaptive layout and live-session continuity (iOS, #894)

This is the implementation contract for the staged adaptive-layout work,
not a claim that the regular-width arrangements below have shipped. The
first slice adds continuity tests and corrects this contract without a
visible iPhone layout change. Android keeps its existing native navigation;
this slice exercises UIKit traits, SwiftUI presentation and iOS scene geometry.
The reference is Apple's [iPhone Duo HIG](https://developer.apple.com/design/human-interface-guidelines/designing-for-iphone-duo)
and [ArrangementView documentation](https://developer.apple.com/documentation/swiftui/arrangementview).

- MUST: Choose layout using horizontal size class **and available container
  space**, including safe areas, reserved regions and Dynamic Type. Device
  idiom, device name and orientation MUST NOT choose a layout. A narrow
  multitasking window uses the compact layout regardless of its device.
- MUST: Keep state and navigation owners stable across resizing. Do not
  switch entire stack/split roots with `if horizontalSizeClass` or key a
  screen by width. Use one collapsing `NavigationSplitView` for Records,
  with explicit selection, compact-column behavior and detail-path ownership.
  Selecting a different Record clears the old detail path; resizing preserves
  an intentional selection, scroll anchor, sheet and its inner navigation path.
  In regular width the newest Record, the first in the list, is open from the
  start; in By event it is that Record's event. What the person opened stays
  open, and after they close it the selection prompt stays until they come
  back to the tab (§11). Compact width starts with the list. With no Records,
  the empty state is the only message.
- MUST: Keep Stop outside scrolling content and accessible at every supported
  size. Stop and other essential actions MUST NOT exist only in a secondary
  pane: `ArrangementView` can hide that pane in closed Duo landscape. Lay out
  the remaining content around persistent actions. Use `ArrangementView` on
  iOS 27.1+ and identity-preserving `AnyLayout` below it, including iOS 27.0.
  `ViewThatFits` can test fit but does not itself preserve state between
  alternative subtrees. Avoid competing containers around the arrangement.
- MUST: Derive Records columns from the **pane's usable width**, after its
  actual horizontal insets, not the whole window or an assumed 320-point
  sidebar. For usable width `U`, minimum card width `M` and gutter `G`, use
  `max(1, floor((U + G) / (M + G)))`, with one column at accessibility text
  sizes. Two 150-point cards require at least 324 usable points at the current
  24-point gutter; a 320-point pane cannot fit them even before padding.
  Permit one column or a readable list when tiles are cramped. Use the
  regular and compact minimum widths in §17 A for their respective widths.
- MUST: Keep the two-tab bar and system placement; no `sidebarAdaptable`.
  `Tab` and `.tabBarOnly` need no availability branch now that the minimum is
  iOS 26. Toolbar actions use meaningful labels and symbols;
  the Records grouping action must not take the system overflow ellipsis.
- MUST: Keep sheets as sheets and preserve their presentation owner and path
  while their size changes. One exception: a running venue broadcast covers a
  regular-width window (§11, beid#1162), and its sheet stays open underneath.
  Account and the event-code sheet of Now use form sizing
  (`presentationSizing(.form)`) on every supported OS version. The scanner may
  use page sizing. Verify keyboard avoidance and accessibility text.
- MUST: A resize must preserve the live session and Record identity, advancing
  elapsed time, observations and animation phase, without extra start, stop
  or finalization calls. Explicit Stop finalizes exactly once. The modifier
  calling `scanRouteDidDisappear` is on the destination in `CollectionHomeView`;
  the method only releases a matching alert handoff after `scanPresented` is
  false. It does **not** stop sensing. Back preserves participation (§11).
- MUST: Test compact → regular → compact while recording, during Stop
  confirmation, with a sheet and its inner route open, and with a Record
  detail open. Trait overrides alone do not reproduce window geometry,
  reserved regions, scene transitions or a physical fold. Exercise real
  window resizing and Duo display/pose transitions where supported and list
  unavailable cases separately. Real BLE continuity remains a hardware check.

Implement in this order: (1) continuity instrumentation/tests and this
contract; (2) availability-safe shell/navigation state; (3) Records split;
(4) Sensing arrangement with persistent Stop; (5) Record saved, Now and
venue adaptation; (6) sheets, state screens and scanner. Each affected slice
includes available Duo/Split View checks and documentation. Keep Sensing
pushed from Now for 1.1 and ordinary-iPhone portrait support unchanged.
These adjustments to the original layout proposal take precedence over
static Figma geometry when fitting the available space or preserving actions.

## 8. Shape, Material, Elevation

> **Platform scope:** mixed, annotated per bullet below. The radii
> values/roles and the matte-elevation principle are platform-neutral
> with a named Android counterpart; the Liquid Glass material paragraphs
> are iOS-only as written (Android has no Liquid Glass API at all — see
> §8a's own tag below and `ui/designsystem/BeidSurface.kt`'s kdoc, which
> states this directly in the code).
>
> **Flat 2b (2026-09-22):** the Flat 2b surface rules below bind iOS now.
> Android's `beidSurface` is glass-free; since 2026-11-18 it is a
> `surfaceCanvas` fill plus a 1dp `strokeHairline` border, the same
> treatment as iOS's (`surfaceRaised` was removed, §5).

**Flat 2b surfaces (owner decision 2026-09-22, beid#627,
[D-627](docs/decisions/issue-627-flat-2b.md); implementation #630):**

- FORBIDDEN: glass (`glassEffect`, glass button styles,
  `GlassEffectContainer`), system materials, blur, shadows, and
  gradients on any surface the app draws. OS-drawn chrome the app does
  not draw itself (system alerts and confirmation dialogs, the keyboard,
  permission dialogs) is outside this rule, as in §12, so §2 rule 10's
  standard containers stay usable. The iOS Account sheet extends its grouped
  list background behind the navigation bar and footer (beid#1102).
- MUST: Separate rows with whitespace and 1 pt `line` hairlines above
  each row and below the last. On iOS, By event uses a system `Divider`
  only after each row, and Record detail has no hairline below its last
  row. On `ink`, hairlines use `on-ink/line`.
- MUST: The empty state is a dashed 1 pt `line-dashed` frame, radius 16,
  with 40pt vertical padding (`Block/Empty`).
- The live-session panel on Now and Sensing is an `ink` card, radius 20
  (#635, #883). Both panels use Title/19 for the event name. Sensing's
  radar fits inside its padded bounds; the 240pt field preserves the graph's
  proportions and leaves room for measurements. In a window with room in both
  directions Sensing's panel is wider and its field is 312pt (§11, "Size of
  the Sensing panel"). Saved Record content also
  keeps a bounded ink card on the light page; a refused join uses the light
  page palette.
  Content can scroll at large Dynamic Type sizes without covering Stop.
  The primary button is a pill (`Button/Primary`). The Account sheet uses the
  OS sheet (drawn with a 36 top radius in Figma; #642). Screen corners
  belong to the OS.
- Radius values (#628, 2026-09-23): the empty block is
  `DS.Radius.emptyBlock` (16), the now-sensing card `DS.Radius.nowCard`
  (20), and the primary button a `Capsule`, which is how
  `Button/Primary`'s 28 at 56pt and 26 at 52pt (half its height) are
  expressed, with no separate token. Rounded rectangles keep
  `style: .continuous`; Flat 2b does not contradict it.
- Surfaces (#630, 2026-09-23): `View.beidSurface(cornerRadius:)`
  (`ios/Beid/DesignSystem.swift`) is a `DS.Color.surfaceCanvas` fill plus
  a 1 pt `DS.Color.strokeHairline` border with continuous corners. It uses
  no glass, `Material` or OS-version branch.
  `BeidPrimaryButton` uses a capsule (§10). `BeidSecondaryButton` uses
  `.bordered` with `DS.Radius.control` rounded corners and a system tint
  fill. Account uses `DS.Color.accountBackground`.
  Now opens `ScanFlowView` in its navigation stack (§11).
- Navigation and sheet glass (2026-10-15, beid#730 A2): the glass the OS
  draws for the navigation bar, toolbar items and sheets is the OS's and
  stays. The app does not suppress it — the 2026-09-25 decision that hid
  it with `sharedBackgroundVisibility(.hidden)` /
  `UIBarButtonItem.hidesSharedBackground` (#631) is withdrawn, and #732
  removes that code together with its call-site comments. Content keeps
  every rule above: no app-drawn glass, materials, blur, shadows or
  gradients (§12).
- Empty block (#630, 2026-09-23): `BeidEmptyBlock`
  (`ios/Beid/DesignSystem.swift`) is `Block/Empty` with a dashed 1 pt
  `DS.Color.strokeEmptyState` frame, radius `DS.Radius.emptyBlock` (16),
  dash `DS.Size.emptyBlockDash` (4, as [4, 4]; from the 2026-09-23 Figma
  read, §0), padding `DS.Space.l` horizontal and
  `DS.Space.emptyBlockVertical` (40) vertical, no fill, content centered.
  Since #889, screens use `BeidEmptyState` (§10), which owns this frame
  and the common title/description/action layout. `BeidEmptyBlock` is
  its frame implementation, not a second screen-level empty-state API.
  The former reference here to `DailySummaryView` described a removed
  screen; it is not a current empty-state caller.

Radii in `DS.Radius`: `control 12 / card 16 / seal 28 / pill 999 /
glyph 24 / emptyBlock 16 / nowCard 20`. All rounded rectangles use
`style: .continuous`. `glyph` is the `BeidGlyph` icon roundel's radius,
folded from `BeidDesign.Radius.glyph` by #628; #631 removes it with the
icons. The same fold moved `BeidDesign.Radius.card` (18) to
`DS.Radius.card` (16) and `BeidDesign.Radius.control` (14) to
`DS.Radius.control` (12), so the components that used them lost 2pt of
radius (§7's token-fold note).

**[Android counterpart, verified `ui/theme/Spacing.kt`'s `BeidRadius`:**
`control 12.dp / card 16.dp / seal 28.dp / pill 999.dp / emptyBlock 16.dp /
nowCard 20.dp` — equal to `DS.Radius` since 2026-11-18 — plus
`glyph 24.dp`, `BeidGlyph`'s icon roundel, an Android-only token
(`Tokens.swift` has had no `DS.Radius.glyph` since #631). **iOS-only as written:**
`style: .continuous` names SwiftUI's continuous/squircle corner curve;
Compose's `RoundedCornerShape` (what `BeidRadius` values are consumed
through, e.g. `BeidSurface.kt`) is a standard circular-arc rounded
rectangle with no continuous-corner equivalent — this is a real visual
difference, not just an API rename.**]**

- MUST: Proof cards and event cards use `DS.Radius.card`. **[iOS-only as
  written for now: no Android proof/event card exists yet (§11) — the
  token itself (`BeidRadius.card`) is already used by `BeidPanel`
  (`ui/designsystem/BeidPanel.kt`), Android's closest current analogue.]**
- MUST: Seal/ceremony surfaces use `DS.Radius.seal`. **[iOS-only as
  written for now: no Android ceremony/seal surface exists yet — `BeidGlyph`
  uses `BeidRadius.glyph` (24dp), not `BeidRadius.seal`, for its icon
  roundel (verified `BeidGlyph.kt`), so this is not yet exercised on
  Android at all, not a mismatch.]**
- SHOULD: Separation via a `strokeHairline` hairline and whitespace, not
  heavy drop shadows. Beid surfaces are matte and physical, not floaty.
  **[Android counterpart, verified consistent: `Modifier.beidSurface`
  (`BeidSurface.kt`) is exactly a `surfaceCanvas` background + 1dp
  `strokeHairline` border — no shadow API used anywhere in
  `ui/designsystem/`. Android removed `surfaceRaised` on 2026-11-18
  (§5).]**
  *Flat 2b note (2026-09-22): "material" no longer qualifies; elevation is
  hairline and whitespace only, and shadows are FORBIDDEN (above).*

  > **Superseded by #628 (2026-09-23).** `DS.Color.surfaceRaised` was
  > removed on iOS (its value was `bg`'s, and Flat 2b has no raised
  > surface; §5), so the rule no longer names it. Previously (verbatim):
  >
  > - SHOULD: Elevation via material or `surfaceRaised` + hairline stroke, not
  >   heavy drop shadows. Beid surfaces are matte and physical, not floaty.

> **Superseded 2026-09-22 (owner decision, beid#627,
> [D-627](docs/decisions/issue-627-flat-2b.md)).** No glass, no materials,
> no blur (above). #630 removed the code (2026-09-23), including the five
> iOS 26 availability gates that existed only for glass; the deployment
> target was iOS 17 (`ios/project.yml` — a fact, not a decision made
> here).
> Provenance: the "Materials:" bullet and the `glassEffect` MUST were added
> in revision round 1 (`79cd005`, NAOE Kenichi, 2026-07-10; §C "Adopted
> (structural; PROPOSAL tags unchanged)"); the blur FORBIDDEN is from the
> initial contract (`14ebd53`, 2026-07-10) and survives in stricter form
> as "no blur at all". Previously:
>
> - Materials: the deployment target is iOS 17, so iOS 26 Liquid Glass APIs
>   (e.g. `glassEffect`) are usable only behind availability gates
>   (`if #available(iOS 26, *)`), never unguarded. Standard SwiftUI
>   controls/navigation adopt the new system appearance automatically when
>   the app is rebuilt with the iOS 26 SDK — prefer that free adoption. For
>   pre-26 fallback and overlay chrome, use system materials
>   (`.ultraThinMaterial` etc.). **[iOS-only as written: an iOS deployment-
>   target/availability-gating concern with no Android analog. Android's
>   `beidSurface` has no OS-version branch at all — its own kdoc states it
>   is "the fallback path alone, always applied" (`BeidSurface.kt`).]**
> - MUST: Custom `glassEffect` use requires explicit design approval
>   (a `DesignException` link). Glass is a functional layer for controls and
>   navigation, not content decoration — proof/ceremony artwork is content
>   and does not get glass by default. No glass-on-glass nesting. **[iOS-only
>   as written: `glassEffect` does not exist on Android; there is no glass
>   layer to require approval for or to nest.]**
> - FORBIDDEN: Faking glass with arbitrary blur rectangles. **[iOS-only as
>   written: Android has no glass effect to fake — not applicable, not a
>   named counterpart.]**

### 8a. Liquid Glass materials (design-approved surface, DesignException: this section)

> **Platform scope:** iOS-only as written, for the entire subsection —
> not merely untranslated. Liquid Glass is an iOS 26 SDK API family with
> no Android analog at all, not a mechanism that needs an Android name.
> Android's own `Modifier.beidSurface` (`ui/designsystem/BeidSurface.kt`)
> already states this directly in its kdoc: it is "material-fallback path
> only... Android has no Liquid Glass equivalent and no 'below OS 26'
> branch to speak of, so this is that fallback path alone, always
> applied." Android's matte/hairline surface treatment is §8's material
> rule (already covered there), not a renamed instance of anything in this
> subsection — nothing below needs or gets an Android counterpart tag.
>
> **Flat 2b (2026-09-22):** this whole subsection is superseded (below);
> Android was never bound by it.

> **Superseded 2026-09-22 (owner decision, beid#627,
> [D-627](docs/decisions/issue-627-flat-2b.md)).** All of §8a is replaced
> by §8's Flat 2b surface rules: no glass, no materials, no blur. #630
> removed `beidSurface`'s glass path, the glass button styles and
> `BeidGlassGroup` (2026-09-23), so the code the text below describes no
> longer exists (§8 "Surfaces (#630)"). The five iOS 26 availability gates
> existed only for glass and went with it; the deployment target was
> iOS 17 (a fact about `ios/project.yml`, not a decision made here).
> Provenance: added in `0d6394f` (NAOE Kenichi, **2026-07-22**, PR #49),
> with its own `DesignException: this section` in the heading; §C has no
> row for it. Ken's "ふんだんに" (generously) directive, quoted below, is
> retired with it. Overturned on the owner's authority without Ken's
> sign-off; Ken is to be informed afterwards.
> Previously (verbatim):
>
> Beid expresses Liquid Glass through the quiet-field-instrument register, not
> against it: glass is restrained, matte-adjacent, and reserved for chrome —
> never a decorative flourish layered onto content or artwork.
>
> - **The one sanctioned mechanism**: `View.beidSurface(interactive:cornerRadius:fallback:)`
>   in `ios/Beid/DesignSystem.swift`. On iOS 26+ it applies `.glassEffect`
>   (regular, `.interactive()` only when the surface is genuinely tappable);
>   below iOS 26 it falls back to a system `Material` plus a
>   `DS.Color.strokeHairline` stroke. This modifier owns the entire surface
>   fill — call sites MUST NOT pair it with a separate
>   `.background(material:)`/`.background(color:)`. (A real instance of this
>   bug shipped in the original `beidGlass` helper: `BeidPanel` and
>   `ProofCardView` both painted `.background(.regularMaterial, in: …)`
>   *underneath* `.glassEffect(...)`, stacking two materials on iOS 26 — the
>   exact glass-on-glass nesting this document forbids. Fixed by folding the
>   fallback material into `beidSurface` itself, so glass and material are
>   mutually exclusive by construction, not by call-site discipline.)
> - **Where glass applies** (functional chrome, per the existing §8 rule):
>   `BeidGlyph` (icon roundels), `BeidPanel` (metadata/status card
>   backgrounds), `ProofCardView` (interactive grid cards — `interactive:
>   true`, since tapping opens the detail screen), `BeidPrimaryButton`
>   (`.buttonStyle(.glassProminent)`) and `BeidSecondaryButton`
>   (`.buttonStyle(.glass)`), `BeidBulletRow`'s icon roundel.
> - **Where glass does not apply**: `DS.Color.surfaceCanvas` screen
>   backgrounds (a root background is structural, not a floating control —
>   glassing it would remove the "matte and physical" ground everything else
>   sits on); proof/ceremony artwork (`DS.Artwork.proofCardGradient`, seal
>   moments) — content, per the existing §8 rule, not chrome; `AccountSheetView`'s
>   `List` rows (§2.10: standard containers first; a system `List` already
>   gets the platform's own Liquid Glass row treatment on iOS 26 for free —
>   wrapping rows in `beidSurface` on top of that would itself be
>   glass-on-glass); the `WalletConnectPairingView` QR code surface and the
>   `EventCodeEntryView` text-field container, which stay `surfaceRaised` +
>   hairline — a scan target and a text-entry field are read, not tapped as
>   chrome, so matte legibility wins over glass.
> - **Grouping**: `BeidGlassGroup` (also in `DesignSystem.swift`) wraps
>   `GlassEffectContainer` on iOS 26+ (plain passthrough below it). Use it
>   around any cluster of `beidSurface`-backed views that sit close together
>   on one screen, so iOS 26 can blend/merge them in one render pass instead
>   of compositing each independently — `BeidScreen` wraps its whole
>   content+footer stack (covers every state-screen pattern: glyph header +
>   panel + CTA), `CollectionHomeView` wraps the proof-card grid,
>   `ItemDetailView` wraps its three stacked panels. Do not wrap views that
>   are far apart or on different screens; that defeats the container's
>   purpose per the upstream guidance.
> - **Deployment target**: stays iOS 17 (`ios/project.yml`); every Liquid
>   Glass call site is gated behind `#available(iOS 26, *)` with a real
>   fallback, never unguarded. Ken's "ふんだんに" (generously) directive is
>   read as *thorough adoption of the sanctioned surface pattern across every
>   eligible chrome element*, not as raising the minimum OS — beid's existing
>   users on iOS 17–25 get an equivalent matte-material look (the pre-26
>   fallback path in `beidSurface` now draws its hairline stroke from
>   `DS.Color.strokeHairline` instead of the previous `.separator.opacity`,
>   a deliberate token-correctness fix, not a value-preserving no-op); iOS 26
>   users get glass. No `DesignException` is
>   needed for staying on iOS 17; raising the deployment target is a
>   business decision (device-support cutoff) outside this design pass's
>   scope.

## 9. Motion and Haptics

> **Platform scope:** iOS-specific mechanism — Android counterpart named,
> with a real caveat. The spring-first/interruptible/reduce-motion/
> haptics-at-commits *principles* are platform-neutral; the exact
> parameter values are not portable as-is (below). Verified: Android has
> **no** motion/animation/haptics code at all today — no `spring(`,
> `animate*AsState`, `rememberInfiniteTransition`, or haptic-feedback call
> anywhere under `ui/`, and no `DS.Motion`-equivalent token namespace
> exists under `ui/theme/` (§4). This section is entirely unimplemented on
> Android, not implemented differently.

Motion is spring-first and interruptible. Springs are parameterized by
damping and response (`DS.Motion`), not fixed-duration curves.

| Token | Value | Use |
| --- | --- | --- |
| `DS.Motion.fast` | spring, response 0.25, damping 1.0 | Press feedback, small state flips |
| `DS.Motion.standard` | spring, response 0.35, damping 1.0 | Default transitions |
| `DS.Motion.entrance` | spring, response 0.5, damping 0.85 | Content entering (event card in `EventFoundView`) |
| `DS.Motion.proofResolve` | spring, response 0.6, damping 0.8 | Proof seal ceremony |
| `DS.Motion.sensingPulsePeriod` | 1.8 s | One radar pulse cycle in `SensingView` |
| `DS.Motion.screenTransition` | spring, response 0.36, damping 1.0 | Root screen switches (`RootView`; in regular width Home appears at once, #1155) and scan-flow phase switches (`ScanFlowView`) |

`DS.Motion.screenTransition` is `BeidDesign.Animation.soft` moved into
`DS` unchanged by #628 (2026-09-23); #657 later corrected its damping to
1.0. `BeidDesign.Animation.entrance`,
which was an alias of `DS.Motion.entrance`, is gone; its call site uses
`DS.Motion.entrance` directly (§7's token-fold note).

**[iOS-specific mechanism, not a numeric port: Compose's spring API
(`androidx.compose.animation.core.spring`) is parameterized by
`dampingRatio`/`stiffness`, not SwiftUI's `response`/`damping`. These are
different curve parameterizations — a future Android motion-token file
would need its own `dampingRatio`/`stiffness` pairs tuned to feel
equivalent, not these response/damping numbers relabeled. No such file
exists yet (see the section tag above).]**

Rules:

- MUST: Default to critically damped (damping 1.0). Overshoot (damping < 1)
  is reserved for moments that carry momentum or ceremony: `entrance` and
  `proofResolve`. **[Platform-neutral principle; Android counterpart would
  use `dampingRatio = Spring.DampingRatioNoBouncy` (critically damped) by
  default, `Spring.DampingRatioMediumBouncy`-class values reserved for
  ceremony/entrance — not yet implemented.]**
- MUST: Animations are interruptible — never lock out input during a
  transition; animate from the current (presentation) value. **[Platform-
  neutral principle; Compose counterpart is animating from an
  `Animatable`'s live value, same as SwiftUI's presentation-value
  interruption — not yet implemented.]**
- MUST: Honor Reduce Motion — replace slides/springs with opacity
  cross-fades; the `SensingView` pulse loop degrades to a static state with
  a subtle opacity breathe or none at all. **[Android counterpart:
  Android's system motion-reduction setting
  (`Settings.Global.ANIMATOR_DURATION_SCALE` / the "Remove animations"
  accessibility setting) is the platform analogue to iOS's Reduce Motion.
  Not read or honored anywhere in the current Android codebase — a real
  gap, not a naming gap.]**
- SHOULD: Haptics only at meaningful commits: event found (light), the
  session's Record stored for the first time while the opening is on screen
  (success, once), proof sealed (success). The end of the opening (§11) has
  none. FORBIDDEN: haptics on every phase change of
  `ScanPhase`. **[Android counterpart: `HapticFeedback`/
  `LocalHapticFeedback.current.performHapticFeedback(...)`, same
  restraint rule. No haptic call exists anywhere in the current Android
  codebase — not yet exercised, so the FORBIDDEN clause has no current
  violation to point at either.]**
- FORBIDDEN: `repeatForever` animations on screens other than `SensingView`,
  and continuous motion anywhere but there and in the opening of a session,
  `SensingGravityView`
  (ambient motion is the Encounter Field motif's privilege, nobody else's).
  **[iOS-only as written for now: no Android screen has an ambient/looping
  animation at all today (no `SensingView` counterpart exists — §11), so
  there is currently nothing on Android for this FORBIDDEN clause to
  either permit or forbid. The Android counterpart mechanism, when a
  sensing-phase screen lands, would be `rememberInfiniteTransition`.]**

## 10. Component Inventory

> **Platform scope:** annotated per component below. As a general note,
> every Android component cited here lives under
> `android/app/src/main/kotlin/org/levarac/beid/ui/designsystem/` and was
> read directly, not assumed by analogy to its iOS name.

Real components in this codebase. Each entry is the contract for reuse.

> **Flat 2b annotation (2026-09-22, beid#627,
> [D-627](docs/decisions/issue-627-flat-2b.md)).** The entries below
> describe **today's code** and stay accurate until the implementing issues
> land. Where an entry names glass/`beidSurface` (#630), the per-proof
> gradient (#633), a close (X) or other icon (#631), or the motif accents
> `signalActive`/`signalWarning`/`proofSeal` (#628), that part is migration
> debt against §5/§8/§12, not precedent for new work. Flat 2b's Library
> components (§0) replace these as the implementing issues land.
>
> **Update (#628, 2026-09-23).** The motif-accent part is done: those three
> tokens are gone from iOS, tints are `actionPrimary`, and status dots use
> `statusOn`/`statusPending`/`statusOff` (§5). The entries below name the
> current tokens; Android notes still name Android's own.
>
> **Update (#630, 2026-09-23).** The glass part is done: `beidSurface` is
> a `surfaceCanvas` fill plus a 1 pt `strokeHairline` border with no glass
> path, and `BeidGlassGroup` and the glass button styles are gone (§8
> "Surfaces (#630)"). Where an entry below names `beidSurface`, it is that
> flat surface, no longer migration debt.

### Component: BeidEmptyState

**Platform scope:** iOS presentation only (#889, maintainer decision
2026-11-24). Android native components and shared behavior are unchanged.

Use this component whenever a screen or section has no content to show:
an empty collection, missing stored content, or an unavailable result.
It accepts a short localized title, an optional localized description,
an optional SF Symbol, and optional actions. Keep existing factual copy;
an unavailable value must not become a zero, a successful save, or a
delivery/verification claim. A title may be added above existing explanatory
copy to make the state easy to scan. One sentence may be split between title
and description without changing its words.

`BeidEmptyState` lives in `ios/Beid/DesignSystem.swift`. It uses the
`BeidEmptyBlock` dashed frame (§8), centered `DS.Font.Library.title17`
and `body13`, `DS.Color.textPrimary` / `textSecondary`, and `DS.Space`
spacing. Text wraps at Dynamic Type sizes; it has no fixed height or line
limit. Children remain separate accessibility elements, with existing text
and action identifiers retained. The optional symbol is decorative and hidden
from accessibility; current callers need no symbol.
Copy is passed as `LocalizedStringKey`. Callers that hold runtime values or a
translator comment pass prebuilt `Text` through the `text:` initializers.

This follows the title/description/actions structure of SwiftUI's
[`ContentUnavailableView`](https://developer.apple.com/documentation/swiftui/contentunavailableview).
A small DS component is used because the same state must fit inline report
sections as well as empty screens while retaining the existing dashed frame,
bundled type ramp and DS insets. This is an explicit adjustment from the old
Figma-only empty-block title convention; native navigation, menus and buttons
keep their OS behavior.

Callers cover Records (both groupings), nearby-event search,
Event detail's empty records, Session measurements/artwork/time bands/reports,
missing Report detail, Record delivery/receipt/result sections, empty or
unreadable saved venue packs, Venue broadcast before a pack is loaded, and
the unsaved-record stop outcome. Preserve empty versus unreadable distinctions.
Individual unavailable metadata values, zero counters, live status/guidance,
and deliberately omitted empty sections are not empty-state layouts.

### Component: RecordsHomeView.recordTile

> **Platform scope:** iOS-only as written — no Android counterpart exists.
> There is no Android `CollectionHomeView` (§11), so there is no Android
> proof-card grid for this component to render into. `DS.Artwork.proofCardGradient`
> also has no Android counterpart (§5). Not renamed, not deferred to
> another component — absent.

- Purpose: One collected record in the `RecordsHomeView` grid.
- Use when: Rendering a `Proof` in a collection context.
- Don't use when: Event-level summaries, onboarding illustrations, detail
  hero (that is `ItemDetailView`'s header).
- API: `recordTile(_:group:isOpen:)`.
- Artwork: `RecordSigilSlot` at `.recordsGrid` (104 pt), or a neutral
  ring without data. The event name below uses `title17`.
- States: default and terminally stopped submissions. No "collected"
  checkmark or peer-count row on the card face as of the 04 redesign —
  peers-verified stays visible on `ItemDetailView` only. When one or more
  linked reports stop terminally, Records shows a text marker with the
  distinct stopped report count. Grouped event rows and grid tiles count
  distinct linked report IDs across the event's sessions; each SESSIONS row
  marks only reports linked to that session. Count report IDs, never event
  names; omit a marker when report status is unavailable. This state does not
  use color. Record detail states the stopped and total report counts, that the
  Record is kept on this device, and that this app can't resend stopped reports.
  It preserves a simultaneous permission message. Pending or accepted reports
  alone have no stopped marker, and Now
  stays unchanged. Signature evidence belongs in `ItemDetailView`.
  Revisit if a future design pass wants a compact card-level signature
  badge; it MUST pair color with a symbol per §2.9.
- Accessibility: one button labeled "Record for {eventName}". Its value
  includes the stopped marker and artwork summary when available.

### Component: ScanFlowView (phase container)

> **Platform scope:** iOS-only as written. Android's counterpart is the
> Sensing details page (`SensingDetailsRoute`), opened from Now, where
> `ScanFlowScreen` draws all four phases in one live panel.
> iOS pushes a container that switches between phase views. For Android,
> see §11's Android note on the scan flow for the verified current shape.
> This is a structural difference, not a missing name.

- Purpose: Pushed detail hosting the sensing flow, switching on
  `SensingCoordinator.phase`. On iOS a phone with no peer stays in sensing.
  Its first same-event peer takes it directly to recording. Tests with a
  higher threshold also exercise eventFound before recording. Signal loss
  remains a separate branch.
- Use when: Open details from Now's `NavigationStack` through
  `navigationDestination(isPresented:)`.
- Don't use when: Anything else — there is exactly one scan flow.
- Rules: native Back returns to Now without ending participation. The lower
  STOP SENSING control opens confirmation, while DONE is available after
  successful finalization. Each phase view owns content, and this container
  owns its navigation and stop controls. See §11 for the lifecycle contract.

### Component: Sensing pulse (in SensingView)

> **Platform scope:** iOS-only as written — no Android counterpart exists
> (§9's motion section already establishes Android has zero animation code
> today). Android's radar is part of the live panel on Sensing details and
> does not pulse.

- Purpose: The Encounter Field ambient indicator while scanning.
- Required tokens: `DS.Color.actionPrimary` (the screen tint the rings
  follow), `DS.Motion.sensingPulsePeriod`.
- Rules: the only permitted `repeatForever` animation; MUST degrade under
  Reduce Motion (§9); center symbol needs `.accessibilityHidden(true)` with
  the state conveyed by the title text.
- Signal strength (#652, 2026-09-23): the graph's radial axis is BLE signal
  strength, and it is **used for display only, never for any decision**. No
  beid decision reads it, and records, signatures and submissions do not
  contain it — #652's tests pin that; this sentence does not, and no lint
  rule can. A node with no usable measurement yet MUST be drawn at the
  weakest position — outermost — never at the center. On a graph whose
  semantic is "distance from center = signal strength", drawing an
  unmeasured node at the center would make the strongest possible proximity
  claim from zero measurement: absence of evidence must never render as
  evidence of proximity. The damping that keeps nodes from jittering
  (smoothing plus redraw coalescing) is **not verified on real hardware** —
  no device was run for this change, so its constants are unverified, not
  tuned; only a run on real devices with real peers moving settles them.
  The drawing itself is #634, not #652 — #652 builds the data path #634
  consumes.
- *Flat 2b (2026-09-22): the pulse is replaced by the sensing graph
  (#634), which carries a VoiceOver summary (§13). Its former tint,
  `signalActive`, was removed by #628 (2026-09-23).*

### Component: BeidStatusPill

> **Platform scope:** iOS-specific mechanism — Android counterpart named,
> with a deliberately different API shape (not just a port). Android's
> `BeidStatusPill` (`ui/designsystem/BeidStatusPill.kt`) is real and in
> production use (`RecordsScreen`, `TodaySummaryScreen`). The live panel
> shows its state in a line with a dot, as on iOS, and uses no pill.

- Purpose: A dot and label for a paused state. `SensingSessionSurface`
  shows Sensing or Signal lost in a line with a green or amber dot,
  `labelMono11` and `textSecondaryOnInk`. It uses no pill, so no iOS screen
  shows this component today.
- Use when: A screen needs a compact, glanceable state readout that is not
  a navigable control.
- Don't use when: The status is interactive (use a button/toggle) or needs
  more than a dot + one line of text (use a bespoke row instead).
- API: `BeidStatusPill(state:)`, `state: BeidStatusPill.State` —
  `.sensingPaused`. **[Android's actual API
  diverges here on purpose, per its own kdoc: `BeidStatusPill(label:
  String, tone: Tone)` where `Tone` is `Active`/`Paused`/`Neutral`/`Sealed`
  and carries **no string** — the caller supplies `label` via
  `stringResource`. This keeps English wording out of the Kotlin
  enum. See §15 for the current rule. `Neutral`/`Sealed` are
  Android-only tones that iOS's `State` enum doesn't have.
  `RecordsScreen`'s two-state signature pill (beid#121) uses `Neutral`
  and `Active`; `TodaySummaryScreen` uses `Sealed` for reports the
  operator has received.]**
- Required tokens: `DS.Space.m` (horizontal padding), `DS.Space.s`
  (vertical padding and the dot-label gap), `DS.Size.statusDot`,
  `DS.Radius.pill` (via `beidSurface`), `DS.Font.supporting`,
  `DS.Color.textSecondary` (label), `DS.Color.statusPending` (dot).
  **[Android counterpart: the same roles
  by Android name — `BeidSpacing.m`/`.s`, `BeidSize.statusDot`,
  `BeidRadius.pill` via `beidSurface`, `MaterialTheme.typography.bodyMedium`,
  `BeidTheme.colors.textSecondary`/`.statusOn`/`.statusPending` —
  verified in `BeidStatusPill.kt` (2026-11-18). The dots of Android's
  two extra tones are `textPrimary`: `Sealed` by #628's `proofSeal` rule,
  `Neutral` by the 2026-11-18 decision (§5).]**
- State: `.sensingPaused` ("Sensing paused", `statusPending` dot).
  The label names the state, so color is never the only signal (§2.9).
  **[Android: same "label color never
  changes, only the dot" rule — verified `BeidStatusPill.kt` always uses
  `textSecondary` for the label regardless of `tone`.]**
- Accessibility: dot is `.accessibilityHidden(true)` (decorative — state is
  named by the label text); label is a plain `Text`, not merged into a
  combined accessibility element, so it stays independently queryable by
  its string. **[Android counterpart: the dot `Box` carries no semantics
  node (the Compose equivalent of `.accessibilityHidden(true)` — verified
  no `.semantics {}` on the dot in `BeidStatusPill.kt`); the label is a
  plain, unmerged `Text`.]**
- A status dot always sits beside its text label (§5).

### Component: BeidBulletRow

> **Platform scope:** iOS-specific mechanism — Android counterpart named,
> component exists (`ui/designsystem/BeidBulletRow.kt`) but **has no
> current production caller**. `BluetoothPermissionScreen` reproduces its
> *text* layout by hand instead of calling it (verified — see the
> component's own note below).

> iOS removed this component. The entry below describes the Android one and
> keeps the former iOS names for comparison.

- Purpose: One benefit/permission bullet — an icon roundel plus a title, and
  optionally a second, smaller supporting sentence.
- Use when: A state screen needs a short list of benefit/permission bullets.
- Don't use when: The row needs numbering/sequence (use
  `BeidNumberedStepList` instead) or is itself a full panel/card.
- API: `BeidBulletRow(systemImage: String, title: LocalizedStringKey, subtitle: LocalizedStringKey? = nil)`.
  Omit `subtitle` for a title-only row. **[Android's actual signature:
  `BeidBulletRow(icon: ImageVector, title: String, tint: Color, subtitle:
  String? = null)` — `icon` takes a real `ImageVector`, not a symbol-name
  `String`, and `tint` is a required parameter with no ambient-tint
  fallback (Compose has no ambient `.tint()` — see §5's accent-map note).
  Verified `BluetoothPermissionScreen.kt` does **not** call this component:
  its kdoc states the scaffold has no `material-icons-core`/`-extended`
  dependency, so it reproduces `BeidBulletRow`'s title+subtitle text layout
  by hand instead, without an icon roundel at all.]**
- Required tokens: `DS.Space.s`/`DS.Space.xs` stack spacing, `DS.Font.cardTitle`
  (title), `DS.Font.meta` + `DS.Color.textSecondary` (subtitle),
  `DS.Radius.control` + `DS.Size.bulletIcon` (icon roundel; folded from
  `BeidDesign` by #628, §7). Icon tint follows ambient `.tint()`, which is
  `actionPrimary` on every screen since #628 (§5 has no motif accents).
  **[Android counterpart:
  `BeidSpacing.s`/`.xs`, `MaterialTheme.typography.titleMedium` (title),
  `.labelSmall` + `BeidTheme.colors.textSecondary` (subtitle),
  `BeidRadius.control` + `BeidSize.bulletIcon` (icon roundel) — verified
  1:1 in the component file, even though nothing calls it yet.]**
- Accessibility: icon roundel is `.accessibilityHidden(true)` (decorative;
  the title/subtitle text already carries the meaning). **[Android
  counterpart: the `Icon` carries no `contentDescription`
  (`contentDescription = null`) — verified.]**
- The icon roundel is superseded (§12). `BluetoothPermissionView` uses
  one paragraph and a note.

### Component: BeidNumberedStepList

> **Platform scope:** iOS-specific mechanism — Android counterpart named
> and, unlike `BeidBulletRow`, **actually called** in production
> (`BluetoothOffScreen`, verified).

> iOS removed this component. The entry below describes the Android one and
> keeps the former iOS names for comparison.

- Purpose: Sequential numbered instructions in a bordered card — one filled
  index badge + one line per step.
- Use when: A recovery/setup screen needs an ordered short sequence.
  `BluetoothOffView` gives one sentence of instructions without steps.
- Don't use when: The list isn't ordered (use `BeidBulletRow` instead) or
  has more than a handful of steps (this is not a scrolling list).
- API: `BeidNumberedStepList(steps: [LocalizedStringKey], labelColor: Color = DS.Color.labelOnActionPrimary)`.
  **[Android's actual signature makes both `badgeColor` and `labelColor`
  required, with no default: `BeidNumberedStepList(steps: List<String>,
  badgeColor: Color, labelColor: Color)`. The component's own kdoc gives
  the reason directly: iOS defaults the badge fill to the screen's ambient
  `.tint()`, but Compose has no ambient tint to read implicitly, so both
  colors are caller-supplied instead of defaulted.]**
- Required tokens: `DS.Space.m`/`DS.Space.s`/`DS.Space.xs` spacing,
  `DS.Font.meta` (badge number) + `DS.Font.body` (step text),
  `DS.Radius.card` + `DS.Size.stepBadge` (badge; folded from `BeidDesign`
  by #628, §7), hairline
  `Divider()` between rows. **[Android counterpart, verified 1:1:
  `BeidSpacing.m`/`.s`/`.xs`, `MaterialTheme.typography.labelSmall` (badge
  number) + `.bodyLarge` (step text), `BeidRadius.card` + `BeidSize.stepBadge`,
  `HorizontalDivider`.]**
- Rules: the badge fill follows ambient `.tint()` so it always matches the
  hosting screen's tint (`actionPrimary`, §5) — `labelColor` MUST be that
  tint's on-fill pairing token (`actionPrimary` fill →
  `labelOnActionPrimary` label, the default; the same rule
  `BeidPrimaryButton` follows). Never hardcode a specific `DS.Color` for
  the badge fill; that would fight whatever tint the screen sets.
  **[Android counterpart: same pairing rule, enforced by the caller
  instead of an ambient tint — verified `BluetoothOffScreen` passes
  `actionPrimary`/`labelOnActionPrimary` explicitly together
  (2026-11-18, §5).]**

  > **Superseded by #628 (2026-09-23).** `signalWarning` and
  > `labelOnWarning` were removed on iOS. Previously (verbatim):
  >
  > - Rules: the badge fill follows ambient `.tint()` so it always matches the
  >   hosting screen's single motif accent (§5) — `labelColor` MUST be that
  >   tint's on-fill pairing token (e.g. `signalWarning` fill → `labelOnWarning`
  >   label, the same rule `BeidPrimaryButton` follows).
- Accessibility: badge + step text read as one line per row; no separate
  accessibility grouping needed since nothing is interactive. **[Android
  counterpart: `Modifier.semantics(mergeDescendants = true) {}` on each row
  — verified, the direct Compose equivalent of
  `.accessibilityElement(children: .combine)`.]**
- *Flat 2b (2026-09-22): the tint-following badge fill is migration debt
  (§5 accent map superseded; #628, #643).* #628 (2026-09-23) removed the
  accent map's tints, so the badge now follows `actionPrimary`; the
  component itself is still #643's.

### Component: State screen (pattern shared by 01/02/03/06d)

> **Platform scope:** iOS-specific mechanism — Android counterpart
> exists in the design system (`BeidStateScreen`,
> `ui/designsystem/BeidStateScreen.kt`) but, like `BeidBulletRow`, **has no
> current production caller** — verified: no screen under `ui/screens/`
> calls `BeidStateScreen(`. `BeidStateScreen.kt`'s own kdoc claims it is
> "used by Welcome, BluetoothPermission, BluetoothOff, and SignalLost";
> that claim does not match current source and should not be repeated as
> fact from this document. All of `WelcomeScreen`/`BluetoothPermissionScreen`/
> `BluetoothOffScreen` instead hand-roll this pattern's text layout without
> the shared container, each citing the same no-`material-icons`-dependency
> reason in their own kdoc.

- Purpose: Icon/artwork → title → supporting text → optional bottom CTA.
  Used by `WelcomeView`, `BluetoothPermissionView`, `BluetoothOffView`,
  and `SignalLostView`.
- Required tokens: `DS.Space.l` stack spacing, `DS.Space.pageMargin`
  margins, `DS.Font.sectionTitle` and `DS.Font.supporting`, bottom CTA with
  `DS.Font.cta`. Welcome uses `DS.Onboarding` gaps,
  `labelMono11` for the header, `display52` for the title and `body15` for text.
  Bluetooth permission and off use `title19`, `body15` and `body13` with
  the native action below. **[Android counterpart, verified in
  `BeidStateScreen.kt`/`BeidScreen.kt`: `BeidSpacing.l` stack spacing,
  `BeidSpacing.pageMargin` margins, `MaterialTheme.typography.titleLarge`/
  `headlineMedium` + `.bodyLarge`, footer CTA with `.labelLarge`.]**
- Rules: This is a conceptual pattern, not a missing phase-2 task. Extract a
  shared `StateScreen` container only when a new reuse case justifies it;
  until then new state screens match the required slots and tokens above
  without pixel-copying an existing view. **[On Android this needs the
  opposite caution stated in the reverse direction: the shared container
  (`BeidStateScreen`) already exists but is unused because of the
  material-icons dependency gap (§12) — do not describe it as "missing,"
  and do not assume every future icon-bearing state screen should skip it
  the way today's three do.]**

### Component: Detail meta row (keyValueRow in ItemDetailView)

> **Platform scope:** iOS-only as written — and not merely absent. Where
> Android *does* have a comparable surface (`RecordDetailScreen`, beid#122),
> its current design **deliberately does not** show an unconditional
> "Verified" status. `RecordDetailScreen.kt`'s
> own kdoc cites beid#222 rejecting "a measured-looking zero" and beid#240
> having already forced the removal of an unbacked "Verified" claim twice,
> and states its four rows use only "Recorded"/"Not yet available" instead.
> Do not add an unconditional status to Android. `DS.Artwork.proofCardGradient`/
> `DS.Size.itemDetailArtwork` also have no Android counterpart (§5, §17).

- Header: the event name is the navigation title. A centered
  `RecordSigilSlot` at `.proofDetail` shows the Sigil or a neutral ring.
  An incomplete recording shows its status and reason below the artwork.
- The Event name disclosure precedes RECORD ID, DATE, METHOD, SIGNATURE
  and WITH. Labels use `labelMono10`, values `title15`. The abbreviated
  Record ID uses `labelMono13Value`. VoiceOver reads the full ID.
- SIGNATURE shows "Self-signed on device" only with a matching local
  self-signature. Otherwise it shows "NOT AVAILABLE". A legacy binding
  alone does not count. There is no Status row. Never rely on color alone.
  Only third-party verification permits "Verified". On-chain and protocol
  verification claims and a TOKEN ID row are FORBIDDEN (§15).

### Pattern: Primary CTA button

> **Platform scope:** iOS-specific mechanism — Android counterpart named
> and in production use (`BeidPrimaryButton`, verified across
> `WelcomeScreen`/`EventJoinScreen`/`ManualEventCodeScreen`).

- Purpose: `BeidPrimaryButton` is the shared capsule for the main action.
  Bluetooth permission and off use the native action below.
  **[Android's actual CTA strings for this same role are "Get
  Started" (`welcome_get_started`) and "Join event"
  (`event_join_button`) — not "Sense Event", which iOS no longer has
  either (#635); see #24's discussion in
  `docs/decisions/issue-339-design-md-android-scope.md`.]**
- Rules: Use `DS.Font.cta` and the full width inside `DS.Space.pageMargin`
  on compact state screens (§7). Use `actionPrimary` with
  `labelOnActionPrimary`. The inverse tone pairs `actionInverse` with
  `labelOnActionInverse` (§5). Never rely on the default tint or label
  color. A state screen has one. On iOS, Now shows a Join button for each
  event it lists, and after a saved Record it pairs View record with the
  inverse Look for events. **[Android counterpart, verified
  `BeidButtons.kt`: `BeidPrimaryButton` is a
  Material3 `Button` (the Compose equivalent of `.borderedProminent`),
  label `MaterialTheme.typography.labelLarge`, `fillMaxWidth()` inside
  `BeidSpacing.pageMargin`-padded content, min height 52dp. `containerColor`/
  `contentColor` are required parameters with no default — the same "no
  default tint" rule, enforced the same way `BeidNumberedStepList` enforces
  it (by requiring the caller to pass it, since Compose has no ambient
  tint to fall back to).]**
- *Flat 2b (2026-09-22): the accent-map tint is superseded. The Flat 2b
  primary button is `Button/Primary`: an `ink` pill with a `bg` label,
  0.8 opacity when pressed (spec §7; §5, #628). Its English label
  uses sentence case (§15).* Its tokens since #628 (2026-09-23):
  `actionPrimary` / `labelOnActionPrimary`,
  `DS.Size.primaryButtonMinHeight` (56) and, for Size=Small,
  `DS.Size.compactPrimaryButtonMinHeight` (52) /
  `DS.Size.compactPrimaryButtonWidth` (140). `BeidPrimaryButton` uses
  `DS.Size.primaryButtonMinHeight` (56pt), a `Capsule` background and hit
  shape, and `.buttonStyle(.plain)` on every OS version (§8).

  > **Superseded by #628 (2026-09-23).** The accent-map tints were removed
  > (§5). Previously (verbatim):
  >
  > Tint follows the
  > §5 accent map exactly: `signalActive` on sensing screens, `proofSeal` at
  > ceremony, `signalWarning` on recovery screens, `DS.Color.actionPrimary`
  > everywhere else.

- **Native Bluetooth actions (#864).** The iOS Bluetooth permission and
  off screens use SwiftUI's large bordered-prominent capsule button with
  system label typography and at least a 44 pt hit target. Use
  `DS.Color.actionPrimary` for the tint and `DS.Color.labelOnActionPrimary`
  for the label. At compact width the action stays in the bottom safe-area
  footer while its instructions scroll. At regular width the button sits
  with the instructions in a centered column to keep both within the
  same reading area.
  **[Android: Bluetooth off adds "Open Settings" and reads "Turn on Bluetooth, then return to beid." because Android can open Bluetooth settings and the settings path varies by vendor.]**

## 11. Screen Patterns

> **Platform scope:** iOS-specific mechanism — Android counterpart named
> per bullet below, verified 2026-09-07 directly against
> `android/app/src/main/kotlin/org/levarac/beid/navigation/{Screen.kt,
> AppNavHost.kt}` and `ui/screens/*.kt`. `AppNavHost.kt` is the source of
> truth for the current list of screens.
>
> Direction note: this section states what each screen's current shape
> *is*, not which platform's shape a future convergence would adopt. At
> least one area below (the entry flow) currently has Android ahead of
> iOS, not behind it — see the scan-flow bullet.

The app's navigation shape (all real, from `ios/Beid/Navigation/`):

- **Root switch**: `RootView` switches on `AppScreen`
  (welcome / eventCodeEntry / bluetoothPermission / bluetoothDenied /
  bluetoothOff / home). No route sets eventCodeEntry today: Welcome
  continues with Bluetooth permission.
  Both legacy `OnboardingMode` values enter Bluetooth permission directly;
  the compatibility flag does not introduce a wallet onboarding step.
  MUST: no screen may assume a wallet exists.
  **[Android counterpart, verified `Screen.kt` + `AppNavHost.kt`: a
  Compose-Navigation graph over nine routes — `Welcome`,
  `BluetoothPermission`, `BluetoothOff`, `EventJoin`, `Account`,
  `ManualEventCode`, `Records`, `TodaySummary`, `RecordDetail`. No
  `walletConnect` route exists (expected — gated on #124, matching
  beid#335's own comparison table). `EventJoin` stands in for iOS's
  `.home` (`Screen.kt`'s own comment says this explicitly) — there is no
  Android `OnboardingMode` equivalent (guest-first is the only path;
  Android has no wallet-first onboarding order to keep coherent, since
  wallet-first has no Android entry point yet).]**
- **Onboarding screens (01–03)**: state-screen pattern (§10), one CTA.
  `BluetoothPermissionView` explains the value in one paragraph and adds
  a note *before* the system prompt. **[Android
  counterpart: `WelcomeScreen`/`BluetoothPermissionScreen`/
  `BluetoothOffScreen` match this role, but (§10) hand-roll the layout
  instead of calling `BeidStateScreen`/`BeidBulletRow` due to the
  material-icons dependency gap (§12). `BluetoothPermissionScreen`
  explains value before `session.requestBluetoothPermission` is called,
  matching the "explain before the system prompt" rule (verified
  `AppNavHost.kt`'s composable body).]**
- **Collection home (04)**: Now handles current participation and Records
  holds saved records and events. Both tabs have an account entry in their
  top-trailing toolbar. Records also has a native view-options menu in the
  navigation bar, with an inline grouping picker (§12). Selecting either
  grouping changes the same screen, including when it has no saved records;
  the by-event rows retain their date and session count.
  Now starts discovery while visible and idle with Bluetooth on. Discovery
  alone never joins or records an event. While listening with nothing
  joinable, Now reads "Listening." and offers a compact `Enter event code`
  text control with a minimum 44-point tap target. At 30 seconds of
  uninterrupted listening, Now reads "Not found yet." and replaces the
  text control with the primary button. Both open the same code sheet.
  A joinable event ends the wait. With Bluetooth off, Now reads
  "Listening paused." and hides the action. See `updateHomeStandby` in
  `AppCoordinator.swift` and `standbyContent` in `CollectionHomeView.swift`.
  The primary nearby candidate card on Now presents the announced name
  and, when known, the registration period; the card itself does not
  join. Its `Join` button (`ios/Beid/Views/CollectionHomeView.swift:413`)
  is enabled only for a joinable event; otherwise it is disabled and the
  card says "Checking event availability…" or "This event is no longer
  available." (`:408-417,784-795`). The button's accessibility label is
  "Join" plus the event name (`:418,775-782`). Tapping it
  (`AppCoordinator.joinNearbyEventFromHome`,
  `ios/Beid/Navigation/AppCoordinator.swift:1401-1409`) re-checks the
  clock, requests Bluetooth permissions, re-reads the nearby events and
  joins only if the registry verifies the event, and at once opens the
  Sensing details screen, where a refusal reads "Can't join"
  (`ios/Beid/Sensing/SensingCoordinator.swift:3707-3790`,
  `ios/Beid/Views/ScanFlowView.swift:157`). Outside an active session
  (standby and after stopping), a
  pending-dot notice above Now's current content appears only after a send
  attempt has failed or an item has waited more than 60 seconds. It says
  "NOT SENT YET" / "Part of your Record is saved on this device but not sent
  yet. With your permission, beid tries to send it when the app is open and
  online." It follows the clock
  notice's hairline and typography style, includes pending captures and
  retryable submissions, and disappears once none qualify. Accepted records
  and terminal failures never keep it visible. The completion text
  "You can close the app" remains unchanged: records stay on the device and
  beid retries with permission when the app is next open and online. Empty state (04b)
  follows the §3 do/don't. **[iOS-only as
  written — no Android counterpart. `Screen.kt`'s own comment: `EventJoin`
  "stands in for iOS's `.home`, since Android has no post-onboarding
  collection-home screen yet." Promoting a screen to this role is
  explicitly deferred to #141 (per `Screen.kt`/`RecordsScreen.kt`'s own
  kdoc), not something this document should describe as already true.]**
- **Now registration period**: show the verified date range inside the nearby-event card. Organizer messaging is outside the product scope, so the standalone organizer tile shown in Figma is omitted.
- **Sensing detail (05–06)**: push from the Now tab's `NavigationStack`.
  The native Back button and interactive pop gesture return to Now without
  ending participation, changing the live session, or stopping its radio.
  The `Stop sensing` button sits on the light page outside the scrolling
  content and opens the stop confirmation: title "Stop sensing?", buttons
  `Stop sensing` and `Cancel` (beid#892). Message with a Record: "This ends
  your sensing session at this event. Any saved Record stays in Records on
  this device."; before any Record exists: "This ends your sensing session
  at this event. No Record has been created yet." There is one stop action
  because the app cannot discard a Record. The 1.1 screen specification's
  "Stop and keep record" / "KEEP SENSING" wording is not shipped; this alert
  is the intended behavior (`ios/Beid/Views/ScanFlowView.swift:85-95`,
  maintainer decision 2026-12-11, §17 C). `Cancel` returns to the
  unchanged session; `Stop sensing` finalizes the Record and ends
  participation, including participant advertising and relay. Only
  successful durable finalization may show the saved-record screen and say
  that the app can be closed. A stop before the first detection, while the
  session is still waiting and no Record can exist, ends participation
  immediately with no confirmation (`AppCoordinator.requestScanClose`).
  On iOS a registered session also ends after the last covered second,
  even while waiting for the first detection. At join, retain the periods
  of this event that cover consecutive seconds. Check again in the final
  five minutes and on wake. If joining in that interval, check again one
  minute before the last second or, for a later join, halfway through
  the remaining time. Coverage of the next second keeps the session
  running, even offline. Any gap ends it. Silence alone changes nothing.
  On return, apply the same boundary to queued detections using their
  original timestamps. A late registry answer cannot restart a session.
  After a successful save show “The event period has ended.” on Record
  saved. With no detection show that message on Now and create no Record.
  Preserve the existing error if saving fails.

  Live ELAPSED keeps the timestamp of the first callback even when an
  earlier detection arrives late. Record saved
  shows the range and elapsed time between the first and last detections,
  including a zero duration for one detection. Show both local dates if
  they differ. Use m:ss below one hour and h:mm:ss from 1:00:00 onward.
  The right edge of the saved chart marks the last detection. Do not infer
  precise times from historical window indices or signature timestamps.

  **[Android counterpart: the same button, question, texts and two screens
  (`StopSensing.kt`, `StopScreens.kt`, `SensingDetailsRoute`). `stopRequest`
  in `shared/` decides whether a Stop asks first; iOS still decides in
  Swift, by the same rule. The question is a Material3 `AlertDialog` over
  the unchanged page; Back and a tap outside mean `Cancel`. "Record saved"
  and "Record not saved" replace the content of the page. Done or "Back to
  Now", the arrow and system Back all finish the screen and return to Now.
  When a result arrives after the person left the page, Now opens the page
  again to show it. Differences from iOS: "Record saved" is one column of at
  most 600dp on every width, because the side-by-side iPad layout (#894) is
  not ported; the Sigil takes the width of the panel where that is less than
  300dp; a session that ends with the event's period closes the page without
  a screen, and the text “The event period has ended.” does not exist; and
  there is no opening.]**

  **[Android counterpart of "Can't join" (`CantJoinScreen.kt`): the same
  heading, "Why", titles and `Enter event code instead` as iOS's
  `SensingCantJoinView`. The heading is the verified name of the nearby
  event, or "Can't join" for a join by code and for an event without one;
  the code is never shown. Back from the code entry returns to this page.
  Differences from iOS: the heading takes the width of the page, because
  iOS's limit of 220 points breaks long words on Android; there are no event
  identity rows and no storage states; and a join refused with
  `PermissionDenied` shows "beid needs Bluetooth" with `Open Settings` and
  no code entry. Now repeats only the message.

  Two more reasons exist only on Android, and neither offers the code entry.
  "Bluetooth is off" has `Open Settings`, which opens the Bluetooth settings;
  it goes away when Bluetooth returns, and Now leaves it to its own block for
  Bluetooth that is off. "This phone can't join events" is for a phone that
  has the permissions and Bluetooth on but cannot send Bluetooth signals; it
  has no button. The code entry shows the messages of these two reasons as
  well. iOS ends such a join without a message.]**

  **Opening (iOS).** From the admitted join until `Keep sensing`, this screen shows the opening
  (`ios/Beid/Views/SensingArrivalView.swift`) instead of the live details. It
  has four stages in one view: "Looking for nearby devices"; "No devices
  nearby yet" after 60 seconds without a Record, with the text that another
  device nearby must have joined this event; "Record created" once the
  session's Record is stored; and "Record saved", which replaces the Stop
  button with `Keep sensing`. The last stage begins 30 seconds after joining and at
  least 8 seconds after the Record was created, whichever is later. Both times
  from joining count from the admitted join. While permissions and the event
  are still being checked, the waiting state of the live details is shown. It never
  begins without a stored Record, so a failed save or an empty room does not
  reach it. The three durations are in `BeidConfig` and are provisional until
  the time from joining to the first detection is measured on devices.
  - The end of the opening changes the display only. Sensing, signing windows
    and submissions go on. The app cannot know whether other devices heard
    this one, so the text says that the Record is saved and asks to keep beid
    open. It MUST NOT say that sensing ended, that the app can be closed, that
    a condition was met, or that devices found each other.
  - The opening shows no seconds, no time left, no device count, no goal and
    no progress. The live details show the count, the elapsed time and the
    windows after `Keep sensing`.
  - `Keep sensing` returns to Now and does not stop sensing. While sensing is active,
    Now shows "RECORD SAVED" and "Still sensing", and offers `Stop sensing`,
    which opens the same confirmation. `Sensing details` then opens the live
    details.
  - The drawing (`ios/Beid/Views/SensingGravityView.swift`) has this device
    in the middle. A device that is heard drifts at the rim as a hollow dot.
    When it has been heard for two seconds, it is pulled in: it travels along
    a spiral with a tail, never straight to the centre, and fills as it goes.
    Everything turns faster near the centre. A pause of more than 15 seconds
    starts the two seconds again.
  - A new ring starts every ten seconds, outside the last one, up to five. It
    is faint until a device is pulled onto it. The open ring is the strongest
    line. When the next one opens, it becomes thinner and stops turning. A
    device that is still heard gets a dot on the new ring and a line to its
    dot on the ring before. No line crosses a ring on which it did not stay.
  - A device that was not heard for two seconds stays at the rim until its
    ring has closed. Then it follows along the same spiral, one device after
    another, and remains a hollow dot on that ring, without a line.
  - A ring MUST NOT be called a window or
    be given a number: signing windows last five minutes, and the Record's
    Sigil keeps one ring for each of those.
  - Waves go out from this device while it senses. They turn green when the
    Record is stored, next to the text that says so, and do not wait for a
    number of devices. At the end a green ring around this device replaces
    them. Under Reduce Motion the green ring is there from the start of the
    stored Record, without waves.
  - Filled and hollow tell only for how long this device heard the other one.
    They do not mean "mutual" and "one-sided": the device cannot know whether
    the other one heard it, and no text may say so.
  - The page is ink with white marks until the end. In the last three seconds
    the motion eases to rest, and the page turns to the light ground with the
    same drawing in black. The drawing holds at most 24 devices.
  - Under Reduce Motion dots appear in place, nothing turns, and the page
    changes with a fade. The drawing is hidden from VoiceOver, which announces
    each stage after the first one once.
  - Below the Sigil, Record detail says how many minutes one of its rings
    covers: 5, or more when a long Record puts several windows on one ring.
  - The three rings in the live details are another picture: their number is
    fixed, and a device sits nearer to the middle when its signal is stronger.
  - With Bluetooth off the live details stay on screen instead.

  Apart from the end of the opening there is no timed or threshold-based
  transition, and there is no countdown anywhere. In the live details, show devices heard and elapsed time without a
  mutual count or an achievement state. Once the session's Record is stored,
  the live Sensing details say "RECORD SAVED". The message on Now depends
  on whether the opening has ended (see "Now guidance exception"). Neither
  message changes with the count or shows a goal, threshold or progress. Radar nodes show devices heard in
  the last 300 seconds, refreshed once per second, with the caption
  "HEARD IN THE LAST 5 MINUTES" below the radar and the same time scope in
  its VoiceOver summary. Nodes sit on the three rings by signal
  band (strong inner, medium middle, weak or unmeasured outer); this is
  display only and the -40/-100 dBm anchors are provisional. A node dims at 30 seconds of silence using
  `DS.Opacity.radarSilentNode` (0.45), and disappears at 300 seconds.
  Both durations in `BeidConfig` are provisional until measured with locked
  iOS and Android peers. Each device's last detection or signal update
  restarts its rolling timer; observation-window boundaries never expire
  nodes. Expiry changes only this
  live display; DEVICES HEARD remains the session total, and earlier window
  observations and signed records remain intact. The window bars show the
  last six wall-clock windows (`ClockPreflightController.barnardEngineEninSeconds`,
  300 s), oldest on the left, with windows that had no detection kept as
  thin 4 pt slots instead of being skipped. The first device heard
  in a window raises its bar to 16 pt. Each additional device adds 2 pt
  up to 40 pt. Past windows with detections use `on-ink/sub`, and empty
  past windows use `on-ink/line`. Only the rightmost window is white.
  It represents the current window and stays white even at 4 pt, with
  "NOW" below it. Update Figma frame 05 to match these iOS heights and
  colors in the next design pass. When a seventh window begins, every slot shifts one
  place left and the oldest drops off. The left label is the start time of
  the oldest visible window. The saved chart ends at the last observed
  window. Its label shows the last detection time or "END" if unknown.

  The rules above for the radar and the live window bars hold for both apps.
  Shared code chooses a node's ring (`radarRing`) and the counts, heights and
  tones of the bars (`sessionWindowBars`). Android's live panel
  (`ScanFlowScreens.kt`) leaves out what it has no data or no use for: the
  venue, which its session does not carry; the identity check row, because it
  has no such state to retry; the large iPad panel (#1199); the opening, which
  is iOS only; and the first-time wording of the "How sensing works" link. On
  Android a number of the panel stays on one line at every width: a wide one
  takes room from the other, and they stack when both do not fit. The lines
  about a stored Record appear there without the fade that iOS uses.

  Frame 06 is the only completion screen. Its Done button returns to Now.
  The 1.1 screen specification's frame 07, a sealed screen with WHAT WAS
  SENT and View collection, is not shipped: the sealed screen has neither
  control (`ios/Beid/Views/RecordingView.swift:158-193`) and Now carries
  `View record` and `WHAT WE SEND` instead (maintainer decision 2026-12-11,
  §17 C). Record ID, signature evidence, event, date, device summary and What
  we send are available in Record detail. After an explicit stop Now shows
  one of two completion states, chosen in
  `ios/Beid/Views/CollectionHomeView.swift:159-163`. When the stop saved
  and signed a Record, Now shows the green saved-Record card
  (`savedSummary`, `:632-673`): the heading "You're done.", a card reading
  "RECORD SAVED" with the event name and "Sensing stopped", "You can close
  the app.", `View record`, `Look for events` and a `WHAT WE SEND` link. In
  every other case (no Record, or a stored Record that was not signed) Now
  stays quiet (`stoppedWithoutRecordSummary`, `:590-622`): the headline
  "Sensing stopped", then "Your Record is saved in Records on this device.
  You can close the app." with a `VIEW RECORD` link, or "No Record was
  created for this session.", then a `WHAT WE SEND` link and the `Look for
  events` button. Nearby-event discovery is gated
  off, across foreground and tab changes, until the person taps `Look for
  events` or joins an event. The one-line Record explanation ("A Record
  lets you revisit what this device observed during a sensing session at an
  event.") appears on the Record saved screen and the empty Records state.
  **[Android retains its native event-join surface for this release; the
  corresponding navigation and stop-confirmation changes are deferred to
  its next application flow.]**
- **Detail (09)**: Records opens the selected record in the detail column
  of `NavigationSplitView`. On iPhone this column replaces the list.
  **[Android counterpart: `Screen.RecordDetail` is a parameterized
  Compose-Navigation route (`"records/{recordId}"`), pushed from
  `RecordsScreen` row taps (verified `AppNavHost.kt`/`RecordsScreen.kt`) —
  the same push-navigation *intent*, different navigation API. Also see
  §10's "Detail meta row" entry: Android's `RecordDetailScreen` is one
  screen collapsing iOS's `ItemDetailView`/`TransparencyView`/
  `ParticipationSummaryView` three-screen push chain (per beid#335's
  2026-09-03 addendum, which treats this collapse as content the app
  already gets right, with only the screen *count* differing) — and it
  deliberately never shows "Verified" (§10).]**
- **Session and report detail (11, 12)**: a report linked to an observed
  window opens the session's observation detail (`ObservationDetailView`)
  at that window. `ReportDetailView` remains as the report-only fallback
  when no observed window can be matched
  (`ios/Beid/Views/EventReportRow.swift:158-174`). The 1.1 screen
  specification folds Report Detail into the session detail; keeping the
  fallback is the intended behavior (maintainer decision 2026-12-11,
  §17 C).
- **Account (10)**: a full-height `.sheet` containing one `NavigationStack`.
  The root uses the system navigation bar with the inline title **Account**
  and a leading system **Close** button. Dismissal saves no form. Pushed destinations use that same stack and the native Back
  button. The `.large` detent belongs to the stack and stays fixed across
  pushes and pops (beid#851 / #873, `ios/Beid/Views/AccountSheetView.swift`).
  The 1.1 screen specification draws the Account sheet at the medium
  detent; the shipped `.large` detent is the intended behavior (maintainer
  decision 2026-12-11, §17 C).
  Native `List` / `Section` / `NavigationLink` rows replace the drawn arrows,
  row dividers and overlay Done (maintainer decision 2026-11-24, beid#839).
  Navigation chrome follows Apple's [toolbar guidance](https://developer.apple.com/design/human-interface-guidelines/toolbars):
  the system draws the navigation title, leading Close and Back controls.
  The system list supplies row spacing, separators and typography; this
  supersedes the Account-specific ink rows and custom menu typography in
  the older Flat 2b specification. The version remains a bottom inset.
  The grouped background extends under the navigation bar and version inset.
  Show Bluetooth, About sensing, Privacy Policy, the sharing choices and
  Share support information. Keep Organizer tools alone in the last section.
  Enter an event code on Now when discovery offers the fallback. Under
  Records, choose By event and open an event with a saved code to rejoin.
  Neither route needs a duplicate Account row (beid#1102).

  In both apps, **Send observations?** follows a participant's Join action
  before sensing starts unless this installation already has permission. Both
  **Not now** and dismissal continue the join and leave observations local.
  Keep the send-time prompt for pending data. Name the recipient, the scope
  across events, what becomes public and when, and the limits on deletion.
  Place Learn more and Privacy Policy in the first view. Pin the actions at
  standard sizes. At accessibility sizes keep them in the scrolling content.
  Keep Send observations as one Account switch. Turning it off stops new
  sends and receipt checks. A transfer already in flight may arrive. Ask
  again before enabling it.

  Only Android can hold observations that an earlier version saved under the
  promise to keep them on the device. **Allow sending** does not include them,
  and the notice says so when there are any. On a small screen this sentence
  can push the two links below the first view (beid#1241). While sending is
  on, the Account row **Send earlier observations** opens a separate question.
  **Keep on this device** and dismissal change nothing. Only Android shows a
  dialog when it cannot store that sending was turned off: sending may be on
  again after a restart. **Try again** repeats the change, and **Close**
  leaves it.

  On iOS, **Allow sending** never opts anyone into diagnostics.
  The separate Share diagnostics row shows its state and opens the same
  disclosure and switch from the join prompt and Account. Hide new opt-ins
  until the receiver is available. Preserve the ability to turn sharing off.
  Every screen under Account has exactly one title, drawn by the system
  navigation bar in the system font. Use inline titles by default and large
  titles for long-form reading pages such as **About sensing** and
  **What we send**. Do not repeat the title in the body except for the
  paired section labels WHAT WE SEND and WHAT WE DON’T SEND. Reserve the
  display style for state headlines and full-page onboarding. Section
  labels keep their usual styles.
  The root sheet uses the inline **Account** title and system Close. Pushed
  screens use a system title and native Back. Task sheets use a short inline
  title and system Cancel or Close. **Enter event code**, **Organizer tools**
  and **Venue broadcast** share the same inset between the inline bar and
  their content.
  The current v1.1 Account sheet has no wallet rows, even with the legacy
  connected fixture; the older description of direct wallet disconnect was
  stale. If wallet disconnect returns, it MUST use `role: .destructive` and
  confirm via `.confirmationDialog`.
  This is an iOS presentation change; Android navigation is intentionally
  unchanged. **[Android's shape differs, not just its chrome:
  `AccountScreen` is a plain nav-graph destination (`Scaffold` + `Column`
  of `BeidSecondaryButton` rows, verified `AccountScreen.kt`), not a
  `.sheet`/`List`. No wallet connect/disconnect exists (out of scope,
  #124). The earlier Android review recorded its destructive "Leave Event"
  action (`AccountScreen`'s `onClick = viewModel::leaveEvent`) as firing
  directly with no confirmation dialog. That historical finding is not
  re-verified by this iOS presentation change; Android navigation and
  confirmation behavior are intentionally unchanged.]**
- Loading: indeterminate work shows calm progress. `RecordingView` shows
  devices heard and elapsed time without a spinner. Never use a blocking
  spinner without copy or invent a denominator. **[Android counterpart: no
  activity-indicator/spinner exists on Android today; the closest current
  analogue is `BeidMetricRow`'s cumulative peers-verified count in
  `RecordsScreen`'s rows and DEVICES HEARD in the live panel — a real count,
  never an invented denominator, consistent with the rule.]**
- Errors: recovery screens state what happened, why, and one action —
  the `SignalLostView` formula. **[Android counterpart: `EventJoinScreen`'s
  field-error row ("⚠" + `error.message()`, verified) states what
  happened. When the signal is lost, the text below the live panel and
  "Try again" follow the formula.]**

**Planned surfaces (Figma MTG comments, 2026-07 — not yet designed).**
Organizer-side comments on the Minimal v4 board name surfaces that do not
exist in this codebase yet: an organizer mode (主催者モード), organizer-set
verification thresholds, a manual event-code check-in as a rescue path when
sensing fails, and richer pre-check-in status transitions before the scan
flow. `EventCodeEntryView` opens as a sheet from Now and is pushed from the
Sensing screen before a join and from "Enter event code instead" after a
refused join. It does not
recover sensing that fails after the join. Agents MUST NOT
improvise these surfaces. Design them against this contract. The event-code
rescue path uses the Recovery register in §3.

**Suggested event on the code entry screen (iOS, beid#1258).** While a
published public event is running, `EventCodeEntryView` shows one short
explanation and one secondary button below the field and its note or error.
The explanation says that two or more devices are needed and that the button
is tapped on each one. The explanation and the button stand below the field
so that the field does not move when they appear while someone types, and
`Join event` stays the only primary button. The button enters the code and
takes the same steps as `Join event`. Nothing joins before the tap. If
the event has ended at the tap, the explanation and the button go away.
Without a running event, a network or a readable list, the screen shows
nothing: no placeholder, progress or error. The screen reads the list once
each time it opens from Now or from the Sensing screen, and never during
onboarding. `SuggestedEvents` in `shared/` decides which event is suggested.
On these two routes the keyboard waits up to one second for the list. It
opens by itself if no event is running or if the wait ends first, and stays
closed if a running event arrives in time, because it would cover the button
on a small iPhone. A tap on the field opens it at once. An event that
arrives later does not close it.
Android does not show this yet.

> **Platform scope — #23, verified facts only (see the decision doc for
> the full treatment):** Android already has its own manual event-code
> screen, `ManualEventCodeScreen`/`ManualEventCodeRoute`
> (`ui/screens/EventJoinScreen.kt`), reached only from `AccountScreen`'s
> "Enter event code" button (`account_manual_event_code_button`,
> `Screen.ManualEventCode` route) — **not** from onboarding, and **not**
> from the scan-flow/recovery path this paragraph reserves. It is
> currently the closest Android analogue to iOS's `EventCodeEntryView`
> role (a manual-entry fallback reached outside the main sensing flow),
> and it sits at a similar naming/role distance from this paragraph's
> reserved rescue-path surface that `EventCodeEntryView` itself does on
> iOS — which is exactly what #23 warns must not be assumed reusable
> without checking fit. This document does not conclude what the eventual
> Android rescue-path screen should reuse or avoid, or which platform's
> shape any future convergence follows; see
> `docs/decisions/issue-339-design-md-android-scope.md`.

**Screen-specification items not in 1.1.** The 1.1 screen specification
draws the items below and the 1.1 app does not build them (maintainer
decision 2026-12-11, §17 C). Agents MUST NOT add them without a new
decision. Each line names its tracking issue, or says none.

- The DO THIS NOW label and the FROM THE ORGANIZER tile on Now. The
  instruction tile has no label
  (`ios/Beid/Views/CollectionHomeView.swift:759`) and the event name and
  registration dates sit on the candidate card (`registrationPeriod`, `:767`).
  The organizer tile is out of scope by maintainer decision. Tracking issue:
  none.
- Record detail (09), fourth rung "captured" versus "receipt": the ladder
  ends at THIRD-PARTY RESULT with no captured state
  (`ios/Beid/Views/ItemDetailView.swift:328-331`). Tracking issue: none.
- Event detail (08d), the empty message about verified reports: Event detail
  has only its "RECORDS · 0" / "No records are stored for this event."
  branch (`ios/Beid/Views/EventDetailView.swift:201-202`). Tracking issue:
  none.
- Participant entry by QR, link or paste (13): the code sheet takes typed
  text and paste (`ios/Beid/Views/EventCodeEntryView.swift:287`, `:265`);
  QR scanning exists only under Organizer tools. Tracking issue:
  dispatch#42 (milestone v2.0).
- Venue key screen (14c): the venue device holds a signed pack and no key
  (`ios/Beid/Views/OrganizerToolsView.swift:194-201`). Tracking issue:
  none open; beid#702 (closed) made the screen show the pack.
- The review entry and the "review data" marker: a Release build has no
  such entry because demo mode is hard-wired off
  (`ios/Beid/Sensing/SensingCoordinator.swift:1439-1442`). Tracking issue:
  dispatch#61.
- The wallet set (the explainer, Account states 10b, 10d and 10e, multiple
  wallets, the binding sheet during recording, the "Bound to wallet" label):
  out until 2.0 by maintainer decision; Account has no wallet rows
  (`ios/Beid/Views/AccountSheetView.swift:7`). Android keeps its wallet
  connector code, but it cannot open the MetaMask app until the MetaMask SDK's
  manifest entries return, planned for 2.0. Tracking issues: beid#63,
  beid#197 and dispatch#34 (all milestone v2.0).
- The unmet screen (N4) and the keep-open screens (05f, 04-3b): the app
  stays on the Now sensing panel until Stop. Only the opening ends on its own
  (§11, Sensing detail). Tracking issue: none.
- The rescue screen (05g): not built. Tracking issue: beid#23, which
  records the constraints a future rescue-path screen must follow.
- Tap-a-dot on the radar and the window bars (09b): neither has a tap
  action (`ios/Beid/Views/SensingRadarView.swift`,
  `SensingWindowBars` in `ios/Beid/Views/SensingView.swift`). Tracking issue: none.
- Contributor and named records: the app shows one "Record". Tracking
  issues: beid#82 and dispatch#28.
- Live Activity during sensing: the app uses no ActivityKit. Tracking
  issue: beid#62.
- The organizer live view, a Web surface in the specification: not an app
  screen. Tracking issue: none.

### Regular-width screen plan (iOS, #894)

The table is the target for subsequent slices, subject to §7's continuity
rules. Compact windows retain the current flows through the same state
owners. Caps bound readable content; they do not force a pane count.

| Screen / surface | Regular-width plan | Compact / fit and continuity requirements |
| --- | --- | --- |
| Tabs and shell | Two system tabs; retain platform bar placement | Legacy `tabItem` shell; no extra sidebar |
| Now, every state | One group of at most 600 pt in the middle of the screen, with text left-aligned inside it and a larger heading; nearby cards use computed columns; joined card may arrange its contents side by side | The leading column stays in compact width and at accessibility sizes. A group taller than the visible area starts at the top and scrolls. Account for gutters; preserve card order and live session |
| Sensing / recording | Radar and caption beside live facts when both panes fit inside the ink panel after insets and gutter. On iOS 27.1+, use a horizontal `ArrangementView` with the panel header fixed only when the window height fits the measured header, the panes and a supporting viewport that shows guidance and one whole control; otherwise, and on earlier versions, place the panes with `AnyLayout` in the shared scroll view. Stop stays outside the arrangement and scrolling content. The panel has two sizes, chosen from the width and height above Stop (see "Size of the Sensing panel" below). | Compact widths, insufficient pane width and accessibility text stack the content in one scroll view. The compact outer display keeps both panes' content in the stack. |
| Stop confirmation | System alert on the same live session | Remains open across resize; Cancel continues that session; explicit Stop finalizes once |
| Sealed Record / Record saved / collected | Sigil and facts side by side when they fit; essential CTA remains accessible independently of the secondary pane | Tall/narrow layouts use the readable 600-point column |
| Records, All records / By event | One balanced `NavigationSplitView`; same grid/list in its primary pane, selected content in detail | Computed columns, one at AX sizes; explicit compact navigation; grouping stays with its content |
| Records empty | Existing empty block centered in the detail pane, with no other message. The primary pane keeps the title, grouping menu and Account | The empty block moves to the list, which is then the only pane; no selection prompt at any width |
| Records, nothing opened by the person | The newest Record, or its event in By event, is open in detail and marked in the list. After the person closes it, the shared selection prompt until they come back to the tab | The list; widening opens the newest Record unless the person opened or closed one on this visit. A Record the person opened is preserved |
| Record / Event detail | Selected detail in a detail-owned `NavigationStack`, leading-aligned within 600 pt | Preserve Record/Event identity; clear nested path only when selection changes |
| Session / observation / report detail | Push within the selected detail's stack, readable 600-point content | Preserve nested path across collapse and expansion |
| Welcome, Bluetooth permission/off/denied | Permission and off center content and CTA in a 440-point column. Welcome and denied use a 600-point column. Welcome and denied stand text and CTA together as one centered group when both fit without scrolling, and otherwise pin the CTA at the bottom edge with the text scrolling above it (#1161) | Compact body scrolls above pinned CTA; verify short windows and AX text |
| Signal lost, Can't join | Readable state content with accessible recovery action | Keep recovery semantics; the existing 220-point heading cap belongs to **Can't join**, not live Sensing; changing it is a separate visible-layout slice |
| Clock notice | Keep the system alert and its pending-join owner | Preserve the alert and recovery action across resizing |
| Account, Organizer tools, About sensing, Share diagnostics | Form-sized sheet, same navigation stack, readable rows within 600 pt | Keep modal and nested route; preserve ink treatment and standard dismissal |
| Privacy policy | Keep the existing external link and system browser presentation | The link is not a native sheet destination; retain the return path to Account |
| Event-code entry | From Now, a form-sized sheet; from Sensing, a pushed page; both with field and CTA in one keyboard-safe column | Keep entry and validation state; standard cancel action |
| Venue broadcast, setting up (#1043) | One readable column inside the form sheet, including on iPad. Keep the verified event, current broadcast permit end, remaining time and reported Bluetooth state before Scan/Paste and technical details. | Keep the same order on iPhone and after rotation or text resizing. The primary action stays outside the scroll view when a pack is checked or a broadcast is requested. |
| Venue broadcast, started (#1162) | The whole screen shows the event name, the remaining time or the problem, the reported Bluetooth state and Stop broadcasting; see below | The sheet of the row above. Resizing changes between the two and neither starts nor ends the broadcast |
| Venue link scanner | Page-sized sheet where supported (not when stacked on the Account form; see below); aspect-fit preview with reserved-region-aware reticle where supported | Keep scanner lifecycle and dismissal across resize; hardware camera checks remain separate |

Records computes columns from the grid width and the minimum widths in
§17 A, with 24-point `DS.Space.l` gutters and one column at accessibility
sizes (§7). Records caps content at 680 points. The usual state column and
Now's centered group cap content at 600 points; the next paragraph has the
other widths of Now. Can't join keeps its 220-point heading cap.

**Now in a wide window (#1159).** In the regular horizontal size class, except
at accessibility text sizes, everything on Now is one group in all of its
states: listening, not found yet, events found, joining and sensing, and
finished. The group is at most `DS.Layout.stateContentMaxWidth` (600) wide,
inside 20-point margins, and centered from left to right. It is also centered
from top to bottom in the area between the bars while it fits there; a taller
group starts at the top and scrolls. Notices above the heading belong to the
group. Text stays left-aligned inside it, and panels and buttons span its
width, so elapsed time and status lines that change their width move nothing.
The state heading uses `display60` instead of `display46` at every text size, so
a larger text size never makes it smaller. Compact width and
accessibility text sizes keep the leading column: 16-point margins and no cap in
compact width, 20-point margins and a 960-point cap (600 after Stop) at
accessibility sizes in regular width. Both arrangements are values of one
layout, so a resize keeps the views, the session and any open sheet.

**Now and Record saved (#894, #1154).** Now places all nearby cards in one
grid of equal columns computed from the width offered to the
list, in a non-lazy layout so every card stays in the accessibility tree: `max(1, floor((U + G) / (M + G)))` with
`DS.Layout.nearbyCardMinimumWidth` (260) and the 24-point gutter, one column
at accessibility sizes. The first card takes the first cell and the others
follow in their original order, filling a row before the next one starts. In
one column the ALSO NEARBY heading stands between the first card and the
others; with two or more columns it is omitted, because all cards are equal
choices under "Choose your event to join." The centered group holds two columns.
There a last row with fewer cards than columns is centered and its cards keep
the column width, and a single card spans the group, like the cards of the other
states. After Stop, Now's completion content (saved Record or Sensing stopped)
fills the centered group. Record saved places the 300-point Sigil beside the
facts (window bars, metrics and the completion note) when it has regular
width and its ink panel, capped at 960 points, holds the Sigil, the gutter and
a 260-point facts column scaled with Dynamic Type. Otherwise it keeps the
stacked 600-point column. One `AnyLayout` switches the arrangement so both
views keep their identity, and Done stays in the navigation bar outside
either pane. The live joined panel on Now is unchanged.

**Size of the Sensing panel (#1160).** An iPad often stands on a table during an
event, further from the eyes than a phone. The live panel therefore has two
sizes, chosen by `SensingPanelSize.resolve` from the size class and the space
above Stop, never from the device or the orientation:

| Size | When | Panel width | Radar field | Numbers |
| --- | --- | --- | --- | --- |
| Large | Regular width, at least 744 points wide and at least 700 points high | 696 | 312 | 52 |
| Standard | Every other window | up to 552 in regular width; window width less 48 in compact | up to 240 | 40 |

The width is the large panel with its two 24-point page margins. The height
holds, at the default text size, a heading on two lines with a venue, the large
panes, and guidance with one whole control below the panel. Both thresholds are
fixed values, so the size cannot depend on content that the size changes. Panel,
radar and numbers change together in one step and by at least 25 percent; the
radar drawing scales with its field and keeps its meaning. A full-screen
13-inch iPad gets the large panel in both orientations and iPad mini only in
portrait; in landscape iPad mini has too little height. In every regular-width
window all text in the panel is at least 11 points at the default text size:
captions and metric labels use Label/Mono 11, the times below the window bars
Label/Mono 11 time. In compact width the state and radar caption use
Label/Mono 11, metric labels use 10 and times use 10 tight. Text scales
with Dynamic Type in both sizes. At accessibility sizes the panes stack
and scroll above Stop. A number wider than half of the large facts pane, such as
an elapsed time of 100 minutes, keeps its size and takes the space from the
other number. The guidance and
controls below the panel keep the readable width of the Stop button. The live
panel on Now and the panel of Record saved are unchanged.

**Open row and By event rows in Records (#1153).** While the list and the
detail stand side by side, the row whose Record or event is open has a mark in
both groupings: a `DS.Color.surfaceTile` fill with a 1-point `ink` outline and
`DS.Radius.card` corners, drawn 8 points past the row's leading and trailing
edges so that opening a row moves nothing. The outline keeps the mark visible in
grayscale; the fill alone does not. The selected accessibility trait follows
the mark. Changing the grouping keeps it on the same event, and closing the
detail removes it. A compact window shows no mark, because the detail covers
the list. By event rows have 16 points above and below their content, show the
whole event name on as many lines as it needs, and end in an arrow that
VoiceOver does not read. The text sits beside the Sigil while at least
`DS.Layout.eventRowTextMinimumWidth` (96, scaled with the event name) is left
for it, and moves below the Sigil otherwise; the arrow stays at the trailing
edge in both arrangements.

**The newest Record opens beside the list (#1158).** While the list and the
detail stand side by side, the app opens the first Record in the list, or its
event in By event, until the person opens or closes one. A newly saved Record
takes the place of one the app opened, never of one the person opened. Going on
to a page inside the open Record, or choosing Rejoin in the open event, counts
as opening it. A Record the person opened stays through resizing, a grouping
change and a visit to Now, unless they had gone back from it to a list that
fills the window before they left the tab. After the close button the prompt
stays, also through resizing, until the person comes back to the tab. Narrowing
shows the list unless the person had opened the Record. The automatic opening
pushes nothing and MUST NOT move VoiceOver focus. Compact width, including
iPhone, is unchanged, and so is Android, whose Records have no side-by-side
layout.

**Venue broadcast on the whole screen (#1162).** Staff read an unattended iPad
from a few meters away. A failed start stays in the sheet. Once a broadcast
starts, a regular-width window shows a `fullScreenCover` until Stop, even
during interruptions. The Account sheet and its view model stay below it.
The session lasts as long as one of the two is shown. The views may change
in any order. Once the session requests the full screen, it ends when
both views have been absent for two seconds or the route opens again.
Before that, leaving the sheet ends it at once. The view that presents
Account passes on the window width because a form
sheet reports a compact width to its content. The event name uses `Display/60`,
the remaining time `Display/52`, and the Bluetooth state `Display/Address 34`,
all at least twice their size in the sheet and leading-aligned within 960
points. The name wraps and is never cut off; the content is centered vertically
and scrolls only when it does not fit. A problem has the text of the sheet: its
title takes the place and the style of the remaining time, and its explanation
the style of the Bluetooth state. Not saved and Pack refresh failed do not
interrupt the broadcast, so they stand in that style below the remaining time
and the Bluetooth state. Stop broadcasting stays below the scrolling content,
asks for no confirmation as in the sheet, and is the only control that ends the
broadcast. Check again appears where the sheet shows it for an interrupted
broadcast. After a problem that ended the broadcast, loading a pack needs Stop
first. A swipe or a tap elsewhere closes nothing. VoiceOver meets the event
name first and does not announce the remaining time by itself. Technical
details, Scan, Paste and Check for pack update stay in the sheet.

**Venue broadcast on Android.** The screen has the order, the words and the dot
colors of the iOS sheet: a loaded pack and what happened to it come before Scan
and Paste, and one main action stays below the scrolling content. From a font
scale of 1.65, where the accessibility text sizes of iOS begin, labels stand
above their values. It differs from iOS where the platform or the behavior of
the Android app requires it:

- Scan QR code is always a row and never the filled main action, because Android
  has no scanner yet (#603). When a new link is the next step, the paste field is
  open and there is no main action. Texts that ask for a new link name only
  Paste, and a tap on Scan says that this build cannot scan.
- The title is a `title17` heading that scrolls with the content, because the
  screen has no top bar.
- "No pack yet." and "Saved pack unreadable" have no dashed frame, because
  `BeidEmptyState` is for iOS only (§10).
- Every Start checks the pack again and then asks for the Bluetooth permission.
  Meanwhile the screen says "Starting broadcast" and offers Stop broadcasting,
  and no other link can be used, because it would silently end the Start. A
  refused permission has its own message, because the person can change it.
- Before the saved pack has been read from storage, the screen says that it is
  looking for one. The file is read off the main thread, so for a moment it is
  unknown whether there is a pack.
- A failed download has one message for all causes, because the download reports
  none.
- Source names only the host that the pack file came from. The link itself can
  come from anywhere.
- A problem whose title is also the state label is said once.
- There is no full-screen view for wide windows.

*Pending pack.* A new pack that is loaded during a broadcast does not replace the
one on the air. The screen names its event with "New pack checked. It is not
broadcasting yet." and offers Use new pack above Stop broadcasting, because only
the person may decide which event the device announces. Stop leaves the new pack
loaded. If the broadcast ends for good while the new pack waits, Use new pack
stands without Stop, because nothing is left to stop. A new link that brings no
pack says "New pack not loaded" at the link field. It must not use a title such as
"Lease ended", which would read like a problem of the running broadcast.

*No Check for pack update (#817).* A link pins the digest of its pack, so the same
link never brings another pack. A newer pack needs a new link.

*Start.* "Ready to broadcast" is only for a pack that passed its last check, has
not been on the air since and whose permit still runs. After Stop or a failed
radio the screen says "Not broadcasting" or "Radio stopped" and offers Start, not
a check as on iOS: the pack stays loaded, and Start checks it anyway. A pack that
came from storage is started from there without a download, because its link could
not bring another one and the server of the pack may be out of reach. After a
refused Start the screen offers to check the saved pack instead. It reads Check
again if the last check of that pack did not finish or its event has not started
yet, because then time alone can change the answer.

*Interruption.* The broadcast stops when the permit ends and when the screen is
hidden, because Android can hold the app back in the background and with it the
timer that ends the broadcast. The app then checks the pack again and continues by
itself. The screen says why the last check did not pass and when the next one
runs. It blames the event record only if that could not be reached: Android also
repeats a check that failed for another reason. The reason stays in place during
a repeated check, so TalkBack does not announce it every 30 seconds. The remaining
time is not announced either.

*What is saved (#1245).* A pack that passed its check replaces the saved one, also
before its event starts. A refused pack never does, so that one bad link cannot
cost the person a good pack. A pack whose check did not finish is saved only if
there is no other. During a broadcast, also an interrupted one, only a pack that
becomes the pending one is saved. It then replaces the saved copy of the pack on
the air, which stays in memory until the broadcast ends.

*Radio.* A start can still fail after Barnard has accepted it. Android then keeps
the callback of that start and refuses every later one that uses it, and Barnard
leaves its GATT server open (levarac/barnard#255). The app gives the radio a new
engine after such a failure, so that Start works again without leaving the
screen.

**Sheets and state screens (#894).** Account, the event-code sheet
from Now and Welcome's About sensing sheet use
`presentationSizing(.form)`. Compact
windows keep full-width sheets, and each sheet keeps its presentation owner,
navigation stack, typed code and error across rotation and resizing. The
Venue broadcast scanner stays a sheet presented from Organizer tools inside
Account. On iPadOS 27.0 a sheet stacked on that form keeps the form size even
when page sizing is requested (measured on a 13-inch iPad in portrait: 580
points, against 928 for a page-sized sheet presented from the app root), so
the scanner uses the form size until its presentation owner changes.
Bluetooth denied scrolls its text above the Open Settings action inside the
same 600-point column, as Welcome does, so the action stays in the window at
accessibility sizes and in short windows. In a regular-width window where the
text and the action fit without scrolling, both screens stand them together
as one group centered from top to bottom, `DS.Space.l` apart (#1161);
compact windows keep the action at the bottom edge. Its hero heading allows
up to three lines and then scales down (to half size at most, with
tightening) instead of breaking inside a word, so "Bluetooth" stays whole at
the largest text size; no other screen uses that heading. Bluetooth permission
and off are unchanged: compact widths pin the action below scrolling text, and
regular widths keep it with the instructions (§10, #864), where a short window
scrolls it with them.

## 12. Iconography and Illustration

> **Platform scope:** iOS-specific mechanism — Android counterpart named
> as a **parity principle**, not a snapshot of today's dependency graph
> (beid#338 is actively landing Android icon/asset work in a parallel
> change as this document is written, so a "Android currently has no
> icons" claim would go stale immediately). The principle: both platforms
> lean on the *platform's own always-available bundled symbol set* for
> the system-actions/toolbar/small-inline (≤32pt) tier this table's left
> column names, and both reserve custom brand artwork for the right
> column's proof/ceremony/empty-state moments. Android's counterpart to
> "SF Symbols" in that always-available sense is Android's own bundled
> vector icon set (`androidx.compose.material.icons` / Material Symbols),
> used for the same left-column tier — not a claim about which specific
> icons are wired into any given screen today. As of this writing, no
> `material-icons` artifact is on `:app`'s Gradle classpath and no custom
> drawable/illustration assets exist under `android/app/src/main/res` —
> current facts, not a permanent state; do not restate them without
> re-checking.
>
> **Flat 2b (2026-09-22):** the no-icons rule below binds iOS now. The
> parity principle above describes the superseded policy; Android is not
> in violation until an Android follow-up is scheduled (none exists as of
> 2026-09-22).

**Flat 2b: text controls in content and OS-standard navigation bars,
toolbars and Now / Records tabs (the 1.1 screen specification).**

- MUST: Use text and existing Sigil artwork for app content. Exceptions
  include the Bluetooth illustrations below, the optional decorative symbol
  in `BeidEmptyState` (§10) and the Now symbols (§17).
  In-content text controls use uppercase DM Mono (§6): `COPY`, `PASTE`,
  `OPEN →`, `ENTER EVENT CODE`. Native Bluetooth actions follow §10.
- On iOS, the following rows use sentence case. What we send in About
  sensing and Venue broadcast use `title17`. Scan QR code is
  the primary button when it is the next step, and otherwise a `title15` row,
  like Use this link and Check for pack update.
  Each row has a separate arrow. Sensing details uses `title16` with a
  decorative `chevron.forward`.
- **Record event-name disclosure.** The native SwiftUI `DisclosureGroup`
  keeps its system chevron and sentence-case `Event name` title as an
  exception to the uppercase DM Mono control rule.
- **Bluetooth illustrations (#864).** The permission and off screens may
  pair two device symbols with a signal or blocked-state symbol to show
  the role of Bluetooth. The illustration is noninteractive and hidden
  from accessibility because the adjacent text conveys the same
  information. The symbols stay within the 32 pt decorative cap (§12).
- **Records grouping (#888, #853).** A native navigation-bar `Menu` uses
  `rectangle.grid.1x2` and the accessible title `Record view options`.
  Its inline `Picker` offers `All records` and `By event`, with the OS
  checking the current choice. Test the toolbar's 44×44pt touch region
  with corner taps; its accessibility frame is not a hit-area
  measurement. Menu-row sizing belongs to the OS. Changing grouping
  keeps the same Records screen.
  The scroll-view identifiers stay `records.grid` and `records.events`;
  the button is `records.grouping`. The options declare
  `records.grouping.all` and `records.grouping.event`, but iOS 27's native
  menu does not expose those option identifiers. UI tests use the visible
  English option labels and verify selection and the resulting scroll view.
  This replaces the
  segmented control by maintainer decision (2026-11-24); the system owns
  menu presentation and selection styling on iPhone and iPad.
- MUST: The Now / Records tab bar uses `TabView` with system symbols and
  titles. Its labels use the system font and its appearance belongs to the OS.
  On iPadOS 27.0 (iPad Pro 13-inch M5 simulator), the wide top-tab titles stay near default size at Accessibility XXXL and long press shows no Large Content Viewer. The iPad audit exempts only a matching anonymous Dynamic Type pair for exactly the Now and Records tabs, with zero element-less findings required in the paired content-only audit.
- MUST: Navigation-bar and toolbar items are OS-standard items, not
  app-drawn controls. Back is the `NavigationStack` back button; close and
  done are the system `.close` and `.done` items (`Button(role: .close)` /
  `Button(role: .confirm)`, which are iOS 26+, or the `UIBarButtonItem`
  system items). The deployment target is iOS 26, so these items need no
  `#available` branch and no restyled fallback. #732 chooses the exact
  form. A
  screen-specific action carries **both an SF Symbol and a title** —
  Rejoin `arrow.clockwise`, Copy `doc.on.doc`, Account
  `person.crop.circle` — because the OS uses the title for overflow,
  expanded display and VoiceOver. The OS renders them; on iOS 26 that is
  the Liquid Glass symbol circle.
- FORBIDDEN: Custom-drawn navigation controls (a text row in place of the
  bar, a hand-built circle) and suppressing the glass the OS draws behind
  bar items (`sharedBackgroundVisibility(.hidden)`,
  `UIBarButtonItem.hidesSharedBackground`). The 2026-09-25 decision that
  suppressed it is withdrawn (§8).
- The OS status bar is also standard chrome. System alerts and
  confirmation dialogs, keyboards, permission dialogs and sheets use
  their system-drawn appearance.
- MUST: Every text control meets §2 rule 5's 44×44pt hit region; an 11pt
  label needs its hit region widened.
- MUST: A text control whose visible text reads badly aloud (e.g. "←")
  carries a VoiceOver label. This applies §13's existing VoiceOver MUST;
  it is not a new rule.
- Status dots are shapes paired with text (§5, §2 rule 9), not icons.
- The Welcome hero is a line-drawn Sigil from sample data (#633, #643).
  Empty states use the dashed `Block/Empty`
  (§8). A proof's artwork is its Sigil (§5).
- **SHARE is not part of this contract** (owner decision 2026-09-22,
  settled item C in D-627). The 2026-07-28 rejection (§C, Item Detail
  reskin row: "no share action exists in the app") stands; no share
  feature exists. #631 and #638 remove SHARE from 09 Record Detail's nav
  row.
- Back is the standard `NavigationStack` back button (owner decision
  2026-09-25; this closed D-627 open item 5, `← PARENT` text was not
  adopted).
- The two accessibility MUSTs quoted below ("Decorative images use
  `.accessibilityHidden(true)`" and "Symbols paired with text scale with
  Dynamic Type") apply to the navigation-bar and tab-bar symbols and to any image or
  glyph that remains.

> **Superseded 2026-10-15 (owner decision, beid#730, A2).** Figma "Flat 2b
> v2 — Glass nav · Auto-sensing" (node `333:73`) hands the navigation bar
> and toolbar back to the OS. The 2026-09-22 rule above it is replaced for
> those items only; content keeps no icons. Previously (verbatim):
>
> **Flat 2b: no icons (owner decision 2026-09-22, beid#627,
> [D-627](docs/decisions/issue-627-flat-2b.md); implementation #631).**
>
> - MUST: The app draws no icons. Controls are monospaced uppercase text in
>   DM Mono (§6): `← EVENTS`, `CLOSE`, `DONE`, `COPY`, `OPEN →`.
> - The only exception is the OS status bar. OS-drawn chrome the app does
>   not draw itself (system alerts and confirmation dialogs, the keyboard,
>   permission dialogs) is outside this rule. There are no other
>   exceptions.
> - **Open item 5 (D-627):** whether the `NavigationStack` back button is
>   replaced by `← PARENT` text is open (#631); it touches §2 rule 10
>   (standard containers first).

> **Superseded 2026-09-22 (owner decision, beid#627,
> [D-627](docs/decisions/issue-627-flat-2b.md)).** The SF Symbols /
> custom-assets policy, the 32pt decorative-symbol FORBIDDEN, the two
> custom-asset pipelines and the `TODO(asset)` placeholder path are
> replaced by the no-icons rule above. Provenance: the policy table, the
> 32pt FORBIDDEN, the two accessibility MUSTs and the asset naming rule are
> from the initial contract (`14ebd53`, NAOE Kenichi, 2026-07-10;
> structural per §C); the pipeline split is from revision round 1
> (`79cd005`, 2026-07-10, "illustrations/custom-symbol split"); the
> `TODO(asset)` path is from `b65d5c9` (NAOE Kenichi, 2026-08-08, PR
> #153). Overturned on the owner's authority without Ken's sign-off; Ken
> is to be informed afterwards. Previously (verbatim):
>
> Policy split:
>
> | SF Symbols (keep) | Custom assets (required) |
> | --- | --- |
> | System actions: close, back, share, settings, person/account | Proof seals, encounter/sensing artwork, empty states |
> | Toolbar and tab affordances | Ceremony moments (`RecordingView` entrance seal) |
> | Small inline symbols beside text (≤ 32 pt) | Any brand moment that lacks suitable custom artwork |
>
> **[Android counterpart column: system actions/toolbar/small-inline (≤32dp)
> → Material Icons/Material Symbols vector set. Proof seals/encounter
> artwork/empty states/ceremony moments → custom vector assets under
> `android/app/src/main/res` (no asset pipeline decision recorded for
> Android yet — track that decision where it lands, not in this table).]**
>
> - FORBIDDEN: Decorative `Image(systemName:)` larger than 32 pt. There are no
>   known current violations: hero headers route through `BeidGlyph`, whose
>   default 72 pt container renders a 27.36 pt system-symbol fallback, and
>   available brand moments use custom assets. Treat this as a continuing cap,
>   not permission to grow the fallback. **[Android counterpart: the same
>   32dp cap on a decorative `Icon`/`ImageVector`. `BeidGlyph`
>   (`ui/designsystem/BeidGlyph.kt`) already sizes its icon at `size * 0.38f`
>   of the container — the same proportional-fallback shape iOS's `BeidGlyph`
>   uses — so a future icon dependency landing there inherits the cap by
>   construction, not by a new rule.]**
> - Two distinct custom-asset pipelines — do not mix them:
>   1. **Illustrations** (proof artwork, empty states, sensing scenes):
>      vector assets in `Illustrations.xcassets`, rendering `Original`, with
>      light/dark variants when colors are embedded.
>   2. **Custom symbols** (small reusable glyphs that behave like SF
>      Symbols): authored from an SF Symbols app template as SVG symbol
>      sets, validated in the SF Symbols app, added to the asset catalog —
>      this preserves weights, scales, text alignment, and accessibility
>      behavior. Single-color template glyphs are tinted only via
>      `DS.Color.*`. **[iOS-specific mechanism — no Android counterpart
>      pipeline exists yet. Android's nearest structural equivalents would
>      be vector drawables (`res/drawable/*.xml`) for illustrations and
>      `ImageVector`s for custom symbols, but neither pipeline has been
>      decided or built as of this writing — naming the eventual mechanism
>      is out of this document's job (see beid#338).]**
> - Temporary path when a required asset does not yet exist: a new surface
>   that *needs* a brand moment MAY ship with a placeholder (small SF Symbol
>   ≤ 32 pt or plain layout) plus a `TODO(asset): <asset-name>` comment and a
>   checklist note. Remove that TODO when the named asset lands; never use an
>   oversized decorative SF Symbol. **[Platform-neutral principle; Android's
>   actual current placeholder path is "plain layout" (no icon at all) —
>   `WelcomeScreen`/`BluetoothPermissionScreen`/`BluetoothOffScreen` all take
>   this branch today, per their own kdoc, rather than a small placeholder
>   icon, since no icon dependency exists to draw even a placeholder from.]**
> - MUST: Decorative images use `.accessibilityHidden(true)`. **[Android
>   counterpart: no semantics node on the decorative `Icon` — verified
>   `BeidGlyph.kt` already omits `contentDescription`.]**
> - MUST: Symbols paired with text scale with Dynamic Type (`@ScaledMetric`
>   or font-relative sizing). **[Android counterpart: font-relative sizing
>   via `.sp`-based or `TextUnit`-relative dimensions, the Compose analogue
>   of `@ScaledMetric` — not yet exercised on Android since no such symbol
>   exists in production today.]**
> - Asset naming: kebab-case, motif-prefixed — e.g. `encounter-field-empty`,
>   `encounter-field-pulse`, `proof-seal-mark`. **[Platform-neutral naming
>   convention; would apply verbatim to Android drawable resource names once
>   they exist, modulo Android resource-name rules (lowercase, underscores
>   instead of hyphens — Android resource identifiers cannot contain a
>   hyphen), e.g. `encounter_field_empty`.]**

## 13. Accessibility

> **Platform scope:** Platform-neutral for every principle below;
> VoiceOver → TalkBack is a direct platform naming swap, not a mechanism
> gap. No independent Android accessibility audit (TalkBack pass) was run
> for this document — the notes below are source-level, same limitation
> as everywhere else in this pass.
>
> **Flat 2b (2026-09-22):** the requirements below are unchanged and bind
> Flat 2b on iOS now; only the annotations are new.

Acceptance criteria for every component and screen, not post-hoc QA:

> **Flat 2b annotations (2026-09-22, beid#627,
> [D-627](docs/decisions/issue-627-flat-2b.md)).** The requirements in
> this section are unchanged. Read them as follows under Flat 2b:
>
> - "In both appearances" and "verify against `surfaceCanvas` *and*
>   `surfaceRaised`" now mean the single appearance (§14) and the Flat 2b
>   backgrounds: `bg`, `tile` and `ink`. Measured ratios are in §5.
> - The `person.crop.circle` toolbar item MUST have the title "Account".
>   Text controls that read badly aloud MUST have accessible labels (§12).
> - Reduce Transparency has no app-drawn materials left to degrade since
>   #630 (2026-09-23, §8); the toolbar and navigation-bar glass the OS
>   draws on the iOS 26 SDK is left as is (#631), and since 2026-10-15
>   (beid#730) it is deliberately the OS's — Reduce Transparency is the
>   OS's to apply to it.
> - Flat 2b's own accessibility ask is adopted as part of the contract
>   (spec §9): graphs and informative Sigils each carry a VoiceOver summary.
>   Welcome hides its decorative sample Sigil from VoiceOver.
>   A graph summary can include counts (for example, "7 mutual, 13 detected,
>   interval count 6" on iOS; #633, #634, #640). Device records cannot
>   establish mutuality, so their iOS summary says "Devices heard: 13.
>   Intervals: 6. Mutual check not available yet." (#837).
> - Open item 4 (D-627): non-text contrast under WCAG 1.4.11 is not
>   covered by this section today, which covers text; recorded, no new
>   rule.

- MUST: Contrast ≥ WCAG AA for text against its actual background in the
  single appearance (verify against `surfaceCanvas`, `surfaceTile` *and*
  the `ink` ground; measured ratios in §5). **[Platform-neutral; applies
  against Android's values (§5; the same Flat 2b values since 2026-11-18)
  the same way.]**

  > **Superseded by #628 (2026-09-23).** `DS.Color.surfaceRaised` was
  > removed (§5), and the Flat 2b annotation above already read this rule
  > against `bg`, `tile` and `ink`. Previously (verbatim):
  >
  > - MUST: Contrast ≥ WCAG AA for text against its actual background in both
  >   appearances (verify against `surfaceCanvas` *and* `surfaceRaised`).
  >   **[Platform-neutral; applies against Android's identical hex pairs
  >   (§5) the same way.]**
- MUST: Dynamic Type through AX sizes without clipped text (§6). **[Android
  counterpart: Android's largest font-scale setting through Material3 text
  styles without clipped text — see §6's Android note.]**
- MUST: VoiceOver reads every screen in a sensible order. Cards that are
  one button are single elements with composed labels (§10). Live cards, and
  the event cards of Now with their own Join button, keep their parts
  separate. Label icon-only buttons
  (`CollectionHomeView`'s "person.crop.circle" account button MUST carry
  "Account"). **[Android counterpart: TalkBack — every screen readable in
  a sensible order; cards merge to one semantics node with a composed
  label (`Modifier.semantics(mergeDescendants = true)`, already used by
  `BeidNumberedStepList` — §10); icon-only buttons carry
  `contentDescription`. No Android `CollectionHomeView`/account
  icon-button exists yet (§11) — `EventJoinScreen`'s account entry point
  is plain clickable `Text`, which is inherently labeled by its own
  visible string, not an icon-only control needing a separate label.]**
- MUST: Reduce Motion honored (§9); Reduce Transparency degrades any
  remaining material to a solid surface (`surfaceCanvas`; the app draws
  none since #630, 2026-09-23, §8). **[Android counterpart per §9: Android's
  motion-reduction setting, not currently read anywhere in this codebase —
  a real gap, not a mechanism gap. "Reduce Transparency" has no Android
  analogue to name yet, since Android has no glass/transparency material
  at all (§8a) — `beidSurface` is unconditionally solid `surfaceCanvas`
  already, so this half of the rule is trivially satisfied, not
  unaddressed.]**

  > **Superseded by #628 (2026-09-23).** `DS.Color.surfaceRaised` was
  > removed on iOS; its value was `bg`'s, which `surfaceCanvas` now holds
  > (§5). Previously (verbatim): "Reduce Transparency degrades materials
  > to solid `surfaceRaised`."
- MUST: State never by color alone. **[Platform-neutral principle,
  already followed on Android: `BeidStatusPill`'s label text names the
  state independent of the dot color (§10), and `RecordDetailScreen`'s
  `BeidMetricRow` "Devices heard" figure is a real `peersVerified` count,
  never an invented denominator.]**
- SHOULD: The sensing session posts meaningful VoiceOver announcements on
  phase changes (event found, recording, signal lost, resumed). **[Android
  counterpart: in the live panel the state line and the event name are
  polite live regions, so TalkBack speaks them when they change. The step
  from event found to recording changes neither and is not spoken.]**

## 14. Dark Mode and High Contrast

> **Platform scope:** iOS-specific mechanism — Android counterpart named
> per bullet; the underlying "one appearance whatever the OS dark-mode
> setting, and previews show that appearance" principle is
> platform-neutral.
>
> **Flat 2b (2026-09-22; Android 2026-11-18):** single appearance bound
> iOS first. Since 2026-11-18 Android has one appearance too:
> `BeidAppTheme` has no dark scheme and does not read
> `isSystemInDarkTheme()`. The question before a Stop is a Material3
> `AlertDialog` in that same appearance. Every alert has a `surfaceCanvas`
> container, which `beidMaterialColorScheme` sets.

**Flat 2b: single appearance (owner decision 2026-09-22, beid#627,
[D-627](docs/decisions/issue-627-flat-2b.md); implementation #632).**

- MUST: The app has one appearance and does not follow the OS dark-mode
  setting. A device in dark mode shows the same intended design.
- **The live-session panel is ink; page and navigation appearance remain stable.**
  The Now and Sensing pages and their navigation, status and tab bars stay
  light in every phase (§5, maintainer decision 2026-11-24, #883).
- Remaining ink presentations (such as the venue link scanner)
  may opt their own presentation into light *content* — the
  status-bar and toolbar glyphs drawn on the ink ground — with a
  bar-scoped modifier such as
  `.toolbarColorScheme(.dark, for: .navigationBar)`. That is not the
  "forced dark variant" §17 D forbids, because it changes only those
  glyphs, not the theme. `.preferredColorScheme(.dark)` is not the way to
  do it: it re-themes the whole presentation (system text, lists,
  materials), which is a second theme, and lint rejects it (§16). A
  screen with no other way to get light status-bar glyphs takes the §16
  exception for that one line and records why.
- A dark mode would be considered only if it is ever needed (spec §10-6);
  it is not planned.
- #632 chooses the mechanism (Info.plist, removing the dark variants, or
  another). This document does not choose it. Retiring the FORBIDDEN
  quoted below is what makes #632 implementable. As implemented by #632:
  the app target's Info.plist sets `UIUserInterfaceStyle` to `Light`
  (`ios/project.yml`), which also covers the system colors, materials,
  sheets, alerts, keyboard, launch screen and status bar that colorsets
  cannot reach; the illustrations' dark variants were removed.
- MUST: Previews show the single appearance; light *and* dark preview
  pairs are no longer required. #632 removed the `.preferredColorScheme`
  preview variants.

### iOS transition backing (#890)

Screen roots use `beidScreenBackground` in `ios/Beid/DesignSystem.swift`:
the existing `DS.Color.surfaceCanvas` or `DS.Color.textPrimary` fills the
safe areas and the native navigation backing. A small UIKit containment
bridge gives the window, hosting roots and tab container the same ground
before a screen appears, and restores it on pop, tab changes and sheet
dismissal. It does not change `UIUserInterfaceStyle = Light` or introduce
another theme. RootView supplies the onboarding canvas; Home's visible
screen owns its backing, so an offscreen tab cannot recolor it.

The current Now title region remains white above its ink participation
body; #883 owns any change to that screen's intended palette. Sensing is
pushed, and Account uses a continuous grouped background. These
current paths supersede §8's old cover/interim-canvas examples. Rounded
transition corners remain OS-owned; background color must also cover the
layers exposed outside them, not just a screen's scroll content.

Kept unchanged:

- SHOULD: High-contrast colorset variants are added at palette ratification;
  until then, high-contrast rendering falls back to the base values and
  must at minimum not lose information. **[Android counterpart: the same
  fallback principle against `BeidPalette`; no high-contrast variant
  mechanism exists in `BeidColorScheme` today, matching iOS's own
  not-yet-added state — not a platform gap, a shared one.]**

> **Superseded 2026-09-22 (owner decision, beid#627,
> [D-627](docs/decisions/issue-627-flat-2b.md)).** The dark-variant MUST,
> the light+dark previews MUST, the gradient-legibility MUST and the
> FORBIDDEN on forcing an appearance in production are replaced by the
> single-appearance rules above. The gradient itself is superseded by the
> Sigil (§5, #633). Provenance: all four are from the initial contract
> (`14ebd53`, NAOE Kenichi, 2026-07-10; §C dates it 2026-07-09;
> structural). Overturned on the owner's authority without Ken's sign-off;
> Ken is to be informed afterwards. Previously (verbatim):
>
> - MUST: Every `DS.Color` token has a dark variant (already true in
>   `Colors.xcassets`); no view opts out of dark mode. **[Android
>   counterpart: every `BeidColorScheme` field has a `*Light`/`*Dark` pair in
>   `BeidPalette` (verified — all thirteen fields present in both, except
>   `statusCaution`, which has neither, per §5's note); no screen opts out of
>   `BeidAppTheme`.]**
> - MUST: PRs adding UI include light *and* dark previews
>   (`.preferredColorScheme` variants in `#Preview`). **[Android counterpart:
>   `@Preview` supports a `uiMode = UI_MODE_NIGHT_YES` parameter for the same
>   purpose. Verified gap: all seven current `@Preview` functions under
>   `ui/screens/` render light-mode only — none passes a night-mode
>   `uiMode` — so this rule does not currently hold on Android. Named as a
>   fact, not fixed here.]**
> - MUST: The proof-card generated gradient remains legible against both
>   canvas values; card text sits on `surfaceRaised`, never directly on the
>   gradient. **[iOS-only as written for now: no Android proof card or
>   gradient generator exists (§5, §10) — nothing to check yet.]**
> - FORBIDDEN: `.colorScheme(.dark)` / `.preferredColorScheme` forced in
>   production views (previews only). **[Android counterpart: forcing
>   `BeidAppTheme(darkTheme = true/false)` instead of the default
>   `isSystemInDarkTheme()` in a production screen call site would be the
>   equivalent violation — verified no screen does this; `darkTheme`'s
>   default is used everywhere `BeidAppTheme` is called in `@Preview`
>   functions and (by omission) at the real app root.]**

## 15. Copywriting Voice

The on-screen item is **Record**; its full name is **participation record**.
Code identifiers and actual cryptographic proofs retain their existing names.
One event has one Attendance entry, with its stored sessions still accessible.
The Records grid opens the newest stored session by default. Its SESSIONS list
marks only sessions that own stopped reports. The selected session is named,
and its delivery status uses only its linked reports. Its detail uses that
session's UUID, artwork and binding. A later session's receipt must never
upgrade the other sessions.

Record detail separates local sealing, the actual report destination, a stored
operator acceptance receipt, reproducible external material and a third-party
result. Preparing a report or starting a request establishes no delivery.
External material and the third-party result are unavailable until a real data
source exists; a receipt alone establishes neither. Do not title an unavailable
result VERIFIED. Missing historical duration, ending time and delivery/receipt
times remain unavailable; creation or signing times are not substitutes.
Selected-window artwork uses the same saved session's observed-window ranks.
Unknown report-window links keep a report-only detail route rather than being
attached to a guessed window. Show matching, non-discarded SelfProofRecord evidence, or NOT AVAILABLE;
these screens offer no new wallet connection.

When an interval could not be saved, iOS Record detail and Session detail
distinguish observed intervals from saved ones. Show and read the two counts
separately, for example “2 intervals saved.” and “1 interval could not be saved.”
An interrupted interval gets a separate notice and adds no failure to the count.

> **Platform scope:** mixed, annotated per bullet. The voice/vocabulary/
> forbidden-term/trust-model/error-formula/CTA-shape rules are
> platform-neutral. The localization *mechanism* (String Catalog) is
> iOS-specific — Android's counterpart is named below, worded like the
> `LocalizedStringKey`-never-`String` rule of
> `docs/localization-process.md`, for Compose. **This document does not restate which specific
> locales are currently targeted** — that list has moved at least twice
> (§C decision log shows the 2026-07-10 ratification) — see
> `docs/localization-process.md` for the current locale set rather than
> treating any list repeated here as current.
>
> **Flat 2b (2026-09-22):** every rule in this section stays, including
> the forbidden vocabulary; this change only adds annotations. They bind
> iOS copy now and Android's copy as before.

Language model (Ken decision, 2026-07-10): the app's primary language is
**English**, localized via String Catalogs to the confirmed locale set
`en` (source) + `ja`, `zh-Hans`, `es`, `fr` — the full localization process
lives in `docs/localization-process.md`.

> **Annotation 2026-09-22 (beid#627,
> [D-627](docs/decisions/issue-627-flat-2b.md)).** The sentence above is
> stale and kept for history: "Language model (Ken decision, 2026-07-10):
> the app's primary language is **English**, localized via String Catalogs
> to the confirmed locale set `en` (source) + `ja`, `zh-Hans`, `es`, `fr`".
> Target locales have been `en` only since the owner decision of 2026-08-21
> (`docs/localization-process.md`), and the owner decision of 2026-09-22
> confirms English-only for the Flat 2b UI (settled item B in D-627). The
> String Catalog MUST below is unchanged: the localization mechanism stays
> in place, so no string may bypass the catalog.

- MUST: On iOS screens and in VoiceOver, call a recorded time window an
  **interval**. Say **five-minute interval** when explaining its length.
  Code and protocol documents keep the term **window**.
- MUST: All copy is authored in English as the source language; the voice,
  vocabulary, and forbidden-term rules below are defined against English.
  **[Platform-neutral; applies to Android's English source strings the
  same way.]**
- MUST: Translations preserve the register per locale (calm/factual,
  ceremonial, recovery — §3); the forbidden-term list maps per language
  (e.g. the Japanese equivalents of "mint"/"NFT" jargon are equally
  forbidden). **[Platform-neutral principle. Which locales this applies to
  is exactly the point this section's platform-scope note above declines
  to restate — see `docs/localization-process.md`.]**
- MUST: User-facing strings go through the String Catalog — no hardcoded
  display strings that bypass localization. **[Android counterpart:
  Android string resources (`res/values/strings.xml`) via
  `stringResource()`, never a hardcoded literal in a `Text()`/composable —
  the same rule `docs/localization-process.md` states for
  `LocalizedStringKey`, worded for Compose. Verified consistent with
  current Android source: every user-facing string found in `ui/screens/`
  is resolved via `stringResource(R.string.*)`, none hardcoded (test tags
  are the one deliberate exception — `EventJoinScreenTestTags`'s own kdoc
  states test tags are not user-facing copy and so deliberately bypass the
  string catalog, mirroring this rule's own carve-out logic). One gap
  worth naming, not fixing here: that document's MUST rule requires
  design-system components to take `LocalizedStringKey`, never `String`,
  specifically so a genuinely dynamic runtime value can't be mistaken for
  copy. Every Android design-system component (`BeidBulletRow`,
  `BeidStatusPill`, `BeidNumberedStepList`, `BeidHeroHeader`,
  `BeidPrimaryButton`, `BeidMetricRow` — verified) takes a plain `String`
  parameter; Kotlin/Compose has no type distinguishing a
  `stringResource()`-sourced value from an arbitrary runtime string the
  way `LocalizedStringKey` does. Today's actual call sites comply in
  practice (verified: every call site passes a `stringResource(...)`
  result, not a raw literal), but nothing in the type system would catch
  a future violation the way it would on iOS.]**
- Per-locale term mapping, Japanese (Ken decision, 2026-07-10): the UI terms
  are **検知** for "Sensing" and **証明** for "Proof". Do NOT "correct" these
  to the team-internal vocabulary (センシング / 証) — plain-user readability
  wins over internal jargon. Future translators: this is a deliberate,
  ratified choice, not an oversight. **[iOS-only as written today: Android
  has no Japanese string resources at all (the target locale set is
  `en`-only per `docs/localization-process.md`) — this term mapping has no current Android
  application, not a missing port.]**

  > **Annotation 2026-09-22 (beid#627).** Stale while the target locale
  > set is `en` only (2026-08-21; confirmed for Flat 2b 2026-09-22). Kept
  > verbatim for history and for any future widening of the locale set;
  > the term choice itself was not overturned.

- On iOS, Welcome uses the exact headline "Record you were there." and subtitle
  "Nearby devices say hello to each other, and keep a note anyone can verify."
  The 1.1 screen specification's subtitle begins "Your phones say hello";
  the shipped wording (`ios/Beid/Views/WelcomeView.swift:45`) is the
  intended one (maintainer decision 2026-12-11, §17 C).
  Android uses the exact line "Record you were there." (`welcome_subtitle`)
  beneath the app name. These are the approved Welcome exceptions to the general
  presence-copy caution. Other copy describes observations, explicit joining
  and foreground sensing without promising background operation.
  The headline contradicts the rest of the product's wording: a record shows
  devices observing each other and does not establish that a person attended,
  and the privacy policy, the first-upload notice and the store text all say
  so. It is kept on purpose by the maintainer decision of 2026-12-10 and is
  listed as an accepted exception in `docs/app-store/privacy-correspondence.md`.
- Vocabulary: "record", "participation record", "encounter", "event", "sense/sensing", "collect",
  "seal", "verify". A record is **collected** or **sealed**, never "minted",
  "dropped", or "claimed". **[Platform-neutral; Android's actual strings
  already comply, e.g. `event_join_button` = "Join event",
  `records_signature_status_self_proof`
  (verified `strings.xml`) — no "minted"/"dropped"/"claimed" found.]**
- FORBIDDEN in user-facing copy: "prove", "proof of presence", "automatically",
  "no codes", "no taps", "NFT", "token", "on-chain", "gas", "mint",
  "airdrop", "web3". Wallet copy says what the wallet does for the user
  ("associate a wallet with a record"), not what protocol it speaks. **[Platform-neutral;
  no violation found in current Android `strings.xml` (grepped for each
  forbidden term).]**
- *Flat 2b annotation (2026-09-22,
  [D-627](docs/decisions/issue-627-flat-2b.md)): §15 stays, so these Flat 2b
  strings are **not authorized**:*
  - *"VERIFIED" / "VERIFIED · 6 WINDOWS" (06) / "VERIFIED ON-CHAIN" (07) /
    a STATUS row reading Verified or "Verified on-chain" (09). Owner
    decision 2026-09-22 (settled item A): **"Verified" may be shown only
    after a third party has verified** — the stance of #144/#240
    (`DECISIONS.md` 2026-08-20) stands. "On-chain" is also forbidden above
    on its own. The screen issues choose replacement wording (#636, #637,
    #638).*
  - *"TOKEN ID" (09): "token" is forbidden above (#638).*
  - *"CONNECTED VIA WALLETCONNECT" (10): wallet copy says what the wallet
    does, not what protocol it speaks (#642).*
  - *Open item 3 (D-627) tracks these; the live Figma copy already differs
    from the spec in places (§0) and neither is authorized by that alone.*
- Trust model: beid's whitepaper trust model is a pragmatic compromise and
  the product says so plainly where relevant — settings/about copy states
  what is and isn't cryptographically guaranteed, upfront, in one sentence.
  No overclaiming ("tamper-proof", "trustless") anywhere. **[Platform-
  neutral; Android's `RecordDetailScreen` already practices the
  no-overclaiming half of this rule concretely — see §10's "Detail meta
  row" note on its deliberate never-"Verified" wording.]**
- Grammar: Use sentence case throughout the English UI, including button
  labels such as "Join event" and "Enter event code". Keep proper names
  and acronyms in their usual case. Navigation titles follow §12.
- In-content text controls display uppercase DM Mono (§6). The iOS rows
  named as exceptions in §12 use sentence case.
- No exclamation marks. Use present tense. Use second person for instructions
  and, on iOS, to explain the person's device, choices and record.
- Error formula: what happened + why + one action. The iOS code-entry
  message "beid couldn't join that event" gives no reason. Normal builds never
  show it. They accept nonempty codes here. Refusals appear later. Model:
  "beid lost the connection to {event}. Move closer and try again." +
  "Try again". **[Platform-neutral principle; Android
  has no screen dedicated to this exact formula yet — see §11's note on
  the scan-flow recovery branch, whose actual button reads "Resume," not
  "Try again."]**
- CTAs are verb-first and specific: "Stop sensing"
  (`ios/Beid/Views/ScanFlowView.swift:79`), "Open Settings"
  (`ios/Beid/Views/BluetoothDeniedView.swift:17`), "Enter event code"
  (`ios/Beid/Views/CollectionHomeView.swift:337`). FORBIDDEN as generic
  action labels: "OK", "Submit".
  "Continue" MAY be used where the next step is genuinely a continuation
  (multi-step onboarding), with a stated reason; never as a lazy default.
  **[Platform-neutral; Android's current CTAs are verb-first
  (`event_join_button` = "Join event", `event_join_open_settings` =
  "Open Settings") and none of "OK"/"Submit"/"Continue" was found in
  `strings.xml`.]**

## 16. Agent Compliance Checklist

> **Platform scope:** the checklist below is reproduced verbatim (it is a
> literal copy-paste template for PR descriptions, so it is not annotated
> line-by-line the way other sections are — reformatting it would break
> its copy-paste use). Its *content* is platform-neutral item-for-item;
> the specific mechanism each line names (`DS.*`, `scripts/lint.sh`, "pt",
> "SF Symbols") is iOS-specific, and each has an Android counterpart
> already named earlier in this document — `DS.*` → §2/§4's Android
> notes, `scripts/lint.sh` → **no Android counterpart exists** (see the
> new enforcement-layer note below), "44×44 pt" → §2 rule 5's Android note
> (a different platform minimum, 48×48dp, not a unit conversion), "SF
> Symbols"/TODO(asset) → §12's Android note, §15 → its own per-bullet
> notes above, `SignalStrengthNeverRecordedTests` → **no Android
> counterpart exists** (§2 rule 13; Android is out of scope for beid#652).
> Use an Android PR's own checklist by substituting those
> named counterparts, not by pasting the iOS-worded block unchanged.
>
> **Flat 2b (2026-09-22, beid#627,
> [D-627](docs/decisions/issue-627-flat-2b.md)):** the checklist was updated
> for Flat 2b on iOS. The "SF Symbols" mechanism named above is superseded
> by §12's no-icons rule, and "light and dark" by §14's single appearance;
> Android PRs keep substituting their own counterparts. Android has carried
> the Flat 2b palette and the single appearance since 2026-11-18 (§0). The
> pre-Flat 2b checklist is at `git show 25dec6b:DESIGN.md`
> (lines 1488-1502).

Copy-paste this into every UI PR description and check each item:

```md
## Design Compliance Checklist (DESIGN.md §16)

- [ ] No hardcoded colors, fonts, spacing, radii, or durations in Views (DS.* only, with the spacing exceptions in §7).
- [ ] `scripts/lint.sh` passes. ("Passes" = zero violations beyond the checked-in baseline template `lint/baseline.template.json`. I did NOT regenerate the template to absorb new violations; if I migrated a scaffold file I regenerated it to shrink and said so in the PR.)
- [ ] No icons outside the exceptions in §§12 and 17. Compact text controls use uppercase DM Mono. Full-width rows follow §12.
- [ ] Text controls whose visible text reads badly aloud (e.g. "←") have accessibility labels.
- [ ] All interactive targets, including text controls, are ≥ 44×44 pt.
- [ ] No glass, material, blur, shadow, or gradient (§8).
- [ ] Semantic colors (red/amber/green) only for their listed uses, and as text only where AA passes (on ink) (§5).
- [ ] Single-appearance previews attached (screenshots or #Preview); the app does not follow OS dark mode (§14).
- [ ] Dynamic Type checked at AX3 or larger with the bundled fonts — no clipped text; row/button heights are minimums.
- [ ] Graphs and informative Sigils carry a VoiceOver summary. Welcome's decorative sample is hidden (§13).
- [ ] Empty/error/loading states implemented for new surfaces (empty = dashed block, §8).
- [ ] State is never conveyed by color alone.
- [ ] No new field reaching persistence, signature input, or the submission payload carries signal strength, or anything derived from it (§2.13). ("No" = I read the diff for it; a green `SignalStrengthNeverRecordedTests` is necessary, not sufficient.)
- [ ] Copy follows §15 (English source, String Catalog, vocabulary, no web3 jargon, error formula; no unauthorized Flat 2b strings).
- [ ] Any deviation carries `DesignException: <rationale or link>`.
```

Enforcement layers:

1. **Lint-level**: `.swiftlint.yml` encodes six custom rules —
   `no_hardcoded_swiftui_color`, `no_hardcoded_swiftui_font`,
   `no_hardcoded_spacing`, `no_hardcoded_radius`, `no_hardcoded_animation`,
   `no_glass_or_material` — activated via `only_rules: [custom_rules]`,
   with `match_kinds` excluding comments/strings. Known scaffold debt is
   recorded in the checked-in, violation-level baseline **template**
   `lint/baseline.template.json` (SwiftLint 0.65 baselines store absolute
   paths, so the template roots them at a `__REPO_ROOT__` placeholder;
   `scripts/lint.sh` materializes the gitignored
   `.swiftlint-baseline.json` for the current checkout and then runs
   swiftlint). The baseline suppresses exactly those recorded violations
   and nothing else, so any new violation — in an old file or a new one —
   is reported. **"No new violations" is computed as:** `scripts/lint.sh`
   reports zero violations. Regenerating the template to absorb new
   violations is FORBIDDEN; it may only be regenerated to *shrink* after
   a migration lands. Lint fixtures proving pass/fail behavior live in
   `lint-fixtures/` (see its README for the proof-run procedure).
   Hosted enforcement and lane ownership follow the repository's
   authoritative [PR CI contract](docs/delivery-ci.md#pr-ci) and its executable
   workflow, `.github/workflows/pr-ci.yml`; this document does not duplicate
   that job list.

   The lint layer intentionally catches the common ~80% of violations —
   direct call-site literals. The long tail is **review-level MUST**, not
   lint-covered: values laundered through expressions or variables
   (`CGFloat(16)`, `let pad = 20`), negative paddings, `cornerSize:`,
   animation curves inside `withAnimation { }` bodies or
   `Transaction(animation:)`, raw color/value strings inside string
   literals, decorative-symbol size (§12), the one-accent map (§5), hit
   targets, and Dynamic Type behavior. An honest 80% lint layer plus
   review beats a broken 100% regex.

   *Flat 2b note (2026-09-22): the lint layer covers two of the three Flat
   2b rules. Since #630 (2026-09-23) no-glass is lint-covered:
   `no_glass_or_material`, scoped to `ios/Beid` like the other rules but,
   unlike them, with no excluded paths, so `ios/Beid/DesignSystem/` is
   covered too, flags `glassEffect`, `GlassEffectContainer`, the glass
   button styles, `Material` and its members, and the `.bar` shape style.
   Since #632 single appearance is lint-covered: `no_appearance_override`
   rejects `.preferredColorScheme`, `.colorScheme(…)`,
   `.environment(\.colorScheme, …)` and `overrideUserInterfaceStyle`, in
   previews and production alike. **No-icons is still review-level** —
   `.swiftlint.yml` does not ban `Image(systemName:)` today, and that rule
   belongs to #631 (and, for the illustration and hero families, #633 /
   #643), not to this document. (The decorative-symbol size and one-accent
   map named above are superseded, §12 and §5.)*
2. **Review-level**: the checklist above.
3. **Exception process**: a PR that must deviate states
   `DesignException: <reason>` in its description and links the decision;
   silent deviations are rejected.
4. **Platform scope — enforcement asymmetry (Android), stated precisely,
   not as "automated vs. review-level."** No detekt or ktlint
   configuration exists anywhere under `android/` as of this writing (§0,
   §2). That means what actually happens per PR is not symmetric with
   "lint-level + review-level" on either platform, and it must not be
   described that way: this repository's independent-review gate is
   currently **suspended repo-wide**
   ([`docs/review-gate-suspended.md`](docs/review-gate-suspended.md)) — a PR can enter the merge queue once its required checks are green, with no
   independently dispatched reviewer required, on *either* platform.
   Stated plainly, per platform:
   - **iOS**: `scripts/lint.sh` (SwiftLint, items 1–4 and 8's cap) runs in
     PR CI, **plus** the author's own review for every other item.
   - **Android**: the author's own review, for every item, and nothing
     else. No lint mechanism exists to catch even the "common 80%"
     call-site literals (§2, §4's Android notes) automatically.

   This is not a lag this document should paper over: a rule this section
   calls MUST/FORBIDDEN, checked by nobody but the person who wrote the
   code, is discovered when it's violated, not enforced beforehand — which
   is the exact failure shape beid#335/#339 exist to fix in the first
   place. The stated reason for suspending the independent-
   review gate applies directly here, not as an outside argument: "A gate
   that is documented but never runs is worse than no gate, because it
   gets cited as though it were in force." A DESIGN.md that quietly reads
   as binding Android, while only iOS has a lint gate and neither platform
   has independent review, would become exactly that. See the decision
   doc's cost analysis for how this bears on the Option A/B choice.
5. **Test-level (§2 rule 13 only)**:
   `ios/BeidTests/SignalStrengthNeverRecordedTests.swift` (beid#652) goes
   red if signal strength reaches persistence, signature input or the
   submission payload. What it pins is the observable *outputs* — the
   persisted bytes, the signature input, the payload — not the shape of the
   code that produces them, which is where the guarantee actually lives.
   So it is necessary, not sufficient: a green suite does not substitute
   for reading the diff for a new field, which is what the checklist line
   above asks for. iOS only — Android is out of scope for beid#652, so
   nothing of this kind exists there.

Known pre-existing lint debt is the one entry recorded in
`lint/baseline.template.json`: the 18-point padding of `BeidPanel` in
`ios/Beid/DesignSystem.swift`. Three entries whose code was gone were
dropped on 2026-12-25. #628 shrank it from eight: it removed
`BeidDesign`'s `soft` animation by moving its value into
`DS.Motion.screenTransition`, and dropped two entries
(`HStack(spacing: 12) {` and `.font(.body.weight(.semibold))`) that were
already stale before #628 — neither text was in `DesignSystem.swift`.
beid#1161 dropped the entry for the 28-point padding below `BeidScreen`'s
footer: the padding is the same, now written with spacing tokens. The
screen-level phase-2 migration has landed; do not describe every screen
as scaffold debt or use the baseline as permission to add another
violation. **[iOS-only as written: Android has
no lint baseline of any kind, since it has no lint mechanism at all (item
4 above) — there is no Android equivalent list to keep current or point
to.]**

## 17. Appendices

### A. Token table (excerpt — canonical values live in Tokens.swift)

> **Platform scope:** iOS-specific mechanism — Android counterpart named
> per row below. This table has no Android column; per §4's rule, adding
> Android tokens to §17 in the same PR that adds them is a rule this
> document does not yet state for Android — the notes below are this
> pass's inventory, not a commitment to keep a parallel table current
> going forward.

> **Migration debt (2026-09-22, beid#627,
> [D-627](docs/decisions/issue-627-flat-2b.md)).** This table describes
> today's `Tokens.swift`. #628's part is done (2026-09-23): the colors,
> space, radius and size rows below are the Flat 2b tokens. #629's is done
> too (2026-09-23): `DS.Font` is the bundled Flat 2b ramp (§6, including
> its two named gaps). #633 (artwork) remains, so `DS.Artwork` is still the
> pre-Flat 2b value (§5).

| Token | Swift | Value | Role |
| --- | --- | --- | --- |
| `color.surface.canvas` | `DS.Color.surfaceCanvas` | `bg` `#FFFFFF` | Page ground |
| `color.surface.tile` | `DS.Color.surfaceTile` | `tile` `#F2F2F4` | Gray tiles, timeline track, the open row in Records |
| `color.text.primary` | `DS.Color.textPrimary` | `ink` `#0B0B0F` | Primary text and marks on the page ground |
| `color.text.secondary` | `DS.Color.textSecondary` | `sub` `#6E6E78` | Secondary text, section labels on the page ground |
| `color.text.secondary.onInk` | `DS.Color.textSecondaryOnInk` | `on-ink/sub` `#8E8E96` | Secondary text and past window bars with detections on `ink` |
| `color.stroke.hairline` | `DS.Color.strokeHairline` | `line` `#ECECF1` | 1pt row and list dividers on the page ground |
| `color.stroke.hairline.onInk` | `DS.Color.strokeHairlineOnInk` | `on-ink/line` `#2A2A31` | Dividers, graph rings, empty or future window bars on `ink` |
| `color.stroke.emptyState` | `DS.Color.strokeEmptyState` | `line-dashed` `#C9C9CF` | Dashed 1pt `Block/Empty` frame |
| `color.chart.detected` | `DS.Color.chartDetected` | `chart-muted` `#D9D9DE` | "Detected" bars in charts |
| `color.graph.node.idle` | `DS.Color.graphNodeIdle` | `on-ink/idle` `#5C5C66` | Detected-only (idle) graph nodes on `ink` |
| `color.action.primary` | `DS.Color.actionPrimary` | `ink` `#0B0B0F` | `Button/Primary` Tone=Primary fill; app-level tint |
| `color.label.onActionPrimary` | `DS.Color.labelOnActionPrimary` | `bg` `#FFFFFF` | Label on an `actionPrimary` fill |
| `color.action.inverse` | `DS.Color.actionInverse` | `bg` `#FFFFFF` | `Button/Primary` Tone=Inverse fill (black screens, black sheet) |
| `color.label.onActionInverse` | `DS.Color.labelOnActionInverse` | `ink` `#0B0B0F` | Label on an `actionInverse` fill |
| `color.status.on` | `DS.Color.statusOn` | `semantic/green` `#30D158` | Active / on — dot on `bg`; text only on `ink` |
| `color.status.pending` | `DS.Color.statusPending` | `semantic/amber` `#FF9F0A` | Verifying / pending; iOS clock warnings, unsent records and unsaved pack; dot on `bg`; text only on `ink` |
| `color.status.off` | `DS.Color.statusOff` | `semantic/red` `#FF453A` | Destructive / off; iOS code-entry problems; Venue broadcast problems; dot on `bg`; text only on `ink` |
| `space.m` | `DS.Space.m` | 16 pt | Default gap |
| `space.page.margin` | `DS.Space.pageMargin` | 24 pt | Full-width content and bottom CTAs (was 32) |
| `space.emptyBlock.vertical` | `DS.Space.emptyBlockVertical` | 40 pt | `Block/Empty` vertical padding |
| `radius.card` | `DS.Radius.card` | 16 pt | Cards |
| `radius.emptyBlock` | `DS.Radius.emptyBlock` | 16 pt | `Block/Empty` frame |
| `radius.nowCard` | `DS.Radius.nowCard` | 20 pt | The now-sensing `ink` card on Home (#635) |
| `layout.state.content.maxWidth` | `DS.Layout.stateContentMaxWidth` | 600 pt | Default state-screen and CTA width in regular size classes; Now's centered group |
| `layout.sensing.large.width` | `DS.Layout.largeSensingColumnWidth` | 744 pt | Column of the large Sensing panel (696 plus page margins) and the least window width at which the panel grows (#1160) |
| `layout.sensing.large.minHeight` | `DS.Layout.largeSensingMinimumHeight` | 700 pt | Least height above Stop at which the Sensing panel grows (#1160) |
| `layout.collection.content.maxWidth` | `DS.Layout.collectionContentMaxWidth` | 960 pt | Maximum collection width in regular size classes |
| `layout.records.content.maxWidth` | `DS.Layout.recordsContentMaxWidth` | 680 pt | Current Records content cap in regular size classes |
| `layout.grid.card.minimum.regular` | `DS.Layout.regularGridCardMinimumWidth` | 260 pt | Minimum Records tile width in regular width |
| `layout.grid.card.minimum.compact` | `DS.Layout.compactGridCardMinimumWidth` | 150 pt | Minimum Records tile width in compact width |
| `layout.nearbyCard.minimum` | `DS.Layout.nearbyCardMinimumWidth` | 260 pt | Minimum nearby event card width; Now computes card columns from it, one at AX sizes |
| `layout.eventRow.text.minimum` | `DS.Layout.eventRowTextMinimumWidth` | 96 pt | Least text width beside the Sigil in a By event row, scaled with Dynamic Type; a narrower row stacks |
| `size.status.dot` | `DS.Size.statusDot` | 8 pt | `BeidStatusPill` dot diameter |
| `size.hairline` | `DS.Size.hairline` | 1 pt | The hairline rule's thickness |
| `size.emptyBlock.dash` | `DS.Size.emptyBlockDash` | 4 pt | `Block/Empty` dash and gap length ([4, 4]; #630) |
| `size.row.list.minHeight` | `DS.Size.listRowMinHeight` | 92 pt | `Row/List` minimum height |
| `size.row.keyValue.minHeight` | `DS.Size.keyValueRowMinHeight` | 44 pt | `Row/KeyValue` minimum height |
| `size.row.session.minHeight` | `DS.Size.sessionRowMinHeight` | 48 pt | Session row minimum height |
| `size.observation.chart` | `DS.Size.observationChartWidth` / `observationChartHeight` | 354 × 90 pt | Frame 11 observed-window plot |
| `size.observation.chart.bars` | `DS.Size.observationChartBarWidth` / `observationChartBarGap` / `observationChartMaxBarHeight` | 54 / 6 / 78 pt | Six measured bars across the 354 pt plot; sparse windows are not filled |
| `size.row.report.minHeight` | `DS.Size.reportRowMinHeight` | 60 pt | Report row minimum height |
| `size.row.proof.minHeight` | `DS.Size.proofRowMinHeight` | 72 pt | Proof row minimum height |
| `size.button.primary.minHeight` | `DS.Size.primaryButtonMinHeight` | 56 pt | `Button/Primary` Size=Large minimum height |
| `size.button.primary.compact.minHeight` | `DS.Size.compactPrimaryButtonMinHeight` | 52 pt | `Button/Primary` Size=Small minimum height |
| `size.button.primary.compact.width` | `DS.Size.compactPrimaryButtonWidth` | 140 pt | `Button/Primary` Size=Small width (Home's Scan) |
| `size.step.badge` | `DS.Size.stepBadge` | 28 pt | `BeidNumberedStepList` index badge (from `BeidDesign`) |
| `size.radar.field` | `DS.Size.radarField` | 362 pt | Flat 2b 05 sensing graph frame; also read by the interim `SensingView` pulse until integration |
| `size.radar.field.compact` | `DS.Size.liveSessionRadarField` | 240 pt | Compact radar field inside the bounded live-session panel (beid#883); radar geometry still scales from the 362 pt field |
| `size.radar.field.large` | `DS.Size.liveSessionRadarFieldLarge` | 312 pt | Radar field in the large Sensing panel (#1160); same geometry, scaled from the 362 pt field |
| `size.radar.rings` | `DS.Size.radarRingInner` / `radarRingMiddle` / `radarRingOuter` | 133.22 / 233.12 / 333.04 pt | Three circle path diameters measured from the 05 graph SVG |
| `size.radar.core` | `DS.Size.radarCore` | 38 pt | White centre disc in the 05 sensing graph |
| `size.radar.coreSeparation` | `DS.Size.radarCoreSeparation` | 48 pt | Ink separation around the white centre disc |
| `size.radar.centerDot` | `DS.Size.radarCenterDot` | 8 pt | Ink dot at the centre of the white disc |
| `size.radar.detectedNode` | `DS.Size.radarDetectedNode` / `radarDetectedNodeStroke` | 8 / 1.5 pt | Detected-only node diameter and idle outline width |
| `size.sensing.sealedSigil` | `DS.Size.sensingSealedSigil` | 300 pt | Frame 06 Sensing — Sealed artwork slot (Figma node `184:65`); shows the record's own Sigil from on-device presence (beid#653), and the neutral ring for a record without data |
| `size.proofDetail.sigil` | `DS.Size.proofDetailSigil` | 200 pt | Frame 09 Record Detail artwork slot (Figma node `204:36`); shows the record's own Sigil from on-device presence (beid#653), and the neutral `RecordSigilSlot` ring for a record without data |
| `size.records.grid.sigil` | `DS.Size.recordsGridSigil` | 104 pt | Records tile Sigil or neutral ring |
| `size.itemDetail.artwork` | `DS.Size.itemDetailArtwork` | 190 pt | Legacy gradient-avatar diameter; no longer used by `ItemDetailView` after frame 09 |
| `type.screen.title` | `DS.Font.screenTitle` | `Library.display46` — Bricolage Grotesque ExtraBold 46 / `.largeTitle` | Screen titles |
| `type.section.title` | `DS.Font.sectionTitle` | `Library.title19` — DM Sans Bold 19 / `.title3` | State and section titles |
| `type.ledger.mono` | `DS.Font.ledgerMono` | `Library.labelMono13Value`, DM Mono Medium 13 / `.footnote` | Addresses, hashes and proof IDs, with the exceptions in §6 |
| `type.bluetooth.endpoint` | `DS.Font.bluetoothEndpointSymbol` | System symbol, 32 pt | The paired devices in Bluetooth state illustrations |
| `type.bluetooth.state` | `DS.Font.bluetoothStateSymbol` | System symbol, 28 pt medium | The signal or blocked-state symbol between the devices |
| `motion.proof.resolve` | `DS.Motion.proofResolve` | spring 0.6/0.8 | Seal ceremony |
| `motion.screen.transition` | `DS.Motion.screenTransition` | spring 0.36/1.0 | Root screen and scan-flow phase switches (from `BeidDesign.Animation.soft`) |

(Full set: 17 color tokens, 8 space, 7 radius, 18 size, 4 layout, 8 font
roles over 17 `DS.Font.Library` styles (§6; #629 removed `ceremonyTitle`,
which had no call site, taking the roles from 9 to 8), 2 Bluetooth symbol fonts,
7 motion, plus 1 artwork generator — see
`ios/Beid/DesignSystem/Tokens.swift`. Hex values are the primitive
colorset's Library variable (§4, §5); illustrative only, §0. The
`Button/Primary` Size=Large width, 354, is not a token: it is the full
content width at `pageMargin` 24. Row, button and key-value heights are
minimums (§6). Removed by #628: `DS.Color.surfaceRaised`, `signalActive`,
`signalWarning`, `proofSeal`, `labelOnWarning`, `labelOnSeal` and
`statusCaution` (§5). An earlier version of this table listed
`DS.Size.qrCode` (220 pt, `WalletConnectPairingView`); `Tokens.swift` had
no such token at f9e9251, so the row was dropped.)

**Android counterparts, verified against `ui/theme/{Color.kt,Theme.kt,
Spacing.kt,Type.kt}` (2026-11-18; earlier passes 2026-09-07 and
2026-09-23). Since 2026-11-18 Android's theme carries the Flat 2b values
(§0):**

- **Exist today**, same role, name and value: all 17 color rows →
  `BeidTheme.colors.surfaceCanvas`, `.surfaceTile`, `.textPrimary`,
  `.textSecondary`, `.textSecondaryOnInk`, `.strokeHairline`,
  `.strokeHairlineOnInk`, `.strokeEmptyState`, `.chartDetected`,
  `.graphNodeIdle`, `.actionPrimary`, `.labelOnActionPrimary`,
  `.actionInverse`, `.labelOnActionInverse`, `.statusOn`,
  `.statusPending`, `.statusOff`; `space.m` → `BeidSpacing.m`;
  `space.page.margin` → `BeidSpacing.pageMargin` (24dp, §7);
  `space.emptyBlock.vertical` → `BeidSpacing.emptyBlockVertical`;
  `radius.card`/`radius.emptyBlock`/`radius.nowCard` →
  `BeidRadius.card`/`.emptyBlock`/`.nowCard`; `size.status.dot` →
  `BeidSize.statusDot`; `size.step.badge` → `BeidSize.stepBadge`;
  `type.screen.title`/`type.section.title`/`type.ledger.mono` →
  `BeidFont.screenTitle`/`.sectionTitle`/`.ledgerMono`, reached as
  `MaterialTheme.typography.headlineLarge`/`.titleLarge`/`.bodySmall`
  (§6's role mapping). The rest of `DS.Space`/`DS.Radius` and all 17
  `DS.Font.Library` styles (`BeidFont.Library.*`) have equal Android
  values too.
- **Android-only**, no `DS` counterpart: `BeidRadius.glyph` (24dp),
  `BeidSize.glyph` (72dp) and `BeidSize.bulletIcon` (32dp).
- **Removed** on iOS by #628 and on Android on 2026-11-18:
  `surfaceRaised`, `signalActive`, `signalWarning`, `proofSeal`,
  `labelOnWarning`, `labelOnSeal`. (`statusCaution` never had an Android
  counterpart, §5.)
- **Do not exist yet** (honest gap, not a rename — each depends on a
  screen, component or feature Android doesn't have yet, §0): the four
  `layout.*` entries (no regular-width/tablet layout class exists on
  Android at all — §7); every `size.*` row except `size.status.dot` and
  `size.step.badge` — `size.hairline`, `size.emptyBlock.dash`, the
  `size.row.*`/`size.button.primary.*` minimums, `size.observation.chart*`,
  the `size.radar.*` rows (no `SensingView` equivalent),
  `size.sensing.sealedSigil`/`size.proofDetail.sigil` (no Sigil), and
  `size.records.grid.sigil`/`size.itemDetail.artwork` (no
  proof-card/item-detail artwork — §5, §10); `motion.proof.resolve` and
  `motion.screen.transition` (no `DS.Motion`-equivalent namespace exists —
  §9).

### B. Historical asset inventory

The retained snapshot below is not a current caller inventory. Records now
uses `BeidEmptyState` (§10), with no `encounter-field-empty` image. Refer to
`Illustrations.xcassets` and current Swift callers when checking asset use.

> **Platform scope:** iOS-only as written for now. **[Android counterpart:
> no custom drawable/illustration assets exist under
> `android/app/src/main/res` as of this writing — verified, zero files
> under any `drawable*` directory. This is a current fact, stated as a
> parity principle per §12's note above, not a permanent claim — beid#338
> is active work in this area.]**

`Illustrations.xcassets` currently contains four original-rendering SVG image
sets, each a single variant (#632 removed the dark ones):

- `welcome-mark` — `WelcomeView`
- `encounter-field-empty` — the `CollectionHomeView` empty state
- `encounter-field-pulse` — `SensingView`
- `proof-seal-mark` — the one-time `RecordingView` entrance ceremony

The image-set directories and the four `assetImage:` call sites are the
inventory evidence. Naming remains governed by §12.

> **Migration debt (2026-09-22, beid#627,
> [D-627](docs/decisions/issue-627-flat-2b.md)).** These four assets stay
> in the code until #631/#633/#643 replace them (Sigil hero, dashed empty
> block, sensing graph). #632 removed their dark variants. Flat 2b has no
> image assets (§12); this inventory describes today's code.

### C. Decision log

> **Platform scope:** iOS-only as written — every entry below records an
> iOS-side ratification or revision; none mentions Android. This document
> does not add a row for beid#339 itself; that decision belongs in
> `docs/decisions/issue-339-design-md-android-scope.md` and, once the
> owner decides, in `DECISIONS.md` per this repository's normal process —
> not invented here as a new log entry ahead of that decision.
>
> **2026-09-22 rows:** the Flat 2b rows bind iOS first (owner decision);
> the full record, with verbatim old rules and provenance, is
> [`docs/decisions/issue-627-flat-2b.md`](docs/decisions/issue-627-flat-2b.md).

| Date | Decision | Status |
| --- | --- | --- |
| 2026-07-09 | Initial contract authored (this document) | PROPOSAL — Ken ratification pending for all tagged values |
| 2026-07-09 | Palette anchors, motif names, tone thesis, type ramp | PROPOSAL — Ken ratification pending |
| 2026-07-09 | Token structure (DS namespace + xcassets), lint rules, section skeleton | Adopted (structural) |
| 2026-07-10 | Revision round 1 (GPT-Pro audit): lint activation via `only_rules: [custom_rules]` + TEMP-DEBT model, 5 lint rules, `DS.Artwork.proofCardGradient`, accent map + `actionPrimary`, Liquid Glass availability wording, illustrations/custom-symbol split, English-primary copy (String Catalogs) | Adopted (structural; PROPOSAL tags unchanged) |
| 2026-07 (Figma MTG) | Organizer mode, organizer thresholds, event-code rescue check-in, pre-check-in status transitions flagged as future surfaces (Koya Onodera comments on Minimal v4) | Recorded — out of scope for this slice, see §11 |
| 2026-07-10 | **Ken ratification**: (1) palette direction — deep ink + quiet teal (`#18C7A7` family) + violet proof seal; Figma Minimal v4 blue resolved against; (2) tone thesis "quiet field instrument" + all four motifs (Encounter Field / Proof Seal / Ledger Trace / Event Artifact) as-is; (3) locale set `en` + `ja`/`zh-Hans`/`es`/`fr`; (4) Japanese UI terms 検知 (Sensing) / 証明 (Proof), not team-internal センシング/証 | Ratified — PROPOSAL tags removed on these four areas; exact secondary hexes, type ramp, CTA sentence-case grandfathering remain PROPOSAL |
| 2026-07-10 | Revision round 2 (GPT-Pro re-audit, final): TEMP-DEBT path exclusions replaced by checked-in violation-level baseline (`.swiftlint-baseline.json`); regex FP fixes (blanket `.shadow(color:)` scoped, `minLength:` scoped to `Spacer(`, bare `duration:` branch dropped) and FN fixes (`Font.custom`, `.font(Font.…)`); long-tail patterns explicitly demoted to review-level MUST (§16); pinned SwiftLint + `lint-fixtures/` proof pair; `abs(seed)` → `seed.magnitude`; `DS.Motion.sensingPulse` sanctioned token; §2 lint claim scoped to common surface forms | Adopted (enforcement) |
| 2026-07-10 | Revision round 3 (Fable audit): SwiftLint 0.65 baselines store absolute paths, so the checked-in baseline is replaced by a portable template (`lint/baseline.template.json`, `__REPO_ROOT__` placeholder) + `scripts/lint.sh` that materializes the gitignored per-checkout `.swiftlint-baseline.json` and runs swiftlint; shrink-only policy governs the template | Adopted (enforcement) |
| 2026-07-12 | Proof-signing feature adds `DS.Color.statusCaution` (declined/timed-out/failed wallet-signature status, deliberately separate from `signalWarning`'s BLE-only scope) and documents `ProofCardView`'s "default only" states note as superseded by `ItemDetailView` and the then-current Screen 07 carrying the new signature states instead of the card itself. Scan Slice-2 later retired separate Screen 07; `ItemDetailView` is the current signing-control surface. | PROPOSAL — Ken ratification pending for the exact `statusCaution` hex values, same as other secondary hexes |
| 2026-07-27 | Account sheet reskin (Figma `104:463`, `docs/specs/account-redesign.md`) adds `DS.Color.statusOn`/`DS.Color.statusOff` (binary Bluetooth on/off status pair, deliberately separate from `signalWarning`'s BLE-signal-*quality*-only scope, `statusCaution`'s signature-failure-only scope, and `signalActive`'s reserved sensing-screen-accent scope), replacing `AccountSheetView`'s raw `.orange`/`.green` (Non-Negotiable #1 fix). `statusOn`'s hue is sourced from Figma's Bluetooth badge (`#34C759`) but darkened for light mode to clear WCAG AA text contrast (the raw Figma value measures ~2:1 on white, well under the 4.5:1 text minimum); `statusOff` has no Figma reference (Figma's mock never draws the "off" state) and uses a neutral gray pair instead of an alarm hue, since Bluetooth-off in the Account sheet is a neutral toggle state, not the degraded-signal alarm `signalWarning` already owns | PROPOSAL — Ken ratification pending for the exact `statusOn`/`statusOff` hex values, same as other secondary hexes |
| 2026-07-28 | Collection Home reskin (Figma `104:300`, `docs/specs/collection-redesign.md`) adds `DS.Size.proofCardArtwork` (76 pt) and wires the previously-unused `DS.Artwork.proofCardGradient(seed:)` into `ProofCardView` as a centered circular avatar, replacing the seal icon/checkmark/divider/Peers-verified row (peers count stays on `ItemDetailView`). Bottom "Sense Event" CTA becomes icon-only once proofs exist (labeled CTA retained on the 04b empty state per §3's first-run-discoverability rule); the existing localized "Sense Event" string is retained as the icon button's `.accessibilityLabel`, not removed. `CollectionHomeView`'s empty-state icon fixed to the 32 pt cap (see §12). **Superseded (2026-09-26, beid#635):** the Flat 2b 04 rebuild removed the "Sense Event" CTA, its icon-only form and its accessibility label; Now now listens for nearby events by itself and offers "Enter event code" (`ios/Beid/Views/CollectionHomeView.swift:283,337`), and the string-catalog entry "Sense Event" is left empty and unused | Adopted (no new PROPOSAL tag — reuses existing ratified tokens/artwork generator, no new color) |
| 2026-07-28 | Item Detail reskin (Figma `104:407`, `docs/specs/itemdetail-redesign.md`) adds `DS.Size.itemDetailArtwork` (190 pt) and reuses `DS.Artwork.proofCardGradient(seed:)` in `ItemDetailView` at detail scale, replacing the former seal-glyph + "Verified"-label header. The Method/Peers-verified/Status panel drops its plain "Proof" section title and pairs the Status row with a `checkmark.circle.fill` glyph; Status stays a fixed, unconditional "Verified" deliberately decoupled from `Proof.signatureState` (that state has its own distinct readout in `ProofSignatureControlsView` directly below), and Figma's "on-chain" qualifier is dropped as unmodeled and forbidden copy (§15). Figma's venue text ("Tokyo Big Sight") is not rendered — no backing `Proof` field — and the date caption drops to date-only (medium style, no time), matching `ProofCardView`. Figma's custom back/share nav pills are not adopted (standard back button kept; no share action exists in the app). `ProofSignatureControlsView`/`ProofSignatureState`/`Proof`/`ProofStore` are untouched — reskin is display-chrome only, pending Option C. **Superseded (2026-08-11):** Option C landed (gh#88), and the provisional signing path this row names (`ProofSignatureControlsView`) was removed per gh#196 — see the 2026-08-11 row below | Adopted (no new PROPOSAL tag — reuses existing ratified tokens/artwork generator, no new color) |
| 2026-08-11 | AttendanceProof/v1 manual signing path removed (`docs/specs/attendance-proof-v1-removal.md`, gh#196): `ProofSignatureControlsView` (and its call site in `ItemDetailView`, and `AppCoordinator.signProof(_:)`) deleted outright. `Proof.signatureState`, `ProofSignatureState`, `SignatureRecord`, and `SignaturePayload` are kept as-is (Codable-compatibility for historical local data, per `DECISIONS.md`'s 2026-08-09 schema-migration ruling) — they simply never transition again. Item Detail gains no replacement control; the Barnard-conformant binding model (gh#88) is the real protocol-level self-proof mechanism now, surfaced during the connect+binding interstitial, not on this screen | Adopted |
| 2026-09-22 | **Flat 2b adopted** as the design authority (beid#626/#627, [D-627](docs/decisions/issue-627-flat-2b.md)): Figma Library `189-2` for values, Screens `183-2` for layouts; Minimal v4 and the Liquid Glass-era Fixed page become historical. §0's "the code is right, fix the document" MUST is replaced by a transition clause (#628–#632) and a steady-state rule (Library = design authority for values; `Tokens.swift` = what ships; Library-vs-code mismatch is a defect to file). Product name stays beid ("SenseProof" is the designer's mistake) | Adopted — owner decision 2026-09-22 without Ken's sign-off; Ken to be informed afterwards |
| 2026-09-22 | §5 palette overturned: the ratified direction (deep ink + teal + violet; `8076f04`, §C Ken-ratification row 2026-07-10), the token table, and the one-motif-accent MUST (`79cd005`) → black/white/grays + red/amber/green semantic colors, no per-event colors (#628) | Adopted — owner decision 2026-09-22 without Ken's sign-off; Ken to be informed afterwards |
| 2026-09-22 | §8/§8a Liquid Glass overturned: the `glassEffect` MUST and Materials bullet (`79cd005`), the blur FORBIDDEN (`14ebd53`), and all of §8a including "ふんだんに" (`0d6394f`, 2026-07-22, PR #49) → no glass, materials, blur, shadows or gradients; hairlines and whitespace (#630) | Adopted — owner decision 2026-09-22 without Ken's sign-off; Ken to be informed afterwards |
| 2026-09-22 | Per-proof gradient overturned as the sanctioned artwork (§5 `79cd005`; §10 `0787306`, 2026-07-28; §14 `14ebd53`) → the Sigil, generated from observation data (#633); `proofCardGradient` is migration debt until then | Adopted — owner decision 2026-09-22 without Ken's sign-off; Ken to be informed afterwards |
| 2026-09-22 | Icons overturned: §12's SF Symbols/custom-assets policy, 32pt cap, asset pipelines and `TODO(asset)` path (`14ebd53`, `79cd005`, `b65d5c9`); §10/§11 close (X) (`88a5beb`, 2026-07-27); §13's icon-only account-button example → no icons, monospaced text controls, OS status bar only (#631) | Adopted — owner decision 2026-09-22 without Ken's sign-off; Ken to be informed afterwards |
| 2026-09-22 | Dark mode overturned: §2 rule 7, §5's adaptive-colorset MUST, §14's dark-variant, light+dark-preview and gradient-legibility MUSTs and the FORBIDDEN on forcing an appearance in production (all `14ebd53`) → single appearance; black is state, not theme (#632 picks the mechanism) | Adopted — owner decision 2026-09-22 without Ken's sign-off; Ken to be informed afterwards |
| 2026-09-22 | §6 SF Pro ramp `PROPOSAL` (`14ebd53`, never ratified) superseded by Bricolage Grotesque / DM Sans / DM Mono, bundled (#629). Recorded as a superseded proposal, not an overturned rule | Superseded proposal — owner decision 2026-09-22 |
| 2026-09-22 | Settled by the owner (relayed by the PM): (A) "Verified" only after third-party verification — #144/#240 stance stands, Flat 2b's VERIFIED strings not authorized (#636/#637/#638); (B) English-only UI, consistent with the 2026-08-21 `en`-only locale policy, String Catalog MUST unchanged; (C) SHARE is not built — the 2026-07-28 rejection stands (#631/#638) | Adopted — owner decision 2026-09-22 |
| 2026-09-23 | **Flat 2b tokens landed** (beid#628): `DS.Color` is 17 tokens named by role over 13 single-appearance primitive colorsets named after the Library variables (§4, §5); several roles may share a primitive. Of the 8 old tokens with no Flat 2b counterpart, `signalActive`, `signalWarning`, `proofSeal`, `statusCaution`, `labelOnWarning` and `labelOnSeal` were removed (tints → `actionPrimary`; text and icons → `textPrimary`; dots → `statusOn`/`statusPending`/`statusOff`), and `statusOn`/`statusOff` were mapped to `semantic/green`/`semantic/red`; `surfaceRaised` was also removed (→ `surfaceCanvas`). `Button/Primary` tone pairs: `actionPrimary`/`labelOnActionPrimary` (Tone=Primary) and `actionInverse`/`labelOnActionInverse` (Tone=Inverse). `DS.Space.pageMargin` 32 → 24, new `emptyBlockVertical`, `DS.Radius.glyph`/`emptyBlock`/`nowCard`, new row/button minimum sizes and `DS.Motion.screenTransition`. `BeidDesign`'s duplicate scales folded into `DS` (content spacing 14 → 16, card radius 18 → 16, control radius 14 → 12); only `haptic(_:)` remains in `BeidDesign` | Adopted — token naming delegated to #628 by D-627 |
| 2026-09-23 | **Flat 2b surfaces landed** (beid#630): `beidSurface` is a `surfaceCanvas` fill plus a 1px `strokeHairline` border (glass path, `Material` fallback and its `interactive:`/`fallback:` parameters removed); `BeidGlassGroup` and its 7 wrappers deleted; the glass button styles replaced (`BeidPrimaryButton` `.borderedProminent`, `BeidSecondaryButton` `.bordered`, both a `DS.Radius.control` rounded rectangle; Home's icon Scan button a `.borderedProminent` circle); all 5 `#available(iOS 26, *)` branches removed (deployment target still iOS 17); the scan-flow cover's `.regularMaterial` and the Home/Sensing insets' `.background(.bar)` → opaque `surfaceCanvas` (insets with a top `strokeHairline` rule); new `BeidEmptyBlock` (`Block/Empty`, `DS.Size.emptyBlockDash` 4 from the 2026-09-23 Figma read) replaces `BeidPanel` at the 04b and empty-day states; new lint rule `no_glass_or_material` (six custom rules). Open gaps named, not fixed: the primary button is not yet a pill (`Button/Primary` unassigned), and `.bordered` is a system tint fill, not `bg` + `line`. The Account sheet's background is `surfaceCanvas` as an interim value replacing the OS-default sheet glass; #642 takes it to `ink`. Left as is: the OS-drawn toolbar/navigation-bar glass (#631), `EventCardView`'s `.tint.opacity` badge, `DS.Artwork.proofCardGradient` (#633) | Adopted — implements the 2026-09-22 §8/§8a decision |
| 2026-09-23 | **Flat 2b type ramp landed** (beid#629): the three OFL families (Bricolage Grotesque ExtraBold, DM Sans Bold/Regular, DM Mono Medium) are bundled, and `DS.Font` becomes two tiers — `DS.Font.Library`, the 17 Library text styles as `DS.Font.Style` values, and the 8 role tokens Views use, re-pointed onto them with no call site changed (§6). `ceremonyTitle` removed (no Swift call site). Text styles: nearest-default-size per style, `.largeTitle` for all five Display styles — `UIFontMetrics` applies one constant multiplier per (text style, content size category), quantised to 1/3 pt, and that multiplier is not the style's own size ratio; measured at AX3 on iOS 26.5, `.largeTitle` is about 1.49 against `.body`'s 2.18 and `.caption2`'s 2.69, so Display/60 reaches 89.33 pt at AX3 and 102.33 pt at AX5, versus 131.0 pt and 169.0 pt on `.body`'s curve. Uppercase: the three mono *label* styles only — the mono *value* styles stay mixed-case because EIP-55 addresses carry their checksum in letter case. Tabular figures: `Display/Number 40` only. `beidTextStyle(_:)` in `Tokens.swift` applies a whole style (tracking and line height scaled with Dynamic Type, case); plain `.font(DS.Font.x)` call sites still get family/size/Dynamic Type only — a named transitional gap. Display's 100% line height is **not** applied: `lineSpacing` is additive and nonnegative and `View.lineHeight(_:)` is iOS 26+, above the iOS 17 deployment target — also a named gap. #24 (button capitalization) untouched: #629 uppercases no existing string | Adopted — text-style, uppercase-scope and tabular-figure choices delegated to #629 by §6/D-627 |
| 2026-10-15 | **Flat 2b v2 navigation** (Figma `333:73`, beid#730 / #731): §12's no-icons rule is narrowed to content. Navigation-bar and toolbar items are OS-standard — the `NavigationStack` back button, the system `.close` / `.done` items, and SF Symbol + title for screen-specific actions (Rejoin `arrow.clockwise`, Copy `doc.on.doc`, Account `person.crop.circle`) — rendered by the OS, Liquid Glass on iOS 26. The 2026-09-25 suppression of that glass (#631) is withdrawn (§8). `Bar/Nav` is not built. Content keeps no icons and no app-drawn glass, materials, blur, shadows or gradients | Adopted — owner decision 2026-10-15 (A2) |
| 2026-11-22 | §12 records the native Record event-name disclosure as an exception to uppercase DM Mono controls. | Adopted — maintainer preference for system controls |
| 2026-11-24 | **Stop alert and quiet Now after Stop** (maintainer decision [beid#892](https://github.com/levarac/beid/issues/892)): one stop action, `Look for events` gates nearby-event discovery after an explicit stop, Record explained once where first met. Adopted |
| 2026-11-24 | **Bounded live-session panels** (maintainer decision [beid#883](https://github.com/levarac/beid/issues/883)): Now and every Sensing phase use the same radius-20 ink panel on a light page. Page and system bar appearance never switch with the phase. Stop uses the light-page primary style outside scrolling content. The radar is reduced inside the panel to keep measurements readable; larger text scrolls above the fixed Stop footer. This supersedes full-screen sensing ink in §§5/14 and extends §9's Now card to Sensing. iOS-only implementation; Android's native surface is outside this assigned change. | Adopted |
| 2026-11-26 | **Single completion** ([beid#898](https://github.com/levarac/beid/issues/898)): keep the sealed ink card in frame 06, return to Now on Done, and retire the separate frame 07. Record detail retains the ID and disclosure. | Adopted — maintainer decision and deviation from the two-screen Figma flow |
| 2026-12-11 | **Shipped 1.1 differs from the screen specification on purpose** (maintainer decision): where the 1.1 app and the 1.1 screen specification disagree, the shipped behavior is the intended one. Design adjustments are made in code and recorded in this file; the specification follows later. Recorded: the Account sheet's `.large` detent and the one-step "Stop sensing?" alert (§11), no separate frame 07 after Stop, with Now carrying `View record` and `WHAT WE SEND` (§11), the Welcome subtitle "Nearby devices say hello…" (§15), `ReportDetailView` kept as the report-only fallback (§11). The organizer tile is out of scope, and the wallet set is out until 2.0. The specification's items that the app does not build are listed in §11, "Screen-specification items not in 1.1" | Adopted — maintainer decision |
| 2026-12-11 | **Record created mark** (maintainer decision): once the first device is heard and the session's Record is stored, Now and Sensing details say "RECORD CREATED" and that anything more adds to it, so a person who sees only one device knows the Record already exists and that stopping is fine. The claim stops at devices having observed each other; it does not change with the count and has no goal or progress. The gate is `SensingCoordinator.currentRecordIsStored` (persisted Record, not the recording phase). Now gains one `checkmark.circle.fill` row (a second narrow exception to §12's no-icons rule, with an opacity-only entrance and none under Reduce Motion); Sensing details are text only. The instruction "Stay nearby. Keep the app open." becomes "You can stop or keep sensing." once the Record exists, with its reason sentence unchanged. The accessibility rule in §13 that quoted a cumulative recording sentence for VoiceOver is trimmed to its principle: the sentence was not in the code and used words §15 forbids | Adopted — maintainer decision |
| 2026-12-14 | **By-event row at iPad accessibility sizes**: stack the Sigil above the full-width event title, followed by the session caption and action. Keep the regular-size layout and the iPhone row unchanged. **Superseded (2026-12-23, beid#1153):** the row's available width and text size choose the arrangement on every device | Adopted |
| 2026-12-23 | **Welcome and Bluetooth denied on iPad** (beid#1161): in a regular-width window where the text and the button fit without scrolling, they stand together as one centered group with at most 48 points between the last text and the button; otherwise (short windows, large text) the button stays fixed at the bottom edge and the text scrolls above it. Compact windows are unchanged. This supersedes §11's "pinned at every width" wording for these two screens (Sheets and state screens, #894) and §7's bottom-edge rule at regular width. No new token. | Adopted |
| 2026-12-23 | **Records on iPad shows what is open** (beid#1153): the open row is marked in both groupings, an empty Records shows one message, and By event rows drop the record count, which is always 1 in 1.1, gain vertical space and choose their arrangement by width and text size (§11). No new color | Adopted |
| 2026-12-23 | **Records opens the newest Record beside the list** (beid#1158): in regular width the first Record in the list, or its event in By event, is open from the start; what the person opened or closed comes first (§7, §11). Supersedes the #894 rule in §7 and the §11 table that Records never selects the newest Record by itself. Compact width still starts with the list | Adopted |
| 2026-12-23 | **Now is one centered group in a wide window** (beid#1159): in regular width, except at accessibility text sizes, all of Now's states are one group of at most 600 points in the middle of the screen, with left-aligned text (§11). The heading uses `display60` in regular width at every text size. **Supersedes** Now's leading column of at most 960 points, and 600 after Stop, from beid#894 in regular width. Two columns were considered and dropped: first-time visitors need one line to read from top to bottom, and the sensing screen is centered too | Adopted |
| 2026-12-23 | **Sensing panel in two sizes** (beid#1160): with at least 744 points of width and 700 points of height above Stop, the live panel is 696 points wide with a 312-point radar and 52-point numbers; text in it is at least 11 points in every regular-width window (§11). For the live Sensing panel this supersedes the 600-point column, and for its large size the 240-point radar of the 2026-11-24 row "Bounded live-session panels". Compact width is unchanged | Adopted |
| 2026-12-23 | **A started venue broadcast covers a wide window** (beid#1162): the event, the remaining time or the problem, the Bluetooth state and Stop broadcasting fill the screen in existing Display styles (§11). Setting up stays in the sheet, and compact windows keep it throughout. Supersedes the #1043 rule that Venue broadcast stays inside the form sheet on iPad while it broadcasts. No new token | Adopted |
| 2026-12-13 | **Show terminally stopped submissions in Records** (beid#899): a Record tile or grouped row uses a neutral text marker with the distinct stopped report count. Record detail states how many of its reports stopped and that the Record remains on the device, alongside any permission-waiting status. Unavailable status is not treated as zero. This changes no Now content, receipt fallback, or color, and implies no operator rejection or retry action | Adopted — maintainer decision |
| 2026-12-15 | English button labels use sentence case (§15). This replaces the September 15 Title Case decision ([#24](https://github.com/levarac/beid/issues/24)). In-content text controls retain their uppercase styling (§12). | Ratified |
| 2026-12-24 | **Android keeps the screen on during a session** (beid#975): from joining until Stop the screen does not turn off by itself, because Android may stop sensing without it. The venue screen does so while a broadcast runs or is about to resume by itself, and it stops the radio when it is hidden (beid#1263). iOS goes on sensing in the background and lets the screen turn off. This ends when Android has a foreground service | Adopted |
| 2026-12-25 | **The opening of a session ends on its own (iOS)** (maintainer decision): 30 seconds after joining, the Sensing screen changes to "Record saved" if the session's Record is stored, and Done returns to Now while sensing goes on. Before, the screen looked the same until Stop, so nothing told a person that they could stop watching. Only the display changes: detection, the five-minute signing windows and submissions are untouched. A Record that comes late is shown for 8 seconds first, and without a Record the screen says "No devices nearby yet" and does not finish. The rule against threshold-based transitions stays for everything else, and the opening shows no count, goal or time left (§9, §11, Now guidance exception) | Adopted — maintainer decision |
| 2026-12-25 | **The opening draws devices being pulled onto rings (iOS)** (maintainer decision): the still radar of the opening is replaced by a field in which a device drifts at the rim, is pulled in along a spiral after it was heard for two seconds, and gets a dot on a new ring every ten seconds. A device heard for less time follows when its ring closes and stays hollow; a closed ring stops turning. Green marks the stored Record, not a fifth device, and the dark page turns light when the opening ends. The picture is not the Record's Sigil, which keeps one ring for each five-minute window (§9, §11) | Adopted — maintainer decision |

**iOS note on the Record created mark (2026-12-27).** This amends the decision of
2026-12-11 and the button named in the first decision of 2026-12-25. The live Sensing
details now say "RECORD SAVED" once the Record is stored. The button at the
end of the opening is now `Keep sensing`. It returns to Now, which shows
"RECORD SAVED" and offers `Stop sensing` while sensing continues (see "Now
guidance exception").

### D. Deprecated patterns

> **Platform scope:** iOS-specific mechanism — Android counterpart named.
> The underlying prohibitions (no default-blue tint, no oversized
> decorative symbols, no fixed-size fonts, no raw padding, no ad hoc hue
> math) are platform-neutral; each named API is iOS's.

Patterns new code must not introduce: `.tint(.blue)` as brand accent,
oversized decorative SF Symbols, `.font(.system(size:))` in Views, raw
padding literals, and `Color(hue:)` outside the designated artwork
generator.

*Flat 2b annotation (2026-09-22,
[D-627](docs/decisions/issue-627-flat-2b.md)): under Flat 2b new code also
must not introduce SF Symbols or icons outside the exceptions in §§12 and
17, glass/material/blur/shadow/gradient (§8), per-event hues (§5), or a
forced dark variant (§14). Do not extend the artwork generator.* *Flat 2b v2 (2026-10-15, beid#730): the SF Symbol prohibition
excludes navigation-bar and toolbar items, which use the OS-standard items
and the symbols §12 names; new code must not suppress the OS's bar glass.*

**[Android counterpart: a default Material3 blue as brand accent (verified
not present — `Theme.kt` wires `actionPrimary` explicitly, §5); oversized
decorative `Icon`/`ImageVector` beyond 32dp (§12); `fontSize = N.sp`
literals in Views (§2, §6); raw `Dp`/`sp` padding literals outside
`ui/theme/` (§2 rule 3); `Color(hue = ...)` math outside a designated
artwork generator — moot today since no such generator exists on Android
(§5).]**

### Now guidance exception (iOS, #930)

On Now, the state card may be filled with a semantic color: green for a
saved Record, amber when the person's attention is needed (signal lost,
nothing found after 30 seconds), and red while Bluetooth is off; recording
stays an ink fill, and listening and joining stay outlined. All text and
symbols on a semantic fill use `textPrimary` (ink on green 9.72:1, on amber
9.56:1, on red 5.77:1); `bg` and `textSecondary` are not used on these
fills. The state headline, the status label and the status symbol name the
state in every case, so the fill is never the only signal. This exception
applies to the Now state card only; §5's indicator-only rule binds every
other screen. Contrast is WCAG relative luminance; ink on white and white on
ink exceed AA. Status symbols and words accompany color. These small SF
Symbols and the Sensing details chevron (§12) are narrow Now exceptions
to the no-icons rule. They are hidden from accessibility in favor of the
adjacent text.

Per state: listening has a dashed gray outline and no fill; a verified
candidate and joining have a solid ink outline and no fill; sensing has an
ink fill; signal loss and the 30-second code fallback have an amber fill;
a saved Record has a green fill; Bluetooth off has a red fill. Filled cards
have no outline. Cards grow with their content, so Accessibility sizes wrap
instead of clipping.

Record created. Once the session's Record is stored on this device
(`SensingCoordinator.currentRecordIsStored`: the current Record ID is
persisted in `ProofStore`; the recording phase alone does not qualify, and a
Record held only in memory after a failed save does not qualify), the live
panel on Now shows one row between the event name and the metrics. Before
the opening ends, the row shows a
`checkmark.circle.fill` symbol (hidden from accessibility), "RECORD CREATED"
in `labelMono11`, then "Anything more adds to it." in `body13`. This is a
narrow Now exception to §12's no-icons rule, for this one symbol. The
row states that the Record exists and never changes with the device count; it
has no goal, threshold or progress. VoiceOver reads it as one element:
"Record created. Devices heard from now on are added to it." Its entrance is
one opacity fade (`DS.Motion.standard`), and there is no animation under
Reduce Motion; there is no scale, repeat, haptic or sound. Sensing details
show the same fact as text only, "RECORD SAVED"
(`labelMono10`, or `labelMono11` in a regular-width window), in the facts
pane where the waiting caption sits, with no icon. Once the opening has ended
(§11, Sensing detail), the same row on Now reads "RECORD SAVED" and "Still
sensing. Keep beid open to keep adding nearby devices.", and `Stop sensing`
stands below the instruction. While Bluetooth is off, the row reads "RECORD
SAVED" alone and the instruction and `Stop sensing` are hidden.

While sensing runs, Now says "Stay nearby. Keep the app open." before the
Record is stored and "You can stop or keep sensing." once it is, and Sensing
details adds the second line above its guidance to keep the app open nearby.
Before the first device is heard, that guidance says that sensing starts when
beid hears one. A lost signal, an event just found and a pause have their own
text or none on Now. The texts wrap
(`fixedSize` vertically), and the Now card and Sensing details stay
reachable by scrolling at the largest Dynamic Type sizes.

Android follows this exception, except for these differences:

- Bluetooth off keeps ink text beside a small red dot (§5), with FIX and OPEN
  SETTINGS, instead of the red card.
- The card outline is drawn 1 dp further in than on iOS.
- The live metrics stack from 150% text size, and below that whenever they do
  not fit in one row.
- "What we send" has no Android screen yet, so no state links to it.
- "Sensing continues" waits for beid#975.
- Android has no opening of a session (§11), so the Record row on Now stays
  "RECORD CREATED" with "Anything more adds to it.", and Now has no "Stop
  sensing" control. Sensing details already say "RECORD SAVED" for the same
  Record, so the two pages use different words until beid#1312.
- Android has no signal that an event's period has ended, so no card says "This
  event is no longer available."

The state headline is separate from the navigation title. Sensing keeps the
name inside its card so all states use a consistent state headline. Signal
loss is a resumable native phase (`resumeSensing()`), but only demo code
and DEBUG capture arguments set it: real signal-loss detection does not
exist, so a Release build never enters it
(`ios/Beid/Sensing/SensingCoordinator.swift:3310` and `:5795`; demo mode is
hard-wired off in Release, `:1439-1442`). Unlike the Figma examples, it
shows no mutual count, threshold, fabricated fraction, progress bar, or
sealed-phone instruction. The code action is available from the start
of the listening interval and becomes prominent at 30 seconds.
Existing event selection, additional candidate ordering, Record navigation,
and post-stop discovery hold remain in place. A missing or unsigned Record
never receives the green sealed state in production. The opt-in UI-test
capture fixture seeds a presentation-only saved Record and does not exercise
signing or stop. Candidate data stays in a separate card, and the demo keeps
its explicit Join action.
Recording shows the count of timestamped identified devices heard in the
last five minutes when that source is available, alongside the shared
cumulative device count. Signal loss shows the frozen phase count instead of
letting a live five-minute count decay while the phase is paused.

The v2 Now review keeps one filled green card for a saved and signed Record,
with the event name and a small stopped status; the next sentence, two
equal-height actions and a `WHAT WE SEND` link follow it. The unsigned or
missing-Record stop presentation remains separate: the quiet "Sensing
stopped" state described in §11 (Sensing detail). Bluetooth-off guidance has
one Settings action. A joinable event uses its existing candidate card
without a second listening strip; the fallback uses a search symbol and its
own status text. Signal loss (an amber
fill since #916) directs the person through Sensing details to Try again;
the phase does not resume merely because a signal returns. Sensing metric
labels use white on ink for small-text contrast, signal loss labels use ink on
amber, and their numeric values share the label's style. The normal navigation
title remains: removing it would require changing the existing large-to-inline
navigation identity and accessibility checks, beyond the small Now-only
adjustment requested here. Superseded: the v4 entries below hide this title
and drop the Bluetooth-off Settings action.

The v3 event cards show the event name, available registration dates and a
separate full-width Join button for each candidate. Card content does not join;
unavailable candidates keep a disabled action and a plain-language status.
Internal registry labels are omitted. Signal loss names the destination and
retry on its details button; the 30-second fallback says it is still listening.

- 2026-12-01 Now v4: hide the Now navigation-bar title while retaining the account control and a consistent inline bar; Ken’s v3 review found the title duplicated each state headline.
- 2026-12-01 Now v4: show a buttonless Bluetooth-off row directly below Bluetooth-dependent state headlines; Ken’s v3 review and the existing launch screen favor retaining context without duplicating recovery UI.
- The listening and code-entry strips keep the status and elapsed time in a row when both fit.
  When they need more room, the status wraps and the timer follows below it.
- 2026-12-10 Now #916: fill the state card with amber (signal loss, 30-second code fallback) and red (Bluetooth off) alongside the green saved state; the 2pt outlines and the 12% amber row could not be told apart from a distance, and venue staff need to read the state across a room. Ink text on every semantic fill; Android is a separate owner's scope.
- 2026-12-13 Now #930: during standby with Bluetooth off, label the waiting headline "Listening paused." so it reflects that discovery has paused; retain the Bluetooth warning and the separate "Not found yet." and "Event found." states.
- 2026-12-23 Venue broadcast: when a running broadcast stops only because the event record could not be reached, the screen says that it stopped and that beid checks again every 30 seconds. It offers Check again above Stop broadcasting, also shows Stop broadcasting while a check runs or a newer pack is fetched, and keeps the device awake as it does during a broadcast. A started broadcast whose pack is valid again only later shows the same buttons and says when it continues.
