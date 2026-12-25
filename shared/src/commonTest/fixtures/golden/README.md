# Golden fixtures (beid#999)

These files record what the iOS app does today, as data. They are the contract
for moving logic into `shared/` one piece at a time and for checking the Android
app later: a port is done when it reproduces every `expected` value here.

Each file holds its own inputs next to the `expected` outcome. An iOS unit test
reads the inputs, recomputes every outcome with the current Swift code and fails
on any difference. Nothing in the tests restates an expected value.

| File | Recomputed by | What it pins |
|---|---|---|
| `venue-verification-verdicts-v1.json` | `ios/BeidTests/GoldenVenueVerificationVerdictsTests.swift` | Venue pack import and serving verdicts, and the pure mappings and schedule arithmetic behind them |
| `signed-messages-v1.json` | `ios/BeidTests/GoldenSignedMessagesTests.swift` | The exact bytes the app signs, their digest, signer key and signature |
| `event-join-outcomes-v1.json` | `ios/BeidTests/EventCodeLookupJoinIntegrationTests.swift` and `android/app/src/test/kotlin/org/levarac/beid/sensing/EventJoinOutcomesGoldenVectorTest.kt` | How a join from an entered event code ends in each app for recorded registry answers |

## venue-verification-verdicts-v1.json

- `artifacts`: venue bundle and handoff files, relative to `artifactRoot`
  (`ios/BeidTests/Fixtures/venue-bundle-conformance`; `manifest.json` there
  records their sizes and SHA-256). `.hex` files hold hex text.
- `registries`: what the loopback JSON-RPC server answers for the production
  registry client. `contextAbiHex` is the reader contract's ABI-encoded
  registry context and `blockHash` the block the client pins the read to (a
  real registry update arrives in a new block, so each context has its own);
  `outage` answers every call with a JSON-RPC error; `none` configures no
  registry client at all.
- `verifierCases`: run through `ProductionVenueBundleVerifier`.
  - Inputs: `bundle`/`handoff` name an artifact (or `bundleHex`/`handoffHex`
    give raw bytes); `handoffFlipByteAt` flips the low bit of that handoff
    byte (offset 122 is the bundle digest's last byte in both handoffs; offset
    265 is the last byte of the full-schedule handoff's source URL, key 7,
    which identity does not bind); `importRegistry` is the registry
    during import; each `evaluations` step sets the registry, then evaluates at
    `clock` (Unix seconds, or `null` for an unavailable clock).
  - `expected.import`: `rejected` with the `VenueImportFailure` raw value, or
    `imported` with the receipt's identity, `broadcastUntilUnixSeconds` (end of
    the verified chain) and `registrarHex`.
  - `expected.evaluations`: `blocked` with the `VenueServingBlock` raw value and
    `recheckAtUnixSeconds` (only for `notStarted`), or `permitted` with the
    permit's ENIN, its `[startAtUnixSeconds, stopAtUnixSeconds)` span, display
    name, SHA-256 of the signed envelope (`payloadDigestHex`), SHA-256 and
    length of the hop-zero container, and relay hop count.
- `logicCases`: one list per `VenueBundleVerificationLogic` function, input
  fields named after its parameters. `null` means the function returned nil.
  `definitionClassification` records both the projection and the import
  verdict for it; `servingRejectionPairing` records whether
  `VenueServingRejection`'s failable initializer accepts the pair.

`deployment_mismatch` appears only in the pure table: the recorded registry
serves the configured Sepolia deployment, so no verifier case reaches it. The
re-verification mapping (identity code to serving block inside `evaluate`) is
private; `full-schedule-reverification-changes` reaches its two branches by
changing the registry between evaluations.

## signed-messages-v1.json

- `testKeys`: test-only secrets. The DeviceSecret roots the per-event signing
  key (Barnard `BarnardIdentity`), the owner seed roots the owner key
  (`OwnerKeyProvider`), and the wallet secret stands in for an external wallet.
  They protect nothing; never use them in an app build.
- `derivedKeys`: the public keys and wallet address those secrets give.
- Each message case records `signingInputHex` (the bytes handed to the signer),
  `signedDigestSha256Hex` (SHA-256 of them, which is what is actually signed),
  `signerPublicKeyHex` and the recoverable `signature` (`r`, `s`, recovery id
  `v`). Signing is RFC 6979, so signatures are deterministic.
  - `windowReport`: the legacy window report payload,
    `SensingCoordinator.windowReportPayload`: UTF-8 event code, ENIN as a
    big-endian Int64, the commitment, then the peer RPID strings sorted.
    Signed by the per-event key.
  - `selfProof`: Barnard `buildSelfProofMessage` (domain tag, SHA-256 of the
    event code, event signing key, ENIN start and end, owner key). Signed by the
    owner key. `null` values mean Barnard refused the inputs.
  - `accountBinding`: the text the wallet signs with `personal_sign`
    (`BindingMessage.canonicalText()`), the hex the app hands the wallet, its
    EIP-191 digest and the signature the test wallet gives (`r ‖ s ‖ v` with
    the raw recovery id as `v`, as the app's demo wallet produces it; real
    wallets usually send 27 or 28).
  - `walletAcknowledgement`: Barnard `buildWalletAcknowledgementMessage`
    (domain tag, wallet address, SHA-256 of the wallet signature). Signed by
    the owner key.
  - `canonicalObservation`: the observation `Sig_structure`, already built by
    shared `prepareMutualSensingObservation` and pinned by
    `ReportSubmissionGoldenBytesTests` (recorded on 62531fe). Copied so one file
    lists every signed message.

## Regenerating

Change a fixture only when a behaviour change is intended and reviewed.

1. Run the test, for example through `night/local-pr-smoke.zsh <worktree>
   BeidTests/GoldenVenueVerificationVerdictsTests BeidTests/GoldenSignedMessagesTests`.
2. Each test attaches the recomputed document to the result bundle (and writes
   it to the simulator's `tmp/beid-golden/`). Export it with
   `xcrun xcresulttool export attachments --path <run>.xcresult --output-path <dir>`.
3. Copy `verifier-…`/`logic-…` (merge both sections) or `signed-messages-v1.json`
   over the fixture, review the diff, and record why in the commit message.

To add a case, add its inputs with `"expected": null`, run, and copy the
recomputed value after checking it by hand.
