# Can the join screen's checks run on Linux without iOS?

Issue: levarac/beid#1331. Base: `3137556ea47c996a82bb83074a28b63a8878ca1f`.

## Status

Four frameworks were compared by reading their source. Then the most promising one, Skip, was built and run on Linux with the production `EventCodeEntryView`.

**The iOS side is not measured yet.** Until the same mutations have run on a simulator, nothing in this folder supports moving a check off the Mac.

## Findings so far

1. The production join screen builds and runs on Linux with Skip, without a Mac and without a network once the downloads are there. 9 lines of `EventCodeEntryView.swift` have to change for that.
2. 22 tests cover the 14 cases. They found 16 of the 18 mutations. The [results](#results) say why the other two were missed.
3. One run took 66 seconds on 4 cores, with everything downloaded and the libraries of Skip already compiled.
4. The tests were written after the mutations and by the same author, so 16 of 18 shows what this method *can* see. It is not a rate to expect for unknown defects.
5. Skip turns SwiftUI into Jetpack Compose. A pass shows that the app's own conditions and state changes work after translation. It does not show how SwiftUI focuses, lays out or presents anything.
6. The API table below was too optimistic. It listed 3 missing APIs, and the build found more: see [what had to change](#what-had-to-change-for-skip).
7. OpenSwiftUI declares 35 of 46 APIs but has no `ScrollView`, `sheet`, `navigationDestination` or `onSubmit`. Its own notes say that text has no size on Linux and that no Linux UI integration exists. SwiftOpenUI (25 of 46) and Tokamak (16 of 46) would need most of the screen rewritten or stubbed. None of the three was built.

## Candidates

| | Commit | License | Last commit | Commits since 2026-06-28 | Linux, by its own documentation |
| --- | --- | --- | --- | --- | --- |
| [OpenSwiftUI](https://github.com/OpenSwiftUIProject/OpenSwiftUI) | `2dd4001af4f06f603495866b1bd52f851904becc` (0.27.0 + 17) | MIT | 2026-12-26 | 382, nearly all by one person | Builds and tests with a stdout renderer. No UI integration. |
| [Tokamak](https://github.com/TokamakUI/Tokamak) | `e0d8e9db462938610337327ade58161aa3b698ac` (0.11.1 + 1) | Apache-2.0 | 2023-02-04 | 0 | Swift 5.6 on Ubuntu 18.04 and 20.04. |
| [Skip](https://github.com/skiptools/skip) | `43e365b140c163f4b78d8ce8dd4538eb9ccb9cfb` (1.9.29) | Apache-2.0 | 2026-12-24 | 211 | "Preliminary": framework projects can be built and tested, apps need macOS. |
| [SkipUI](https://github.com/skiptools/skip-ui) | `9217a8db4d1ed9647f919ceb3dac8303b252ff72` (1.69.10 + 1) | Apache-2.0 | 2026-12-28 | 362 | Used by Skip. Its tests can run on Robolectric. |
| [SwiftOpenUI](https://github.com/codelynx/SwiftOpenUI) | `128c53ff6a4b319e0e3def3cb2d06bcc4f223bbe` (no tags) | MIT | 2026-12-18 | 950, nearly all by one person | GTK4 backend, "Stable". |

The browser preview for SwiftUI that OpenAI announced on 2026-12-28 is not a candidate. How it works inside is not published as far as this work could tell.

## API coverage

`declared` means that a public declaration exists for Linux. It does not mean that the call type-checks or behaves like SwiftUI. `unavailable` and `absent` cannot compile. `apple-only` sits behind a condition for Apple platforms.

| API | OpenSwiftUI | Tokamak | SkipUI | SwiftOpenUI |
| --- | --- | --- | --- | --- |
| `ScrollView` | absent | declared | declared | declared |
| `VStack / HStack / ZStack` | declared | declared | declared | declared |
| `Text(LocalizedStringKey)` | declared | absent | declared | absent |
| `Text(verbatim:)` | declared | declared | declared | absent |
| `Text(LocalizedStringResource)` | apple-only | absent | declared | absent |
| `TextField` | declared | declared | declared | declared |
| `TextField(prompt:)` | declared | absent | declared | absent |
| `Button` | declared | declared | declared | declared |
| `Button(role:)` | absent | absent | declared | absent |
| `Circle / Rectangle / Capsule` | declared | declared | declared | declared |
| `@State` | declared | declared | declared | declared |
| `@StateObject` | declared | declared | declared | declared |
| `@EnvironmentObject` | declared | declared | declared | declared |
| `@Environment(\.dismiss)` | declared | absent | declared | declared |
| `@Environment(\.horizontalSizeClass)` | declared | absent | declared | absent |
| `@FocusState` | declared | absent | declared | declared |
| `@ScaledMetric` | declared | absent | declared | absent |
| `ViewModifier` | declared | declared | declared | declared |
| `accessibilityIdentifier` | absent | absent | declared | declared |
| `accessibilityLabel(Text)` | absent | absent | declared | absent |
| `accessibilityHidden` | declared | absent | declared | absent |
| `onAppear / onDisappear` | declared | declared | declared | declared |
| `onChange(of:) with old and new` | declared | absent | declared | declared |
| `onSubmit` | absent | absent | declared | declared |
| `submitLabel` | declared | absent | declared | absent |
| `focused` | declared | absent | declared | declared |
| `disabled` | declared | absent | declared | declared |
| `sheet(isPresented:)` | absent | absent | declared | declared |
| `navigationDestination(isPresented:)` | absent | absent | declared | absent |
| `scrollDismissesKeyboard` | absent | absent | declared | absent |
| `textInputAutocapitalization` | apple-only | absent | declared | absent |
| `autocorrectionDisabled` | declared | absent | declared | absent |
| `buttonStyle` | declared | declared | declared | declared |
| `buttonBorderShape` | declared | absent | unavailable | absent |
| `contentShape` | declared | absent | unavailable | absent |
| `allowsHitTesting` | declared | absent | declared | absent |
| `ignoresSafeArea` | declared | absent | declared | declared |
| `fixedSize` | declared | absent | declared | declared |
| `foregroundStyle` | declared | declared | declared | declared |
| `tint` | declared | absent | declared | absent |
| `overlay` | declared | declared | declared | declared |
| `Font.custom(relativeTo:)` | declared | declared | declared | absent |
| `tracking` | declared | declared | declared | absent |
| `lineSpacing` | declared | absent | declared | declared |
| `lineHeight` | absent | absent | unavailable | absent |
| `textCase` | declared | absent | declared | declared |

The APIs that Skip lacks, and where the screen uses them:

- `contentShape`: `EventCodeEntryView.swift:278` (PASTE) and `DesignSystem.swift:322` (primary button)
- `buttonBorderShape`: `DesignSystem.swift:338` (secondary button)
- `lineHeight`: `DesignSystem/Tokens.swift:611` (title)

## What had to change for Skip

[`skip/prepare.py`](skip/prepare.py) copies the production files at build time and applies [`skip/edits.json`](skip/edits.json). Nothing is copied by hand, and the app itself does not change. An edit that no longer fits stops the run.

| Production file | Lines used | Changed lines |
| --- | --- | --- |
| `Views/EventCodeEntryView.swift` | 560 of 732, the rest is `#if DEBUG` | 9 |
| `DesignSystem/Tokens.swift` | 613 of 616 | 28, of which 17 are one rule for color names |
| `DesignSystem.swift` | 81 of 731: both buttons and the haptics | 2 |
| `DesignSystem/BeidAdaptiveContent.swift` | 27 of 103: `BeidAdaptiveContent` | 0 |
| `Navigation/RootView.swift` | 41 of 333: `JoinObservationChoice` and its modifier | 1 added |
| `Models/EventCodeJoinError.swift` | all 21 | 0 |
| `shared/` `EventCode.kt`, `SuggestedEvents.kt` | all 86 | 0 |

Why lines change:

- Missing in SkipUI or Skip: `contentShape`, `buttonBorderShape`, `lineHeight`, `Font.monospacedDigit`, `UIFont`, system background colors, `magnitude`, `truncatingRemainder`, the color symbols that Xcode generates, and `ObjectIdentifier` outside Skip's own library.
- Valid Swift that becomes invalid Kotlin: an implicit member such as `.joinFailed` in a ternary, `0` for a `CGFloat`, a string literal returned as an optional `LocalizedStringKey`, a literal for a `LocalizedStringResource`, and a reference to an overloaded function.

So ordinary changes to the screen will sometimes stop this build although the app is right. How often is not known.

## Boundaries

What has to be replaced around the view, on any candidate:

| Needed by the view | Replacement |
| --- | --- |
| `AppCoordinator`, `SensingCoordinator` | A stand-in with the join methods, the sending permission and a held lookup. It must count lookups. |
| `BeidSharedKit.event` | The real rules. The Skip package compiles the Kotlin files of `shared/` as they are. Any other candidate needs a second implementation in Swift, which `AGENTS.md` does not want. |
| `UIPasteboard`, `UIAccessibility`, haptics, `notify` | Empty stand-ins. SkipUI has its own `UIPasteboard` and haptics. |
| `UIFont`, `UIColor` in `Tokens.swift` | Fixed values. Line spacing is then not checked. |
| `sheet` with the sending question | The real `FirstUploadNoticeView` pulls in more views, so a stand-in with its two answers is used. |
| `AppCoordinator.joinEvent…` | The stand-in keeps the rule that a newer attempt or a cancellation supersedes an older one. |

## Cases and mutations

- [`cases.json`](cases.json): 14 cases with literal expected values, and the iOS tests that cover each. Where the app cannot produce the state itself, the case says `injected failure`: the lookup never returns `joinFailed` for a code that is not empty, and the DEBUG fixture at the end of `EventCodeEntryView.swift` forces it.
- [`mutations.json`](mutations.json): 18 mutations of the production view. Ten undo or break something from a named commit. The other eight break lines that are older than the available history, so no pull request is claimed for them.

Reading the iOS tests already points at two possible misses there. They are predictions, not results:

- M11, the error stays while typing: the UI test looks only after the second submit, and that clears the error by another path.
- M18, the light example text: no listed case covers it, because the accessibility tree has no color.

## Reproduce

### Skip on Linux

Needs Docker and Python 3. Versions: Swift 6.4.4, Skip 1.9.29, SkipUI 1.69.10, Gradle 9.5.0, Java 21, Android platform 37.1.

```sh
W=$HOME/beid-skip; mkdir -p $W
# 1. Put Gradle 9.5.0 in $W/gradle, and an Android SDK in $W/android-sdk with
#    "platforms;android-37.1" and "build-tools;36.0.0". Accepting the SDK licence is up to you.
# 2. Once, with a network:
docs/research/linux-swiftui/skip/setup.sh $W
# 3. Any number of times, without one:
docs/research/linux-swiftui/skip/check.sh $W
# 4. All mutations:
python3 docs/research/linux-swiftui/measure.py --out build/linux-swiftui/skip.json \
  --pass-text "22 tests, 0 failed" -- docs/research/linux-swiftui/skip/check.sh $W
```

`check.sh` exits with 1 when a test failed and with 3 when the package did not build. Only the first is a detection.

Maven Central can answer 429 when many builds share an address. A Gradle init script in `$W/gradle-home/init.d` that puts a mirror first solved that here.

### Without a build

```sh
# API table. Clone each candidate at the commit above first.
python3 -I docs/research/linux-swiftui/api_inventory.py \
  OpenSwiftUI=../oss/OpenSwiftUI/Sources Tokamak=../oss/Tokamak/Sources \
  SkipUI=../oss/skip-ui/Sources SwiftOpenUI=../oss/SwiftOpenUI/Sources/SwiftOpenUI

# Do all mutations still fit the source?
python3 docs/research/linux-swiftui/measure.py --check
```

`measure.py` was also run with a stand-in command: it applied three mutations, told a failing command from a passing one, stopped on a missing `--pass-text`, and left the source file unchanged.

## Measuring on a Mac

Not run yet. Use a separate worktree at the base commit and a simulator that nobody else uses.

```sh
export DEVELOPER_DIR=/Applications/Xcode.app/Contents/Developer
python3 docs/research/linux-swiftui/measure.py --out build/linux-swiftui/ios.json -- \
  python3 scripts/run_local_tests.py ios --udid <SIMULATOR_UDID> --erase-simulator \
  --only-testing BeidTests/EventCodeJoinTests \
  --only-testing BeidUITests/EventMembershipUITests
```

1. Run it once with `--only M01`. If the unmutated run fails, stop and fix that first: no mutation result counts without it.
2. Read the number of tests in `build/linux-swiftui/ios-logs/unmutated-first.log` and pass that line with `--pass-text` in the full run, so that a run without tests cannot pass.
3. Run all mutations. Keep both whole classes. Do not choose tests per mutation, because that hides misses.
4. For each failed run, note the test that failed. A build error or a simulator that did not start is not a detection. Repeat that mutation.
5. Record the time of the first build separately from the later ones, and the machine, Xcode and iOS versions.

Plan for hours. `scripts/ios-ui-durations.json` has times for 10 of the 23 tests in `EventMembershipUITests`, and they add up to 791 seconds per run before any build. There are 20 runs.

## Results

Linux, measured 2026-12-29 in a container with 4 cores and 15 GB of memory, without a network. Every run is in [`results-linux.json`](results-linux.json).

| | Linux (Skip) | iOS simulator |
| --- | --- | --- |
| Production lines changed in the screen itself | 9 of 560 | 0 |
| Tests without a mutation | 22 of 22 pass, in 6 of 6 runs | not measured |
| Mutations detected, of 18 | 16 | not measured |
| Setup, once | 4 min 15 s and 2.9 GB, plus the base image, the Android SDK and Gradle | not measured |
| One run, nothing else running | 66 s: 14 s translate, 16 s compile, 35 s test | not measured |
| One run with a mutation, two at a time | median 99 s, from 98 to 117 s | not measured |

The two Gradle steps start a new JVM each time. One warm process would be faster, and that was not tried.

| Mutation | What it breaks | Detected | Failing tests |
| --- | --- | --- | --- |
| M01 | The scan route no longer offers the suggested event | yes | `c12_scanFlowReadsOnce` |
| M02 | The suggestion shows even when no event is running | yes | `c01_freshScreen`, `c10_nothingAfterTheEventEnded`, `c10_nothingFromAnEmptyList`, `c10_nothingFromAnHtmlPage`, `c11_aSuggestedEventThatEndsOnScreen` |
| M03 | The suggested-event button stays enabled during a lookup | yes | `c09_aSuggestedEventJoinsOnce` |
| M04 | The button stays after its event has ended | yes | `c11_aSuggestedEventThatEndsOnScreen` |
| M05 | The field does not show the suggested code | yes | `c09_aSuggestedEventJoinsOnce` |
| M06 | The keyboard opens over a running event | yes | `c13a_aRunningEventLeavesTheKeyboardClosed` |
| M07 | A join does not cancel the wait for the keyboard | yes | `c13c_aJoinEndsTheWait` |
| M08 | The lookup starts without the sending question | yes | `c08_theSendingQuestionComesBeforeTheLookup`, `c13c_aJoinEndsTheWait` |
| M09 | Join event stays enabled during a lookup | yes | `c03_pendingLookupLocksTheForm` |
| M10 | The two error headings are swapped | yes | `c02_emptyCode`, `c04_failureIsShownAndTheFormUnlocks` |
| M11 | The error stays while the person types a new code | yes | `c05_typingClearsTheError` |
| M12 | The form stays locked after a failure | yes | `c04_failureIsShownAndTheFormUnlocks`, `c05_typingClearsTheError` |
| M13 | An abandoned lookup still writes its result | **no** | - |
| M14 | The scan route keeps code entry open after a join | yes | `c07_successClosesTheScanRoute` |
| M15 | The explanation is cut to one line | yes | `c14_largestTextSize` |
| M16 | The field no longer grows with the text | yes | `c14_largestTextSize` |
| M17 | The form has a fixed width that is wider than a narrow phone | yes | `c14_largestTextSize` |
| M18 | The example text in the field goes back to the system's light color | **no** | - |

Every detection is a failed test, not a failed build. The two misses:

- M13: when a lookup is abandoned, the coordinator already answers "superseded", so the removed check has no effect that a person could see. This follows from the code, and the stand-in for the coordinator has the same rule. iOS will probably miss it too.
- M18: the color of the example text. No case looks at colors.

What the tests do less strictly than [`cases.json`](cases.json) asks: C03 taps the button twice but does not submit through the handler, C04 to C06 end the lookup in the stand-in and not in the DEBUG fixture, and C14 does not look for the error heading by scrolling. M15 to M17 were found by C14, with Android's text sizes. That says nothing about whether the text fits on an iPhone.

## What could move, if the iOS numbers support it

Nothing yet. The candidates are the cases about conditions and state: C01 to C12. C13 can only be checked for focus, not for the keyboard. C14 has to stay on iOS, because text is measured differently. Bluetooth, keys, permissions, sheets, VoiceOver and anything else that belongs to iOS also stays there.

A first step in CI would be an extra Ubuntu job that is not required and reports next to the Mac check. It would replace nothing until it has found every mutation that iOS finds over a series of real pull requests. In that time it would also show how often an ordinary change to the screen stops the translation, which is the main running cost.

Before a job like that, someone should also decide about the supply chain: the `skip` tool comes as a prebuilt program from its GitHub release (SwiftPM checks its checksum), and 3 source files of SkipUI name MPL-2.0 in their header although the project is Apache-2.0. The result is only used in tests and never ships.

## A simpler way for part of this

Part of what the mutations break is not a view. `EventCodeSuggestion` decides whether an event is offered and whether the keyboard opens, and the submit steps decide when the form is locked. iPhone and Android should give the same answers there, so by the ownership rule in `AGENTS.md` those decisions could move to `shared/`. Its tests already run on Ubuntu in every pull request that touches it, with no SwiftUI replacement. That is a separate change and is not part of this research.
