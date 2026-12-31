# beid — native iOS

The native beid iOS app uses SwiftUI and XcodeGen, and
consumes the [levarac/barnard](https://github.com/levarac/barnard) BLE SDK.

## Build & run

Use the exact XcodeGen release pinned for Xcode Cloud, not Homebrew's
always-latest formula. From the repository root, the following downloads a
session-local copy and uses it to generate the project:

```sh
# Start in the repository root.
XCODEGEN_VERSION="$(cat ios/ci_scripts/XCODEGEN_VERSION)"
XCODEGEN_TMP="$(mktemp -d)"
curl -sSL --retry 5 --retry-all-errors --retry-delay 2 --connect-timeout 30 \
  -o "$XCODEGEN_TMP/xcodegen.zip" \
  "https://github.com/yonaskolb/XcodeGen/releases/download/${XCODEGEN_VERSION}/xcodegen.zip"
unzip -q "$XCODEGEN_TMP/xcodegen.zip" -d "$XCODEGEN_TMP"
export PATH="$XCODEGEN_TMP/xcodegen/bin:$PATH"
test "$(xcodegen --version | awk '{print $2}')" = "$XCODEGEN_VERSION"
scripts/xcodegen_generate_checked.sh
open ios/Beid.xcodeproj
```

`project.yml` is the source of truth, but `Beid.xcodeproj` is committed for
local-development convenience. Xcode Cloud regenerates it with the version in
`ci_scripts/XCODEGEN_VERSION` and fails if the committed project drifts, so
regenerate and commit `Beid.xcodeproj` whenever `project.yml` changes. Never
hand-edit the generated project.

Or from the CLI:

```sh
# Start in the repository root.
xcrun simctl list devices available

xcodebuild -project ios/Beid.xcodeproj -scheme Beid \
  -destination 'platform=iOS Simulator,id=<SIMULATOR_UDID>' build

xcodebuild -project ios/Beid.xcodeproj -scheme Beid \
  -destination 'platform=iOS Simulator,id=<SIMULATOR_UDID>' test
```

Use a concrete UDID from the first command. Several installed simulators can
share a name, so `name=...` is ambiguous on this host. Do not replace the
destination with `generic/platform=iOS Simulator`: a generic destination can
also build x86_64, while one binary dependency currently provides only an
arm64 Simulator slice. If a link error names an architecture that no usable
simulator on the host actually has, check the destination before changing
code or chasing the error's symbol names.

Every Xcode build runs the always-run **Build BeidSharedKit** pre-build phase.
That phase resolves a supported JDK through
`scripts/resolve_kmp_java_home.sh`, enters `android/` (the repository's Gradle
entry point), and invokes `./gradlew :shared:embedSwiftExportForXcode` before
Swift compilation. If no supported JDK is available, expand **Build
BeidSharedKit** in the Xcode build log and read its JDK/Gradle output; changing
Swift code or the generated module will not fix that toolchain failure.

On the current local host, the full `Beid` test action has taken about 27
minutes. For iteration, compile the app and tests once, then rerun a focused
test without rebuilding:

```sh
# Start in the repository root.
xcrun simctl list devices available

xcodebuild -project ios/Beid.xcodeproj -scheme Beid \
  -destination 'platform=iOS Simulator,id=<SIMULATOR_UDID>' \
  build-for-testing

xcodebuild -project ios/Beid.xcodeproj -scheme Beid \
  -destination 'platform=iOS Simulator,id=<SIMULATOR_UDID>' \
  '-only-testing:BeidTests/<TestClass>/<testMethod>' \
  test-without-building
```

`build-for-testing` compiles the app and test bundle but does not run tests.
`test-without-building` reuses those exact products, so rerun
`build-for-testing` after changing source. `-only-testing` shortens an
iteration by selecting a suite or method; it is not the final regression gate
for modified production code. Run the full covering suite after the focused
loop.

For the test action itself, the local wrapper suppresses successful
`xcodebuild` internals and per-test pass lines while retaining the complete raw
log and `.xcresult`:

```sh
# A clean Simulator run whose result you intend to interpret.
DEVELOPER_DIR=/Applications/Xcode.app/Contents/Developer \
  python3 scripts/run_local_tests.py ios \
  --udid <SIMULATOR_UDID> \
  --erase-simulator

# A focused iteration after build-for-testing; not the final regression gate.
DEVELOPER_DIR=/Applications/Xcode.app/Contents/Developer \
  python3 scripts/run_local_tests.py ios \
  --udid <SIMULATOR_UDID> \
  --keep-simulator-state \
  --action test-without-building \
  --only-testing 'BeidTests/<TestClass>/<testMethod>'
```

Replace the `DEVELOPER_DIR` value with the installed Xcode application's
`Contents/Developer` path when the app has a different name, such as
`Xcode-beta.app`.

Every run prints one Simulator evidence line with the concrete UDID, its state,
and whether the wrapper erased it, followed by target and aggregate test
counts. The raw log, structured JSON, and `.xcresult` are retained under
`build/local-test-runs/`. Zero tests or missing/malformed structured evidence
is an `EVIDENCE WARNING`, not GREEN. On `xcodebuild` failure the complete raw
log, errors, and stack traces are printed, and the original exit code is
preserved. Choosing `--keep-simulator-state` is explicit acknowledgment that
existing app state may contaminate the result; use `--erase-simulator` before
interpreting a failure.

Deployment target is iOS 26.0 (see `ios/project.yml`).

## Barnard SDK dependency

`project.yml` consumes
[`levarac/barnard`](https://github.com/levarac/barnard) as a remote SwiftPM
package pinned to the exact `0.10.0` release. The committed
`Package.resolved` records the release's precise revision for reproducible
builds. The pinned version agrees in `project.yml` and
`Beid.xcodeproj/project.xcworkspace/xcshareddata/swiftpm/Package.resolved`.

Historically, beid copied barnard's Swift package into the repository because
barnard did not have a root `Package.swift`, which SwiftPM requires for a
remote git dependency; a commit pin and drift guard kept that copy aligned.
The vendored workaround was retired on 2026-07-24 after barnard added the root
manifest and published the `v0.1.0` tag.

For local barnard development, drag a local `barnard` checkout into Xcode to
create a package override, or temporarily point `project.yml` at a local
`path:` and re-run `scripts/xcodegen_generate_checked.sh` from the repository
root; do not commit the override.

## Onboarding flag

`OnboardingMode` retains its legacy values for compatibility. Both values
now follow Welcome → Bluetooth permission → Now. Changing the flag does
not introduce a wallet step or a recording-time binding sheet:

```swift
// Beid/Models/OnboardingMode.swift
static let current: OnboardingMode = .guestFirst
```

`OnboardingFlagTests` checks the Bluetooth entry and legacy return routes.
Mode-specific compatibility tests remain compiled; an inapplicable mode
self-skips via `XCTSkip`. Existing wallet bindings and connector support
remain available to legacy record handling.

## WalletConnect

v1.1 has no wallet-connect entry in onboarding or the Account sheet. The
unused pairing view and its previews have been removed. `WalletConnector`,
`MetaMaskConnector`, and their tests remain for legacy record handling and
compatibility. The connector history and SDK notes below describe that
retained support, not a shipping v1.1 wallet flow.

WalletConnect (Reown) — a relay-based pairing SDK that was beid's original
third wallet option — was removed entirely (gh#250, DECISIONS 2026-08-20):
the app depends on no third-party relay server today. Its removal is what
allowed [MetaMask](#metamask-connector) to be promoted from a Debug-only
spike into a full Release wallet option (DECISIONS 2026-08-21). If a
relay-based option is ever needed again, the git history before this change
(`ReownWalletConnectClient.swift` and its supporting adapters) is the
starting point — recovery, not resurrection.

Coinbase Wallet was beid's second wallet option until thegreeting/beid#270
(2026-08-27): the Base app rebrand broke the SDK's approval-dialog
handshake, `coinbase/wallet-mobile-sdk` (pinned 1.1.2) has been stale since
2025-06-12 on both hosting orgs, and Coinbase's official successor (Base
Account SDK) has no native-iOS/Swift migration path published yet. The
connector was removed outright rather than hidden, since there was nothing
left to keep dormant for — see the git history before that removal
(`CoinbaseWalletConnector.swift` and its supporting fake-transport tests)
as the starting point if a working iOS path ever ships upstream.

### MetaMask connector

`project.yml` pins the archived `MetaMask/metamask-ios-sdk` exactly at
**0.8.10**, linked into both Debug and Release (DECISIONS 2026-08-21 "#250
で MetaMask を Release へ昇格させる"). The connector initializes the SDK
only with `.deeplinking(dappScheme: "beid")`; it does not select the SDK's
Socket.IO communication layer. `beid://mmsdk` callbacks are forwarded from
`BeidApp.onOpenURL`, and `metamask` is declared in
`LSApplicationQueriesSchemes` so the SDK can detect whether MetaMask is
installed. The SDK is consumed through the `BeidMetaMaskSupport` static
library target, which exists only to keep the pinned package's build-order
dependency stable in the absence of a per-configuration package-dependency
filter in XcodeGen 2.45.3 — the actual link step (`OTHER_LDFLAGS` on the
`Beid` target) lives in `project.yml`'s shared `base` settings so both
configs link the same binary objects.

Promoting MetaMask out of `#if DEBUG` was a deliberate, owner-accepted risk,
not a claim that the SDK has graduated: it is still archived and carries a
non-commercial license, so it is not a production wallet foundation in the
usual sense — it ships because removing WalletConnect (Reown) would
otherwise have left Release with no wallet option at all. Since Coinbase
Wallet's later removal (thegreeting/beid#270), MetaMask is the only wallet
connect path Release has; if this promotion is ever reverted, beid ships
with no direct-connect wallet option until a replacement lands.

The 0.8.10 package's bundled `Ecies.xcframework` has an arm64 Simulator slice
but no x86_64 Simulator slice. A multi-architecture Simulator build therefore
fails at link time. The required iPhone 17 Pro Debug test builds only its
active arm64 architecture; for other configurations, explicitly build arm64
only or use a physical device. A local Release-configuration Simulator build
hits the same failure and needs the same `ONLY_ACTIVE_ARCH=YES` override,
since Release defaults to building all architectures.

`MetaMaskConnector` owns the active account, chain, connection-attempt ID, and
connection-generation ID. It deliberately never reads the SDK's `connected`
property because 0.8.10 can leave that value true after disconnect. Unit
tests cover an absent MetaMask installation, disconnect cleanup despite stale
SDK state, and a late connect response after cancellation.

`cancelPendingOperation()` (dispatch#26 condition 3) is a separate, lighter
primitive from `disconnect()`: it is what Cancel/Try again/Start Over in
onboarding, the Account sheet, and the connect+binding interstitial call, and
it leaves the wallet SDK's own persisted session and the cached
`WalletHintStore` hint alone. `disconnect()` is reserved for the explicit
"Disconnect Wallet" action — it is the one that tears down both.

Before restoring any wallet UI, its physical-device E2E would need to verify
connect → `personal_sign` → return to beid, including MetaMask and beid cold
starts. The Simulator cannot settle the installed-wallet round trip. The
historical procedure lives in `docs/field-test-procedure.md`; v1.1 ships no
wallet flow to validate.

## DemoEvent mode

The simulator has no BLE radio, so Debug builds force
`SensingCoordinator.useDemoEventMode` on there. Debug builds can also
override the flag for tests and controlled demo walkthroughs. It drives the
same `ScanPhase` state machine a real detection would, without touching
`BarnardEngine`'s scan/advertise calls:

On a real device (DEBUG builds), launch with the `-beid-demo-event`
argument (e.g. `xcrun devicectl device process launch --device '<DEVICE_ID>'
org.levarac.beid -- -beid-demo-event`) to run the scripted demo without a
second BLE device. Caveat: demo proofs persist in the app container
(`Documents/proofs.json`) indistinguishably from real proofs, and the
container survives installing a TestFlight build over the dev build —
delete the app between a demo E2E session and any real-sensing or
TestFlight evaluation.

The optional `-beid-demo-scenario <identifier>` argument chooses a named
walkthrough: `appReviewGolden` (the default and fallback for a missing or
unknown value), `crowdSurge`, `signalLostMidway`, `longDisplayNames`,
`zeroPeersForever`, or `unidentifiedHeavy`. The set matches Android's
identifiers exactly (see `android/README.md`); the listed order does not, and
is not meant to — `appReviewGolden` is first here because it is the fallback.
Use it together with `-beid-demo-event` on a Debug real device; Simulator
Debug builds already enable DemoEvent mode. Each scenario uses the production
`ScanFlowContent` router and the same Sensing, Event Found, Recording, and
Signal Lost views as an ordinary scan flow.

Two of them exist for states the others cannot reach. `zeroPeersForever`
observes nothing at all and stays on Sensing, which is the "is it even
scanning?" screen. `unidentifiedHeavy` observes proximity identifiers that
never resolve to a display id, so it reaches Recording with
`devicesVerified` at 0 and `unidentifiedRpidCount` above the confirm
threshold — the lopsided pair `RecordingView`'s diagnostic line exists to
distinguish from silence. It confirms through the co-presence arm rather
than the distinct-device arm, and is the only scenario that does, which is
why every one of its observations stays inside a single demo window:
`advanceDemoWindow()` clears the co-presence set, so a window advance placed
mid-run would stall it in Event Found. The scenario interpreter only
advances demo bookkeeping and phase state: it does not open ledger windows,
capture a report for submission, or write a window report.

### Put the Sensing screen into any state

`scripts/beid_sensing_mcp.py` is an MCP server that lets an agent create
detections and look at the result, without buttons on the screen. It needs a
Debug build on a booted simulator:

```sh
claude mcp add beid-sensing -e BEID_SIMULATOR=<UDID> -- \
  python3 "$PWD/scripts/beid_sensing_mcp.py"
```

The same tools work from a shell, and `--help` lists them:

```sh
export BEID_SIMULATOR=<UDID>
scripts/beid_sensing_mcp.py launch
scripts/beid_sensing_mcp.py join
scripts/beid_sensing_mcp.py detect '{"count": 4, "rssi": -70}'
scripts/beid_sensing_mcp.py advance '{"seconds": 30}'
scripts/beid_sensing_mcp.py screenshot '{"path": "/tmp/finished.png"}'
```

`advance` moves only the clock of the screen, so the opening and the dimming of
a device can be seen without waiting. `reset` removes every Record from that
simulator. The app cannot tell whether a detection was mutual, so there is no
tool for a one-sided one.

A device that is detected and then leaves at once stays hollow in the opening:
call `detect`, then `leave`.

For Xcode preview selection, use `ScanFlowView`'s `Sensing` or `Signal Lost
scenario` preview, and `RecordingView`'s `Ceremony does not replay across
peersVerified updates` preview for the App Review golden walkthrough. Those
previews use the same production router; they are not separate diagnostic
cards or text-only stand-ins.

`05 Sensing → 06a Event Found → 06b Recording`. The proof lands in
`ProofStore` when recording starts. Recording stays live as the peer count
grows. On confirmed stop, successful finalization shows 06 Sealed. Done
returns to Now with discovery held. The saved Record is available in Records.

Release configurations, including TestFlight and App Store archives, always
report `useDemoEventMode == false` and ignore attempts to enable it. A future
App Review walkthrough in a shipping build therefore needs its own deliberate,
reviewed release mechanism. Walkthroughs run from Debug builds, including on
the Simulator, remain available without letting fabricated proof data enter
the shipping sensing path.

There is no “Sense Event” button in this version. The Now tab starts a
discovery-only Barnard scan by itself: while Now is on screen, no session is
active and Bluetooth is on, `AppCoordinator.updateHomeStandby` calls
`SensingCoordinator.startHomeStandbyDiscovery()`, which reaches
`startNearbyEventDiscovery()`. That is `EventJoinControlling.startDiscoveryScan()`
/ `stopDiscoveryScan()` (Barnard's `startScan()` / `stopScan()`), not joining or
starting automatic operation: the flow stops only the scan it owns, and a
successful verified join transfers cleanly into automatic operation. The
user-facing entry is Now itself, which reads “Listening.” and, after about 30
seconds without a joinable event, “Not found yet.” with an “Enter event code”
button; Account > “Join event” opens the same code entry while no session is
active. `AppCoordinator.startScan()` ends in the same
`startNearbyEventDiscovery()`; its only caller is `joinDemoEventFromHome()`, the
demo event's JOIN control, which exists only in demo mode and never in Release
builds. After beid#410 a `startScan()` that called `startSensing()` with no
selected event started nothing, because the registry gate correctly refused,
which is why the old “Sense Event” action had become a no-op; discovery-only
scanning restores the walk-up meaning and feeds the existing shared discovery,
deduplication, expiry, and registry-promotion pipeline. Nearby cards then issue
a fresh `RegistryVerifiedJoinContext` from the current candidate snapshot at tap
time; manual event-code entry remains available as the operator-lookup rescue
path. Simulator Debug continues into the scripted DemoEvent from the demo
event's JOIN, because it has no BLE radio; that exception never calls Barnard
and does not exist in Release builds.

When demo mode is off — including in every Release build — `startSensing()`
instead asks for permissions and then, only if this host's own registry read
verifies the selected event, joins it and starts sensing as one act
(beid#410). The Barnard calls go through the `EventJoinControlling` seam,
whose only join entry takes a `RegistryVerifiedJoinContext`; there is
deliberately no `joinEvent(String)` and no argumentless `startAuto()` on it,
so an unverified event cannot be joined rather than merely should not be.
A registry read that fails, or an event that was never selected, starts
nothing at all — there is no longer a `"beid-demo-event"` fallback (gh#101).
`SensingCoordinator` holds one `SensingCryptography` facade,
not a `BarnardIdentity`; the production initializer injects
`BarnardSensingCryptography`. When an event is found, the coordinator obtains
the per-event signing public key through `eventSigningPublicKey(eventCode:)`,
whose production adapter forwards to
`BarnardIdentity.signingPublicKey(eventCode:)`. On iOS the first BLE detection of another
participant using the same event code moves the app directly from
`.sensing` to `.recording`. A phone alone keeps sensing. A higher DEBUG
threshold exercises the intermediate `.eventFound` phase before recording.
The threshold is fixed for all events on this build.

Devices are counted by `detectedDisplayId`, not by the proximity identifier
the detection also carries. The proximity identifier rotates every ENIN
window by design, so accumulating those across a session counts (device ×
window) pairs — at the 300-second default, one device present for an hour
would read as twelve. `detectedDisplayId` derives from the per-event key and
does not rotate. Within a single window the two are equivalent, so
`WindowReport.peerCount` still counts proximity identifiers (beid#154).

`detectedDisplayId` arrives from a GATT characteristic read that can fail;
Barnard still emits the detection with a null display id. Such an observation
cannot be attributed to a device, so it never enters the device count and is
surfaced separately as `SensingCoordinator.unidentifiedRpidCount`.

**Confirming an event and counting devices are deliberately two different
questions.** `eventConfirmThreshold` decides only whether to *start
recording*; it asserts nothing. Each signed window reports the identifiers
this phone detected. A public mutual relation requires both devices to report
each other in the same event, definition and time window. A local Record can
therefore exist when only one phone detected the other.

The gate can count distinct rotating identifiers within one window, including
peers without a readable display ID. It can also count stable, event-scoped
display IDs across the session. When a test requires multiple peers, one
lingering device still counts only once across windows.

If every display-id read fails, the session still records, with
`devicesVerified` at 0 and `unidentifiedRpidCount` above 0. The proof then
claims what is actually true — no identified devices, this many unidentified
observations — rather than a single number that would have to invent one of
the two.

Field measurement of the real B003 read success rate attaches to issue #147
and is non-gating for this behavior. `SensingCoordinator` emits `os.Logger`
lines (subsystem `org.levarac.beid`, category `sensing`) when an observation
arrives with no display id and when an event confirms, so a real-device run
is readable in Console.app or a sysdiagnose without a debug build.

The 06d Signal Lost screen is not on the golden App Review path (which always
completes successfully), but `signalLostMidway` includes it as a named,
pause-and-resume scenario. It remains reachable manually through
`SensingCoordinator.simulateSignalLost()`, exposed as a "Simulate Signal
Lost" button on the Recording screen while in DemoEvent mode.

## Runtime boundaries and remaining gaps

- **Wallet**: v1.1 exposes no wallet-connect or wallet-signing UI. The
  connector, `AppCoordinator.signProof(_:)`, and legacy signature models
  remain for compatibility and tests (see "WalletConnect" above). The
  **PROVISIONAL local convenience signature** in `ProofSignature.swift`
  is not the protocol's self-proof, does not prove physical attendance by
  itself, and no backend or verifier may depend on its payload.
- **Registry and reporting**: joining uses the configured registry and
  operator lookup services. `ReportSubmissionRuntime` queues eligible signed
  observations, submits them to the event's operator, and retains submission
  state locally. It is constructed only when `BeidReportSubmissionEnabled`
  is enabled and a definition provider exists. In `project.yml`, the default
  `BEID_REPORT_SUBMISSION_ENABLED` build setting is `YES` for `Beid` and
  `NO` for `BeidLab`; both targets expand that setting into the Info.plist
  flag. A saved record does not by
  itself establish receipt, inclusion, or third-party verification.
- **Event-specific verification policy**: distinct-device counting and the
  app-wide `BeidConfig.eventConfirmThreshold` gate run on-device, but an
  organizer-provided per-event threshold is not wired yet.
- **Real BLE signal-loss detection**: 06d can be driven by the demo-only
  manual trigger, but the real sensing path does not yet detect a lost signal
  and enter that phase automatically.
- **Bluetooth-off screen (03)**: implemented and code-reachable
  (`BluetoothMonitor` watches `CBCentralManager.state`), but not exercised
  in the DemoEvent walkthrough since the simulator always reports Bluetooth
  as powered on.

## Local persistence

The iOS app uses native JSON files and the shared ledger snapshot rather
than SwiftData. Its Documents stores include:

- `proofs.json` — collected `Proof` values (`ProofStore`).
- `window-reports.json` — durable native observations written before a
  window is closed in the shared ledger (`WindowReportStore`).
- `unsent-window-ledger.snapshot` — the shared ledger's exact canonical
  snapshot bytes, written atomically by `UnsentWindowLedgerStore`.
- `binding-records-v2.json` — wallet/event binding records
  (`BindingRecordStore`).
- `self-proofs.json` — owner-key-signed self-proofs (`SelfProofStore`).
- `self-proof-checkpoint.sessions/<proofId>.json` — one atomic checkpoint per
  recording (`SelfProofCheckpointStore`). At startup, iOS tries each file
  once before admitting joins. It removes a file only after the self-proof
  is saved. Unfinished recordings do not block a new join.
- `self-proof-checkpoint.json` — a checkpoint from an older app version.
  Recovery reads it in place. New recordings never write to it.
- `report-submissions.json` — durable submission records, with
  `report-submissions.pending.json` for pending captures and
  `report-submissions.exclusions.json` for exclusions (`ReportSubmissionStore`).
- `report-proof-links.json` — durable window-to-record links, excluded from
  backup (`ReportProofLinkStore`).
- `session-aggregate-snapshots.json` — saved session aggregates
  (`SessionAggregateSnapshotStore`).
- `venue-device-assignments.json` — saved venue-device assignments
  (`VenueDeviceAssignmentStore`).
- `venue-public-artifact.json` — saved public bundle/handoff bytes and acquisition inputs
  (`VenuePublicArtifactStore`).

`SigilPresenceStore` separately stores `SigilPresence/sigil-presence.json`
under Application Support, with that directory excluded from backup. This
display data is not a submission input.

The shared ledger owns its state transitions and snapshot format, while native
iOS owns the file location and atomic write. The production
`SensingCoordinator` uses this runtime. Android also uses its native
`UnsentWindowLedgerStore` in production: `WindowObservationAccumulator` writes
windows and `WindowObservationSubmissionDrain` submits closed windows. The
records list reads its separate `ProofRecordStore`; it is not a view of the
unsent ledger.

## Screens

`RootView` selects Welcome, event-code entry, Bluetooth permission, denied
or off guidance, and the home. The home has Now and Records tabs, with
Account and manual event-code entry presented as sheets. Stored event groups
open Event Detail; individual records open Record detail (`ItemDetailView`).

The Now flow presents sensing, Event Found, Recording, Signal Lost, stop
confirmation, and the sealed outcome. These are flow
states and presentations, not a numbered list of independent root screens.
Wallet-connect and wallet-signing UI are absent from v1.1.

## Project layout

```
ios/
  project.yml              # XcodeGen spec
  Beid.xcodeproj/          # generated project, committed for local convenience
  README.md                # this file
  Beid/
    App/                    # @main entry point, Info.plist, shared-runtime probe
    Assets.xcassets/        # app icon catalog
    DesignSystem.swift      # reusable SwiftUI components
    DesignSystem/           # tokens, adaptive layout, colors, illustrations
    Localizable.xcstrings   # source strings and target-locale translations
    Models/                 # proof, event, onboarding, and signature models
    Persistence/            # proof/window stores and shared-ledger runtime/store
    Sensing/                # SensingCoordinator, SensingCryptography, BLE state
    Onboarding/             # wallet clients and platform adapters, see above
    Navigation/             # AppCoordinator, AppScreen, RootView
    Views/                  # current onboarding, collection, scan, and detail views
  BeidMetaMaskSupport/      # MetaMask package build-order isolation target
  BeidTests/                # coordinator, persistence/ledger, cryptography, and UI contract tests
  BeidUITests/              # iPad layout UI tests
  ci_scripts/               # Xcode Cloud hooks and pinned XcodeGen version
```
