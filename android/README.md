# beid — native Android

The native beid Android app uses Kotlin and Jetpack Compose with the
[levarac/barnard](https://github.com/levarac/barnard) BLE SDK. It includes
Welcome, Bluetooth permission/denied/off guidance, collection home, event
participation, Account, manual event-code entry, Records (including an event
group), record detail, a daily summary, and a separate venue broadcast
activity. The native navigation and platform effects differ from
iOS; shared code owns the decisions both apps must agree on.

## Build & run

For local macOS builds, resolve a supported JDK through the repository helper.
It accepts a supported `KMP_JAVA_HOME`, then tries Android Studio JBR 21
(commonly `/Applications/Android Studio.app/Contents/jbr/Contents/Home`),
Homebrew JDK 17, and macOS's Java 17 resolver. AGP 8.11.1 fails under the
ambient system Java 25 with an opaque `BUILD FAILED … What went wrong:
25.0.3` error (no stack trace), so do not rely on the shell default:

```sh
# Start in the repository root.
cd android
JAVA_HOME="$(../scripts/resolve_kmp_java_home.sh)" \
  ./gradlew assembleDebug
```

CI selects its pinned JDK 17 separately. Do not change the repository's
Gradle configuration merely to accommodate an unsupported ambient JDK.

For local test runs, use the repository wrapper from the repository root to
keep routine Gradle noise out of the terminal while retaining the complete
log:

```sh
python3 scripts/run_local_tests.py android \
  :shared:testAndroidHostTest \
  :app:testDebugUnitTest
```

Pass fully qualified Gradle tasks. The wrapper resolves the supported JDK,
prints each requested task outcome and fresh JUnit counts, and saves the full
combined output under `build/local-test-runs/`. A `NO-SOURCE` task or missing,
stale, or malformed JUnit evidence is printed as `EVIDENCE WARNING`; do not
call that run GREEN even when Gradle returned exit 0. If Gradle fails, the
complete raw output and stack trace are printed and Gradle's exit code is
preserved. The wrapper reduces output only—it does not justify replacing the
full covering suite with a focused task.

Gradle also needs to know where the Android SDK is. A fresh checkout has
neither `ANDROID_HOME`/`ANDROID_SDK_ROOT` set nor an `android/local.properties`,
so every task that touches the Android plugin — including
`:app:testDebugUnitTest` and `:shared:testAndroidHostTest` — fails before
running any test code with `SDK location not found`. Set `ANDROID_HOME` for
each command (a Homebrew `android-commandlinetools` install or Android Studio's
bundled SDK both work). `sdk.dir` in `android/local.properties` works too, but
git ignores that file, so the next worktree fails in the same way.

**This is a local-only step. CI never hits it** — GitHub-hosted
`ubuntu-latest` runners ship a preinstalled Android SDK with `ANDROID_HOME`
already set. A local `SDK location not found` therefore says nothing about
the state of the PR CI lane.

APK lands at `app/build/outputs/apk/debug/app-debug.apk`. To run it:

```sh
# Start in android/.
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell am start -n org.levarac.beid/.MainActivity
```

### Read-only UI scenarios

Debug builds accept an optional intent extra equivalent to iOS's
`-beid-demo-scenario <name>` launch argument:

```sh
adb shell am start -n org.levarac.beid/.MainActivity \
  --es beid-demo-scenario crowdSurge
```

The exact identifiers are `zeroPeersForever`, `crowdSurge`,
`longDisplayNames`, `unidentifiedHeavy`, `signalLostMidway`, and
`appReviewGolden`. A missing or unknown value uses the ordinary real-BLE
application root. Release builds ignore the extra and also use real BLE.

Compose previews inject the same named snapshots directly; see
`scenario/ScenarioPreviews.kt` for representative Event Join and Records
previews. Scenario snapshots contain only screen state and read-only record
rows. The scenario branch does not construct `EventJoinCoordinator`,
`ProofRecordStore`, a signing implementation, ledger machinery, or a
submission path, so fixture data has no writable production input.

## Barnard SDK dependency

beid consumes [levarac/barnard](https://github.com/levarac/barnard) from
Maven Central with the exact coordinate
`implementation("org.levarac:barnard:0.10.0")`. Both the Android application
and the SDK therefore resolve from published, reproducible artifacts; no
submodule or Gradle composite build is required. Verified 2026-12-23 against
`app/build.gradle.kts`. The build file is the authority for the pinned
version; this README explains that dependency.

The SDK includes the signing backend work introduced in the 0.6.0 series:
Android uses Bouncy Castle `bcprov-jdk15to18` (1.81 in the 0.10.0 artifact),
while the Apple SDK uses the vendored libsecp256k1 backend. Both follow the
[Barnard secp256k1 ECDSA profile](https://github.com/levarac/barnard/blob/v0.10.0/specs/158-secp256k1-ecdsa-profile/spec.md),
including canonical low-S signatures and the specified recovery-id rules.
Do not duplicate that cryptographic policy in the host app.

Version 0.10.0 also exposes the public
[B005 v2 envelope encoder](https://github.com/levarac/barnard/blob/v0.10.0/packages/android/barnard/src/main/kotlin/org/levarac/barnard/BarnardB005EnvelopeV2.kt):
`BarnardB005EnvelopeV2.encodeUnsignedEnvelope` assembles and checks the supplied
signed fields, and `encodeContainer` wraps an envelope for transmission. These
SDK APIs do not by themselves establish that an Android venue-device UI is
implemented.

`settings.gradle.kts` provides `mavenCentral()` through
`dependencyResolutionManagement.repositories`. To update the SDK, change the
version in `app/build.gradle.kts`, then verify Central resolution and
compilation from `android/` with the same resolver-backed JDK selection:

```sh
# Start in android/.
JAVA_HOME="$(../scripts/resolve_kmp_java_home.sh)" \
  ./gradlew :app:assembleDebug
```

## Design-system theme

`ui/theme/{Color,Type,Spacing,Theme}.kt` port DESIGN.md's token values into
Compose, mirroring iOS's `DS` namespace (`ios/Beid/DesignSystem/Tokens.swift`)
role-for-role — `BeidTheme.colors.actionPrimary`, `BeidSpacing.pageMargin`,
etc. Ratification status varies by section, per DESIGN.md itself: §5 Color's
palette *direction* and color *roles* are ratified (Ken, 2026-07-10), though
the exact secondary hex values are still `PROPOSAL — Ken ratification
pending`; §7 Spacing and §8 Shape are ratified; §6 Typography is the Flat 2b
ramp (owner decision 2026-09-22). `Type.kt` uses the same static font files
iOS bundles (`res/font/`, OFL texts in `assets/licenses/`), the 17
`BeidFont.Library` styles and 8 `BeidFont` roles under iOS's names, and maps
every Material3 slot to one of those styles, so screens reading
`MaterialTheme.typography.*` get them. Sizes are plain `sp` and line heights
are the spec values on every API level (DECISIONS.md 2026-11-18), not iOS's
Dynamic Type curves. This is a values port, not a code port:
`DesignSystem/Tokens.swift`'s Swift is not translated line-by-line, since
Compose's token/theming idioms (`CompositionLocal`, Material3
`ColorScheme`/`Typography`) differ structurally from SwiftUI's. Colors are
hardcoded (not read from `Colors.xcassets`, which is iOS-only tooling) — see
`Color.kt`'s kdoc for the source hex values and DESIGN.md §5's table for the
canonical values if they change.

The original iOS `DS.Motion` springs and `DS.Artwork.proofCardGradient`
are not ported. Android renders its record list and record detail with
native Compose components; the existence of those screens does not imply
that every iOS animation or artwork component is shared.

## Event participation and recording

`HomeRoute` embeds `EventJoinRoute`, which supports nearby-event discovery
and joining a selected card. Manual event-code entry remains available.
Before starting a participant session, `EventJoinCoordinator` obtains a
`RegistryVerifiedJoinContext` from the selected nearby candidate or the
operator lookup and verified event definition. It checks the owner key,
then calls `engine.joinAndStart(context)`; an arbitrary event code is not
passed directly to the radio.

During a session, Now shows a card about it. The card opens Sensing details
(`SensingDetailsRoute`). After admission the opening shows the first
moments on rings. Keep sensing returns to Now and leaves the session
running. Reopening details then shows the live panel (`ScanFlowScreen`).
The panel also takes over while Bluetooth is off or the signal is lost. Signal
Lost is reached only through a Debug-only simulation control: real signal-loss
detection is not built, so release builds never enter that state, and nothing
here establishes radio loss detection or recovery evidence.

The `Stop sensing` button stays below the scrolling content until the opening
finishes. It is also available on Now after the opening while recording,
and on the live details page. It asks first,
except while nothing has been heard yet. A Stop then shows "Record saved" or
"Record not saved" on the same page, or closes it when no Record was due. If
the page was left before the result came, Now opens it again.

A refused join keeps that page open and says why (`CantJoinScreen`). "Enter
event code instead" opens the code entry over it; a join from there replaces
both pages with one Sensing details page.

`ProofRecordingBridge` writes the collected records used by Records and
record detail. Separately, `WindowObservationAccumulator` opens and closes
rows in the native `UnsentWindowLedgerStore`, and
`WindowObservationSubmissionDrain` submits durably closed windows to the
event's operator. The collection home is implemented below; none of these
paths establishes complete iOS feature parity.

**Session lifetime and Activity recreation:** an Activity-scoped
`EventJoinSessionViewModel` owns one `EventJoinCoordinator` and its proof-recording
bridge. Configuration changes retain that owner, proof identity and running radio;
`onCleared` disposes the coordinator on a real finish. Explicit leave still ends the
recording, and process death still uses durable checkpoint recovery (beid#742).
The owner is constructed with the Application, never an Activity. Each new
`MainActivity` attaches itself as Barnard's permission host and sets up its own
Compose subscriptions. Destruction clears Barnard's Activity reference without
stopping sensing. Nothing in the app creates the wallet connector or its binding flow
(`sensing/WalletConnector.kt`). That code is kept for 2.0, but it cannot open the
MetaMask app until the MetaMask SDK's entries, which `AndroidManifest.xml` removes, are
back in the manifest. `onRequestPermissionsResult` on the new Activity is
forwarded to the same retained engine. The permission UI callback is rebound by the
new Compose root; a result arriving before that attachment is delivered once it
reattaches.
This is an Android lifecycle fix; iOS is intentionally
untouched. It does not provide a foreground service or background recording guarantee.

## App shell

Single-activity (`MainActivity`) hosting one Compose tree, Navigation-Compose
(`navigation/AppNavHost.kt`, `navigation/Screen.kt`) as the Compose analog of
iOS's `RootView` + `AppCoordinator`. `minSdk` is 26 (not the barnard
library's floor of 24) — API 26 is what adaptive `neverForLocation` BLE scan
permission semantics assume cleanly and keeps the launcher-icon story simple
(no legacy per-density mipmap buckets needed); revisit if a real product
reason to support API 24–25 shows up.

### Collection home

After onboarding and Bluetooth checks, `Home` is the start destination.
`HomeRoute` wraps the existing `EventJoinRoute`, preserving automatic nearby
discovery, one-tap card joining, and the active scan flow in one renderer.
The same edge-to-edge Material 3 scaffold keeps the Account icon in its top
app bar and scrolls discovery followed by the collection, including at large
font sizes. The existing no-result manual-entry rescue shortcut is preserved;
ordinary manual entry and the complete secondary Records list remain in Account.

The collection reads the existing `ProofRecordStore.recordsFlow` and calls
shared `homeRecordGroups` for identity, newest-first ordering, tie handling,
and active-event exclusion; see
[`shared-event-grouping.md`](../docs/decisions/shared-event-grouping.md).
Cards use stored verified names, falling back to the Records label, with the
latest recording date and record count. A singleton opens the existing detail;
a larger group opens the existing Records screen filtered by an anchor UUID.
Destinations re-read the current store, and system Back returns through that
list to Home. The former `event_join` route redirects to Home for restored
navigation state; no external navigation deep links are registered today.

`CollectionHomeTest` exercises the production navigation graph with a fake
session and a real local store under Robolectric. To avoid outbound clock
preflight requests while running the full local suites, supply an empty lookup
origin only to the test build:

```sh
ANDROID_HOME="$HOME/Library/Android/sdk" \
  GRADLE_OPTS="-Dorg.gradle.project.beid.eventCodeLookupUrlTemplate=" \
  python3 scripts/run_local_tests.py android \
  :shared:testAndroidHostTest :app:testDebugUnitTest
```

Ordinary builds retain their configured operator URL. These tests provide JVM
UI/navigation evidence; they do not establish real-radio or device behavior.

## Localization

Following [`docs/localization-process.md`](../docs/localization-process.md), adapted for Android tooling: Android
[string resources](https://developer.android.com/guide/topics/resources/string-resource)
(`res/values*/strings.xml`) are this platform's equivalent of iOS's SwiftUI
String Catalog. The target set is `en` only — owner decision 2026-08-21
(`DECISIONS.md`, MTG 2026-08-20), superseding the 2026-08-19 `en`+`ja`
reduction. `values-ja/` was removed in the same change; `values-b+zh+Hans/`,
`values-es/` and `values-fr/` went on 2026-08-19. All are recoverable from git
history.

**Shipping one locale does not mean hardcoding copy.** User-facing text still
goes through `res/values/strings.xml`, never inline in a Composable, and
design-system components take strings as parameters rather than embedding
them (beid#119's contract). That is what keeps adding a locale later a matter
of configuration rather than a rewrite.

With `en` as the only target there is nothing to mark as needs-review today.
The convention to restore if a locale is ever added back: Android's resource
format has no built-in `needs_review` state the way Xcode String Catalogs do,
so each translated file carried an explicit XML comment marking it as
machine-drafted and un-reviewed. A missing or untranslated string falls back
to the default `values/` (English) at runtime, which is what made shipping
partial translations safe.

## Testing

**Decision: Compose UI tests run Robolectric-backed as JVM tests under
`:app:testDebugUnitTest` (`src/test`), not as instrumented `androidTest`.**
This is deliberate, not a placeholder pending emulator infrastructure:

- CI's Android job (`.github/workflows/pr-ci.yml`, see the [PR CI
  contract](../docs/delivery-ci.md#pr-ci)) only *runs* `:shared:testAndroidHostTest`,
  `:app:testDebugUnitTest`, and `:app:assembleDebug` on Ubuntu — no emulator,
  no `connectedAndroidTest` step. It additionally *compiles* the instrumented
  source set via `:app:compileDebugAndroidTestKotlin`, which catches
  `androidTest` code that no longer builds against the main sources, but it
  never executes those tests. An instrumented `androidTest` would not run
  in CI today without adding emulator infrastructure, which is a call bigger
  than any single feature slice and not something to add incidentally.
- Robolectric + Compose's JVM `createComposeRule()` gives real Compose
  semantics-tree assertions (`onNodeWithTag`, `onNodeWithText`,
  `performClick`, ...) inside a plain JVM unit test, so it runs wherever
  `:app:testDebugUnitTest` already runs, CI included, with zero CI changes
  required.

Gradle wiring this needs in `app/build.gradle.kts` (current stable versions
as of 2026-08-19 — reverify before reusing if this doc is old):
- `android { testOptions { unitTests { isIncludeAndroidResources = true } } }`
  — required because screens use `stringResource(...)`; without this,
  Robolectric cannot resolve Android resources from a unit test.
- `testImplementation(platform("androidx.compose:compose-bom:<version>"))` —
  BOM alignment applied to `implementation` does not automatically cover
  `testImplementation`; declare the same BOM platform in both configurations.
- `testImplementation("androidx.compose.ui:ui-test-junit4")` for
  `createComposeRule()` and the `onNodeWith*`/assertion API.
- `debugImplementation("androidx.compose.ui:ui-test-manifest")` — **not**
  `testImplementation`. Its bundled manifest (a launcher `ComponentActivity`
  that `createComposeRule()` launches under the hood via `ActivityScenario`)
  must merge into the **debug variant's** manifest, since that's the
  manifest Robolectric resolves for `:app:testDebugUnitTest`.
  `testImplementation` dependencies never contribute to a variant's own
  manifest merge, so declaring it there compiles fine but fails at test
  runtime with `Unable to resolve activity for Intent ... cmp=.../
  androidx.activity.ComponentActivity`.
- `testImplementation("org.robolectric:robolectric:<version>")` and
  `testImplementation("androidx.test.ext:junit:<version>")` for the
  `@RunWith(RobolectricTestRunner::class)` + `@Config(sdk = [...])` test
  harness itself.
- `:app:prepareRobolectricSdks` resolves the SDK jars through Gradle and
  syncs them into `app/build/robolectric` before every app JVM test task.
  Each SDK has its own non-transitive configuration so Gradle retains both
  versions of the same `android-all-instrumented` module. The test JVM sets
  `robolectric.offline=true` and `robolectric.dependency.dir` to that directory;
  Robolectric never downloads SDK jars during tests. Missing or unreadable
  jars fail explicitly rather than falling back to Maven Central. Gradle
  resolves only `org.robolectric:android-all-instrumented` from Google's
  [Maven Central mirror](https://maven-central.storage-download.googleapis.com/maven2/)
  first, with Maven Central as the missing-module fallback. Once Gradle has
  selected a repository, a jar download failing with HTTP 429/5xx fails
  resolution after retries; it does not switch the jar's source.
  CI separately caches exactly these two jars in Gradle's dependency cache,
  keyed by `robolectricSdkVersions`. Unlike setup-gradle's read-only PR cache,
  this cache saves after successful PR jobs and is reusable on the same PR
  (subject to GitHub cache scope/eviction); a hit avoids downloading the jars,
  though Gradle may still fetch metadata/checksums.
  The pinned Robolectric **4.15.1** requires these exact artifacts:
  - **SDK 34:** `org.robolectric:android-all-instrumented:14-robolectric-10818077-i7`.
    Every Robolectric test class explicitly selects `@Config(sdk = [34])`;
    there is no `robolectric.properties` override.
  - **SDK 35:** `org.robolectric:android-all-instrumented:15-robolectric-12650502-i7`.
    `SandboxManager` selects Robolectric's maximum supported SDK for
    `AndroidTestEnvironment`'s compile-time system resources, even when the
    test runs on SDK 34. This is independent of the app's compileSdk/targetSdk 36.
  Both versions, including instrumentation suffix `i7`, come from 4.15.1's
  `DefaultSdkProvider`. Recheck `robolectricSdkVersions` in `app/build.gradle.kts`
  when changing Robolectric or test SDK settings. An additional SDK that has
  not been provisioned fails with the expected jar path in the local resolver.
  After an initial normal run resolves dependencies, verify without downloads
  from `android/` with
  `JAVA_HOME="$(../scripts/resolve_kmp_java_home.sh)" ./gradlew :app:testDebugUnitTest --offline --rerun-tasks --no-daemon`,
  which selects the same JDK as the other commands in this README.
- `testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:<version
  matching kotlinx-coroutines-android>")` for `Dispatchers.setMain(...)` in
  plain (non-Robolectric) ViewModel unit tests that use `viewModelScope` —
  without a registered test Main dispatcher, `viewModelScope.launch { ... }`
  throws `IllegalStateException: Module with the Main dispatcher had failed
  to initialize` on a plain JVM test. Robolectric tests don't need this: its
  shadowed `Looper.getMainLooper()` satisfies `Dispatchers.Main` on its own.
- `compileSdk`/AGP pin note: `androidx.lifecycle:lifecycle-viewmodel-compose`
  2.11.0+ requires `compileSdk 37` and AGP 9.1.0+; this project pins
  `compileSdk = 36` / AGP 8.11.1 (see `app/build.gradle.kts`), so ViewModel
  work here uses `lifecycle-viewmodel-compose:2.10.0`, the newest version
  compatible with the current compileSdk/AGP pin. Bump both together if this
  repo's compileSdk/AGP moves to 37+/9.1.0+.

## What's deliberately not here

- No app-specific R8 keep rules are currently required because the app uses
  the `JsonElement` tree API directly rather than reflection or generated
  serializers. Release builds enable minification with the Android Gradle
  plugin's optimized defaults and the intentionally empty
  `proguard-rules.pro`; debug builds remain unminified.
- Instrumented tests exist under `app/src/androidTest/` for isolated
  persistence and two-device BLE discovery. The PR build compiles that
  source set but does not execute it. Compose UI coverage runs as
  Robolectric-backed JVM tests, as described in "Testing" above; a passing
  JVM suite does not establish device or radio behavior. For the current
  hosted job set and the GitHub Actions / Xcode Cloud division, use the
  repository's authoritative [PR CI contract](../docs/delivery-ci.md#pr-ci) together
  with its executable workflow, `.github/workflows/pr-ci.yml`.
