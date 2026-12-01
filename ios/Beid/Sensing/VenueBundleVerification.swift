// Copyright (c) 2024-2026 Levarac Foundation
// SPDX-License-Identifier: MIT

import Barnard
import BarnardCore
import BeidSharedKit
import CryptoKit
import Foundation

/// A numeric clock reading, not a claim of independently authenticated time.
enum VenueClockReading: Equatable {
  case available(unixSeconds: Int64)
  case unavailable
}

/// Consumers MUST switch exhaustively over these four CaseIterable enums,
/// without a default. Synthesized allCases checks outcome coverage; exhaustive
/// switches separately make an added outcome break a consumer's build.
enum VenueImportFailure: String, CaseIterable, Hashable {
  case malformedOrOutOfBounds
  case handoffMismatch
  case unsupportedDeployment
  case registryUnavailable
  case registrySourceMismatch
  case anchoredRecordMissing
  case definitionRejected
  /// The anchored definition gates entry on a code, and serving gated events
  /// is not supported. NATIVE-ONLY: `shared/` emits no identity code for
  /// this, so `importFailure(forIdentityCode:)` never produces it and stays a
  /// closed table over `shared/`'s six codes. `malformedOrOutOfBounds` is the
  /// existing precedent for a case this host decides on its own.
  ///
  /// Decided at import rather than at serving: the operator should learn when
  /// they load the pack, not by watching it quietly fail to serve. A gated
  /// definition reaching `evaluate` therefore means the registry changed the
  /// definition after a successful import, which is what `staleDefinition`
  /// already means.
  case gatedEventUnsupported
}

enum VenueServingBlock: String, CaseIterable, Hashable {
  case clockUnavailable
  case notStarted
  case expired
  case noCurrentEnvelope
  case envelopeRejected
  case staleDefinition
  case registryUnavailable
}

enum VenueRadioState: String, CaseIterable, Hashable {
  case stopped
  case waitingForBluetooth
  /// The SDK reports this before the OS completes startAdvertising. It is
  /// deliberately not a confirmed-advertising or receiver-observed state.
  case advertisingRequested
  case failed
}

enum VenueRadioFailure: String, CaseIterable, Hashable, Error {
  case deviceKeyUnavailable
  case containerInstallRejected
  case bluetoothUnavailable
  case advertiseFailed
  case gattServiceFailed
}

/// Moving context out of the enum must not permit contradictory combinations.
/// Only notStarted carries a retry instant, and it must be nonnegative.
struct VenueServingRejection: Equatable {
  let reason: VenueServingBlock
  let recheckAtUnixSeconds: Int64?

  init?(reason: VenueServingBlock, recheckAtUnixSeconds: Int64? = nil) {
    switch reason {
    case .notStarted:
      guard let recheckAtUnixSeconds, recheckAtUnixSeconds >= 0 else { return nil }
    case .clockUnavailable, .expired, .noCurrentEnvelope, .envelopeRejected,
         .staleDefinition, .registryUnavailable:
      guard recheckAtUnixSeconds == nil else { return nil }
    }
    self.reason = reason
    self.recheckAtUnixSeconds = recheckAtUnixSeconds
  }
}

/// A failed update always has a cause; other states never carry one.
struct VenueRadioUpdate: Equatable {
  let state: VenueRadioState
  let failure: VenueRadioFailure?

  init?(state: VenueRadioState, failure: VenueRadioFailure? = nil) {
    switch state {
    case .failed:
      guard failure != nil else { return nil }
    case .stopped, .waitingForBluetooth, .advertisingRequested:
      guard failure == nil else { return nil }
    }
    self.state = state
    self.failure = failure
  }
}

/// Reading Kotlin bytes and printing them as hex.
///
/// One definition, because two would be a second opinion about what a shared
/// value says — the same reason the acquisition ceilings are read through Swift
/// Export rather than restated.
enum VenueKotlinBytes {
  static func swiftBytes(_ bytes: ExportedKotlinPackages.kotlin.ByteArray) -> [UInt8] {
    (0..<Int(bytes.size)).map { UInt8(bitPattern: bytes[Int32($0)]) }
  }

  static func hexString(_ bytes: [UInt8]) -> String {
    bytes.map { String(format: "%02x", $0) }.joined()
  }
}

/// Public source artifacts, safe to persist. They must be imported again after
/// restart; persistence is not a cache of verification or a serving permit.
struct VenuePublicArtifact: Equatable, Sendable {
  let bundleBytes: Data
  let handoffBytes: Data
}

struct VenueArtifactIdentity: Equatable {
  let eventIdHex: String
  let definitionSequence: Int64
  let bundleDigestHex: String
}

/// An opaque identity-verification receipt. This does NOT authenticate every
/// envelope, prove current eligibility, or establish event-wide coverage.
/// EventDefinitionV1 has no display name; only an SDK-verified permit has one.
/// No production construction path exists in the initial interface commit.
final class VenueImportedBundle: Sendable {
  let identity: VenueArtifactIdentity
  let publicArtifact: VenuePublicArtifact
  /// End of the complete, signature-checked chain, not the current ENIN permit.
  let broadcastUntilUnixSeconds: Int64?
  let registrarHex: String?

  init(identity: VenueArtifactIdentity, publicArtifact: VenuePublicArtifact,
       broadcastUntilUnixSeconds: Int64? = nil, registrarHex: String? = nil) {
    self.identity = identity
    self.publicArtifact = publicArtifact
    self.broadcastUntilUnixSeconds = broadcastUntilUnixSeconds
    self.registrarHex = registrarHex
  }
}

enum VenueVerificationScope: Equatable {
  case currentLeaseOnly
}

/// Exact SDK-verified hop-zero bytes with a protocol-owned exclusive deadline.
/// Consumers may format these facts but must not derive/extend the deadline,
/// choose another slice, or call this evidence of a successful radio effect.
/// Only this file can construct a production permit; the initial interface
/// commit intentionally contains no production verification implementation.
final class VenueServePermit: Sendable {
  let identity: VenueArtifactIdentity
  let container: Data
  let displayName: String
  let payloadDigestHex: String
  let currentEnin: Int64
  let relayHopCount: Int
  /// The INCLUSIVE start of the ENIN this permit was verified for.
  ///
  /// Carried as its own field rather than left to the consumer to compute,
  /// for the same reason `stopAtUnixSeconds` is: a permit names the window it
  /// was verified for, at BOTH ends, and a consumer that derived either end
  /// would be choosing a slice rather than being told one. Together these two
  /// are `[startAtUnixSeconds, stopAtUnixSeconds)` — exactly the wall-clock
  /// span of `currentEnin`, nothing wider.
  let startAtUnixSeconds: Int64
  let stopAtUnixSeconds: Int64
  let verificationScope: VenueVerificationScope = .currentLeaseOnly

  fileprivate init(
    identity: VenueArtifactIdentity,
    container: Data,
    displayName: String,
    payloadDigestHex: String,
    currentEnin: Int64,
    startAtUnixSeconds: Int64,
    stopAtUnixSeconds: Int64,
    relayHopCount: Int = 0
  ) {
    self.identity = identity
    self.container = container
    self.displayName = displayName
    self.payloadDigestHex = payloadDigestHex
    self.currentEnin = currentEnin
    self.startAtUnixSeconds = startAtUnixSeconds
    self.stopAtUnixSeconds = stopAtUnixSeconds
    self.relayHopCount = relayHopCount
  }
}

enum VenueImportResult: Sendable {
  case imported(VenueImportedBundle)
  case rejected(VenueImportFailure)
}

enum VenueServingDecision: Sendable {
  case permitted(VenueServePermit)
  case blocked(VenueServingRejection)
}

@MainActor
protocol VenueBundleVerifying {
  /// Import is clock-free. It binds public bytes to the expected handoff and
  /// configured registry source, then verifies the named anchored definition.
  func importBundle(bundleBytes: Data, handoffBytes: Data) async -> VenueImportResult
  func evaluate(_ imported: VenueImportedBundle, clock: VenueClockReading) async -> VenueServingDecision
}

/// Additive signed-container port; the existing v1 VenueDeviceBroadcasting
/// protocol stays unchanged until the native effects/UI follow-up replaces it.
@MainActor
protocol VenueSignedContainerBroadcasting {
  var onState: ((VenueRadioUpdate) -> Void)? { get set }
  /// Clear BEFORE replacing. Barnard retains the old container when a new
  /// install throws. On failure clear again; do not leave earlier bytes live.
  func installAndStart(_ permit: VenueServePermit) throws
  func clearAndStop()
}

// MARK: - Production verifier (beid#432)

@MainActor
protocol VenueRegistryRequestCancellable: AnyObject {
  func cancel()
}

@MainActor
private final class BarnardVenueRegistryRequest: VenueRegistryRequestCancellable {
  private var request: ExportedKotlinPackages.org.levarac.parallax.registry.RegistryRequest?

  init(_ request: ExportedKotlinPackages.org.levarac.parallax.registry.RegistryRequest) {
    self.request = request
  }

  func cancel() {
    request?.cancel()
    request = nil
  }

  deinit { request?.cancel() }
}

/// Pure, dependency-free helpers factored out of `ProductionVenueBundleVerifier`
/// so the security-critical mappings and arithmetic can be unit-tested
/// directly, without a registry client, a network, or a chain-anchored bundle.
///
/// The two lookup tables here (`importFailure(forIdentityCode:)` and the
/// re-verification mapping in `ProductionVenueBundleVerifier` below) are
/// native-only judgement calls: `shared/` does not specify them, and
/// `docs/venue-serving-contract.md` says the analogous serving-code mapping
/// "goes to an independent reviewer... as a separate object." These are that
/// object, kept intentionally separable so a reviewer can audit them without
/// reading the rest of the verifier.
enum VenueBundleVerificationLogic {
  /// `VenueBundleIdentity.kt`'s snake_case failure codes, verbatim, mapped to
  /// the native camelCase cases. An explicit table rather than a generated
  /// transform, so a code `shared/` adds later fails this lookup (`nil`)
  /// instead of silently landing on the wrong case.
  static func importFailure(forIdentityCode code: String) -> VenueImportFailure? {
    switch code {
    case "handoff_mismatch": return .handoffMismatch
    case "deployment_mismatch": return .unsupportedDeployment
    case "registry_unavailable": return .registryUnavailable
    case "registry_source_mismatch": return .registrySourceMismatch
    case "definition_not_registered": return .anchoredRecordMissing
    case "invalid_definition": return .definitionRejected
    default: return nil
    }
  }

  /// `VenueCurrentLease.kt`'s block codes match the native case names
  /// verbatim by design (`docs/venue-serving-contract.md`), so this is a
  /// `rawValue` lookup, not a translation table.
  static func servingBlock(forCode code: String) -> VenueServingBlock? {
    VenueServingBlock(rawValue: code)
  }

  /// `EventJoinMode` is a `shared/` enum with two cases today; B005 encodes
  /// join mode as a single byte, 0 or 1. A future third case must fail
  /// closed (`nil`) rather than silently guess a byte for it.
  static func barnardJoinMode(
    _ mode: ExportedKotlinPackages.org.levarac.parallax.registry.EventJoinMode?
  ) -> UInt8? {
    switch mode {
    case .OPEN: return 0
    case .GATED: return 1
    case nil: return nil
    @unknown default: return nil
    }
  }

  /// The native mirror of `shared/`'s `VenueDefinitionClassification`.
  ///
  /// The DECISION lives in `shared/` (`classifyVenueDefinition`), not here:
  /// what a join declaration means is a protocol fact both platforms must
  /// answer identically, and `AGENTS.md` puts common error and recovery
  /// categories on the shared side. This type exists only so the rest of this
  /// file switches over a native enum, in the same shape as `barnardJoinMode`
  /// and `servingBlock(forCode:)` -- a mapping, never a second opinion.
  ///
  /// It is deliberately NOT named for what this build supports. `shared/`'s
  /// case names record the input ("gated requires a hash from outside the
  /// definition"), which stays true when gated support lands; the native
  /// names below record what THIS path can currently do with that input,
  /// which is a host concern and may change.
  enum DefinitionProjection: Hashable {
    /// An open event, carrying the well-formed 8-byte hash B005 compares
    /// against.
    case open
    /// The event gates entry on a code. A gated definition publishes no
    /// `eventCodeHash` by construction, so this path has nothing to compare a
    /// B005 envelope's hash against. Sourcing one through a trusted input is
    /// a design phase 1 does not have; gated events are unsupported here.
    case gatedUnsupported
    /// Neither: no join mode at all, or an open definition whose hash is
    /// missing or malformed. Fails closed.
    case unusable
  }

  /// The import-time verdict for a projection. `nil` means import may
  /// proceed.
  ///
  /// Only the gated case is decided here, deliberately. Import is clock-free
  /// and identity-only, and a definition that fails to project for any OTHER
  /// reason -- no join mode at all, or an open definition whose hash is
  /// missing or malformed -- keeps the path it has always had, where the
  /// serving decision is what refuses it. Widening this to `.unusable` would
  /// relocate an existing refusal, which is not what this change is for.
  static func importFailure(forProjection projection: DefinitionProjection) -> VenueImportFailure? {
    switch projection {
    case .gatedUnsupported:
      return .gatedEventUnsupported
    case .open, .unusable:
      return nil
    }
  }

  /// Maps `shared/`'s verdict onto this file's vocabulary. A case `shared/`
  /// adds later fails closed to `.unusable` rather than being guessed at.
  ///
  /// The `default` is a plain one, not `@unknown default`. Swift Export does
  /// not render a Kotlin enum as a Swift enum: it becomes a final class whose
  /// entries are static properties (see `BeidSharedKit.swift`), so the
  /// compiler cannot prove this switch exhaustive.
  ///
  /// `@unknown` is rejected HERE specifically because this switch's subject is
  /// that class, and `@unknown` has to attach to an enum. It is not a rule
  /// about exported types in general: `barnardJoinMode` above switches over
  /// `EventJoinMode?`, and an Optional IS a Swift enum, so `@unknown` has
  /// something to attach to there and compiles.
  ///
  /// It does not follow that it does anything. `EventJoinMode` is itself an
  /// exported class, not an enum (`BeidSharedKit.swift:2880`), so nothing
  /// enumerates its cases and that `@unknown default` cannot warn when one is
  /// added — despite the annotation, that switch still draws `warning: switch
  /// must be exhaustive` with `note: add missing case: '.some(_)'`, which is
  /// the compiler saying it can see Optional's structure and not the wrapped
  /// class's cases. Both arms are fail-closed catch-alls and nothing more.
  /// Leave it in place, but do not credit it with warning anyone.
  ///
  /// A third `EventJoinMode` case is caught on the Kotlin side instead:
  /// `classifyVenueDefinition`'s `when` covers `GATED`, `OPEN` and `null`
  /// with no `else` arm, so a third case fails that build before anything
  /// reaches Swift. That is the stronger guard and it is the one to preserve.
  ///
  /// So a case added in `shared/` will NOT break this build the way
  /// `VenueServingBlock`'s native enums do; it lands on `.unusable` silently.
  /// That is the safe direction, but silence is not enough here: binding a
  /// future Android consumer to the SAME decision is the whole reason this
  /// classification lives in `shared/`, and a divergence nobody is told about
  /// costs exactly that guarantee.
  ///
  /// What catches it is `testEverySharedVerdictMapsToItsOwnNativeCase`, which
  /// compares `VenueDefinitionClassification.allCases.count` against its
  /// mapping table — the generated class conforms to `CaseIterable`, so the
  /// count comes from the type rather than from anything hand-written here.
  /// A new `shared/` case turns that test red naming the shortfall. Keep that
  /// assertion: without it nothing at all would notice.
  static func definitionProjection(
    for classification: ExportedKotlinPackages.org.levarac.parallax.venue.VenueDefinitionClassification
  ) -> DefinitionProjection {
    switch classification {
    case .OPEN_WITH_EVENT_CODE_HASH:
      return .open
    case .GATED_REQUIRES_EXTERNAL_HASH:
      return .gatedUnsupported
    case .NO_USABLE_JOIN_DECLARATION:
      return .unusable
    default:
      return .unusable
    }
  }

  // Compatibility adapters for the existing native test/API surface. All
  // schedule arithmetic and decisions are owned by shared; no native rules.
  static func floorDiv(_ a: Int64, _ b: Int64) -> Int64 {
    ExportedKotlinPackages.org.levarac.parallax.venue.venueFloorDiv(a: a, b: b)
  }

  static func floorMod(_ a: Int64, _ b: Int64) -> Int64 {
    ExportedKotlinPackages.org.levarac.parallax.venue.venueFloorMod(a: a, b: b)
  }

  static func hasOverlappingEnvelopeIntervals(
    _ intervals: [(start: Int64, end: Int64, eninSeconds: Int64)]
  ) -> Bool {
    ExportedKotlinPackages.org.levarac.parallax.venue.venueScheduleHasOverlap(
      intervals: intervals.map {
        ExportedKotlinPackages.org.levarac.parallax.venue.VenueScheduleInterval(
          start: $0.start, end: $0.end, eninSeconds: $0.eninSeconds
        )
      }
    )
  }

  static func definitionEninWindow(
    validFromUnixSeconds: Int64,
    validUntilUnixSeconds: Int64,
    eninSeconds: Int64
  ) -> (start: Int64, end: Int64)? {
    ExportedKotlinPackages.org.levarac.parallax.venue.venueDefinitionEninWindow(
      validFromUnixSeconds: validFromUnixSeconds,
      validUntilUnixSeconds: validUntilUnixSeconds,
      eninSeconds: eninSeconds
    ).map { (start: $0.start, end: $0.end) }
  }

  static func hasCoverageGap(
    candidates: [(from: Int64, to: Int64)], requiredStart: Int64, requiredEnd: Int64
  ) -> Bool {
    ExportedKotlinPackages.org.levarac.parallax.venue.venueScheduleHasGap(
      candidates: candidates.map {
        ExportedKotlinPackages.org.levarac.parallax.venue.VenueScheduleInterval(start: $0.from, end: $0.to, eninSeconds: 1)
      },
      requiredStart: requiredStart, requiredEnd: requiredEnd
    )
  }

  enum CoverageOutcome: String { case uncomputable, gap, covered }

  static func coverageOutcome(
    referenceEninSeconds: UInt16?,
    validFromUnixSeconds: Int64,
    validUntilUnixSeconds: Int64,
    coverageIntervals: [(from: Int64, to: Int64)]
  ) -> CoverageOutcome {
    let code = ExportedKotlinPackages.org.levarac.parallax.venue.venueScheduleCoverageCode(
      referenceEninSeconds: referenceEninSeconds.map { Int64($0) },
      validFromUnixSeconds: validFromUnixSeconds, validUntilUnixSeconds: validUntilUnixSeconds,
      coverageIntervals: coverageIntervals.map {
        ExportedKotlinPackages.org.levarac.parallax.venue.VenueScheduleInterval(start: $0.from, end: $0.to, eninSeconds: 1)
      }
    )
    return CoverageOutcome(rawValue: code) ?? .uncomputable
  }

}

/// Production `VenueBundleVerifying`. This is the first production caller of
/// the shared decode/identity/lease functions and of Barnard's B005 envelope
/// verification together; see `docs/venue-serving-contract.md` and beid#432.
///
/// Lives in this file because `VenueImportedBundle` and `VenueServePermit`
/// have `fileprivate` initializers by design (see their doc comments above):
/// only code in this file may construct a production receipt or permit.
///
/// `evaluate` re-reads the registry and re-derives identity from the
/// receipt's own stored bytes on every call — it never reuses the
/// `VenueBundleIdentity` `importBundle` saw. Caching that would let a
/// registry update after import stay invisible ("cache consistency is not
/// freshness"), which is exactly the failure mode `staleDefinition` exists
/// to catch.
@MainActor
final class ProductionVenueBundleVerifier: VenueBundleVerifying {
  private let registryClient: ExportedKotlinPackages.org.levarac.parallax.registry.RegistryClient?
  private let nameValidator: any BarnardB005DisplayNameNormalizing & Sendable

  private struct NativeNameValidator: BarnardB005DisplayNameNormalizing, Sendable {
    func isNormalizedNFC(_ value: String) -> Bool {
      BarnardB005NativeDisplayNameNormalizer().isNormalizedNFC(value)
    }
  }

  // Swift Export omits Sendable. The resolution, registry context and read
  // key are immutable Kotlin snapshots, and verification only reads them.
  private struct RegistrySnapshot: @unchecked Sendable {
    let resolution: ExportedKotlinPackages.org.levarac.parallax.registry.RegistryResolution
  }

  private typealias RegistryResolver = @MainActor @Sendable (String) async -> RegistrySnapshot?

  /// Owns one registry read's continuation and request handle. Cancellation
  /// is allowed to race the SDK callback, so completion is guarded here
  /// rather than relying on the SDK to suppress a late callback.
  /// Internal for deterministic native tests of the exactly-once boundary.
  /// It remains scoped to the production verifier and is not a public API.
  @MainActor
  final class RegistryResolutionOperation: @unchecked Sendable {
    private let lock = NSLock()
    private var continuation: CheckedContinuation<
      ExportedKotlinPackages.org.levarac.parallax.registry.RegistryResolution?, Never
    >?
    private var request: (any VenueRegistryRequestCancellable)?
    private var finished = false

    var hasContinuation: Bool {
      lock.lock(); defer { lock.unlock() }
      return continuation != nil
    }

    func setContinuation(
      _ continuation: CheckedContinuation<
        ExportedKotlinPackages.org.levarac.parallax.registry.RegistryResolution?, Never
      >
    ) {
      lock.lock()
      self.continuation = continuation
      let shouldCancel = finished
      if shouldCancel { self.continuation = nil }
      lock.unlock()
      if shouldCancel {
        continuation.resume(returning: nil)
        cancelRequest()
      }
    }

    func setRequest(_ request: any VenueRegistryRequestCancellable) {
      lock.lock()
      self.request = request
      let shouldCancel = finished
      lock.unlock()
      if shouldCancel { request.cancel() }
    }

    func finish(
      _ resolution: ExportedKotlinPackages.org.levarac.parallax.registry.RegistryResolution?
    ) {
      lock.lock()
      guard !finished else { lock.unlock(); return }
      finished = true
      let continuation = self.continuation
      self.continuation = nil
      self.request = nil
      lock.unlock()
      continuation?.resume(returning: resolution)
    }

    func cancel() {
      lock.lock()
      guard !finished else { lock.unlock(); return }
      finished = true
      let continuation = self.continuation
      self.continuation = nil
      lock.unlock()
      cancelRequest()
      continuation?.resume(returning: nil)
    }

    private func cancelRequest() {
      lock.lock()
      let request = self.request
      self.request = nil
      lock.unlock()
      request?.cancel()
    }
  }

  init(
    registryClient: ExportedKotlinPackages.org.levarac.parallax.registry.RegistryClient?,
    nameValidator: any BarnardB005DisplayNameNormalizing & Sendable = NativeNameValidator()
  ) {
    self.registryClient = registryClient
    self.nameValidator = nameValidator
  }

  func importBundle(bundleBytes: Data, handoffBytes: Data) async -> VenueImportResult {
    await Self.verifyImport(
      artifact: VenuePublicArtifact(bundleBytes: bundleBytes, handoffBytes: handoffBytes),
      nameValidator: nameValidator,
      resolveRegistry: { await self.resolveRegistry(eventIdHex: $0) }
    )
  }

  // Stay in the caller's task so the registry request sees its cancellation.
  @concurrent
  private nonisolated static func verifyImport(
    artifact: VenuePublicArtifact,
    nameValidator: any BarnardB005DisplayNameNormalizing & Sendable,
    resolveRegistry: RegistryResolver
  ) async -> VenueImportResult {
    switch await Self.verifyIdentity(artifact: artifact, resolveRegistry: resolveRegistry) {
    case .malformed:
      return .rejected(.malformedOrOutOfBounds)
    case .noClient:
      return .rejected(.registryUnavailable)
    case .rejected(let code):
      return .rejected(VenueBundleVerificationLogic.importFailure(forIdentityCode: code) ?? .definitionRejected)
    case .ok(let identity):
      let bundle = identity.bundle
      // Identity is sound, but this host serves open events only. Refusing
      // here rather than at serving time is what makes the outcome legible:
      // the operator is told when they load the pack.
      if let failure = VenueBundleVerificationLogic.importFailure(
        forProjection: Self.definitionProjection(of: identity.definition)
      ) {
        return .rejected(failure)
      }
      guard case .usable(let barnardDefinition) = Self.barnardDefinition(from: identity.definition),
            let schedule = Self.importSchedule(
              bundle: bundle, definition: barnardDefinition, nameValidator: nameValidator
      ).schedule
      else {
        return .rejected(.definitionRejected)
      }
      return .imported(VenueImportedBundle(
        identity: VenueArtifactIdentity(
          eventIdHex: Self.hexString(Self.swiftBytes(fromKotlin: bundle.eventId.toByteArray())),
          definitionSequence: bundle.definitionSequence,
          bundleDigestHex: Self.hexString(Self.swiftBytes(fromKotlin: bundle.bundleDigest.toByteArray()))
        ),
        publicArtifact: artifact,
        broadcastUntilUnixSeconds: schedule.requiredEndEnin * Int64(schedule.eninSeconds),
        registrarHex: identity.definition.registrarHex
      ))
    }
  }

  /// Barnard owns decoding/signatures/agreement; shared owns the complete schedule.
  private nonisolated static func importSchedule(
    bundle: ExportedKotlinPackages.org.levarac.parallax.venue.VenueBundle,
    definition: BarnardEventDefinitionV1,
    nameValidator: any BarnardB005DisplayNameNormalizing
  ) -> ExportedKotlinPackages.org.levarac.parallax.venue.VenueScheduleCheck {
    let scheduling: [ExportedKotlinPackages.org.levarac.parallax.venue.VenueVerifiedScheduling?] =
      (0..<Int(bundle.envelopeCount)).map { index in
        guard let bytes = bundle.envelopeAt(index: Int32(index)) else { return nil }
        let signed = Self.swiftBytes(fromKotlin: bytes)
        guard let container = BarnardB005EnvelopeV2.encodeContainer(relayHopCount: 0, signedEnvelope: signed),
          let hint = BarnardB005EnvelopeV2.schedulingFields(container: container),
          hint.eninSeconds > 0,
          let verified = BarnardB005EnvelopeV2.verify(
            container: container, currentEnin: hint.validFromEnin, nameValidator: nameValidator
          ),
          BarnardB005EnvelopeV2.registryAgreement(verified, definition: definition) == .agrees
        else { return nil }
        return ExportedKotlinPackages.org.levarac.parallax.venue.VenueVerifiedScheduling(
          validFromEnin: verified.validFromEnin, validThroughEnin: verified.validThroughEnin,
          relayExpiresAtEnin: verified.relayExpiresAtEnin, eninSeconds: Int32(verified.eninSeconds),
          verifiedAtEnin: hint.validFromEnin
        )
      }
    return ExportedKotlinPackages.org.levarac.parallax.venue.verifyVenueBundleSchedule(
      envelopes: scheduling, validFromUnixSeconds: definition.validFromUnixSeconds,
      validUntilUnixSeconds: definition.validUntilUnixSeconds
    )
  }

  func evaluate(_ imported: VenueImportedBundle, clock: VenueClockReading) async -> VenueServingDecision {
    guard case .available(let now) = clock else {
      return .blocked(VenueServingRejection(reason: .clockUnavailable)!)
    }
    return await Self.verifyServing(
      artifact: imported.publicArtifact, now: now, nameValidator: nameValidator,
      resolveRegistry: { await self.resolveRegistry(eventIdHex: $0) }
    )
  }

  @concurrent
  private nonisolated static func verifyServing(
    artifact: VenuePublicArtifact,
    now: Int64,
    nameValidator: any BarnardB005DisplayNameNormalizing & Sendable,
    resolveRegistry: RegistryResolver
  ) async -> VenueServingDecision {
    switch await Self.verifyIdentity(artifact: artifact, resolveRegistry: resolveRegistry) {
    case .malformed, .noClient:
      return .blocked(VenueServingRejection(reason: .registryUnavailable)!)
    case .rejected(let code):
      return .blocked(Self.reimportFailureRejection(forIdentityCode: code))
    case .ok(let identity):
      return Self.evaluateCurrentLease(identity: identity, now: now, nameValidator: nameValidator)
    }
  }

  // MARK: - Identity

  private enum IdentityOutcome {
    case malformed
    case ok(ExportedKotlinPackages.org.levarac.parallax.venue.VenueBundleIdentity)
    case rejected(String)
    /// No client is configured, or cancellation completed the request
    /// before a response arrived. A failure response still goes through
    /// `verifyVenueBundleIdentity`.
    case noClient
  }

  private nonisolated(nonsending) static func verifyIdentity(
    artifact: VenuePublicArtifact,
    resolveRegistry: RegistryResolver
  ) async -> IdentityOutcome {
    // The hex entry points handle conversion to Kotlin ByteArray. Swift
    // Export's ByteArray constructor is a fatalError() stub in this toolchain.
    guard
      let bundle = ExportedKotlinPackages.org.levarac.parallax.venue.decodeVenueBundleHex(
        hex: Self.hexString([UInt8](artifact.bundleBytes))
      ),
      let handoff = ExportedKotlinPackages.org.levarac.parallax.venue.decodeVenueHandoffHex(
        hex: Self.hexString([UInt8](artifact.handoffBytes))
      )
    else { return .malformed }

    let eventIdHex = Self.hexString(Self.swiftBytes(fromKotlin: bundle.eventId.toByteArray()))
    guard let snapshot = await resolveRegistry(eventIdHex) else {
      return .noClient
    }
    let check = ExportedKotlinPackages.org.levarac.parallax.venue.verifyVenueBundleIdentity(
      bundle: bundle, handoff: handoff, registry: snapshot.resolution
    )
    if let identity = check.identity { return .ok(identity) }
    return .rejected(check.failureCode ?? "unknown")
  }

  private func resolveRegistry(
    eventIdHex: String
  ) async -> RegistrySnapshot? {
    guard let registryClient else { return nil }
    let operation = RegistryResolutionOperation()
    return await withTaskCancellationHandler(operation: {
      let resolution = await withCheckedContinuation {
        (continuation: CheckedContinuation<
          ExportedKotlinPackages.org.levarac.parallax.registry.RegistryResolution?, Never
        >) in
          operation.setContinuation(continuation)
          let request = registryClient.resolve(
            eventIdHex: eventIdHex,
            pin: ExportedKotlinPackages.org.levarac.parallax.registry.safeRegistryReadPin()
          ) { resolution in
            operation.finish(resolution)
          }
          operation.setRequest(BarnardVenueRegistryRequest(request))
          if Task.isCancelled { operation.cancel() }
        }
      return resolution.map(RegistrySnapshot.init)
    }, onCancel: {
      Task { @MainActor in operation.cancel() }
    })
  }

  /// Maps a re-verification failure (identity re-checked inside `evaluate`,
  /// not `importBundle`) to a `VenueServingBlock`. `shared/`'s identity
  /// codes have no serving-block counterpart at all -- `verifyVenueBundleIdentity`
  /// is clock-free and `VenueServingBlock` is about the current instant --
  /// so this is a native-only judgement call, not a `shared/`-specified
  /// mapping. `handoff_mismatch` and `deployment_mismatch` are pure
  /// functions of bytes that already imported successfully once, so
  /// reaching them here should not happen in practice; they still need a
  /// safe mapping, so they share the `staleDefinition` bucket with
  /// `definition_not_registered`/`invalid_definition` ("this bundle's
  /// registration truth changed, or was never sound enough to keep
  /// serving"). `registry_unavailable`/`registry_source_mismatch` are the
  /// two that can genuinely change between calls (a network flake, or a
  /// reconfigured reader address) and map to `.registryUnavailable`.
  private nonisolated static func reimportFailureRejection(forIdentityCode code: String) -> VenueServingRejection {
    let reason: VenueServingBlock =
      switch code {
      case "registry_unavailable", "registry_source_mismatch": .registryUnavailable
      default: .staleDefinition
      }
    return VenueServingRejection(reason: reason)!
  }

  // MARK: - Current lease

  /// Re-verifies every envelope against the current clock's ENIN, then asks
  /// `shared/` for the current decision.
  ///
  /// The probe reads each envelope's own untrusted `eninSeconds` hint (from
  /// `schedulingFields(container:)`) only to CHOOSE which ENIN to ask
  /// `BarnardB005EnvelopeV2.verify` about, which is exactly the trust
  /// boundary `BarnardB005SchedulingFields` documents. A successful
  /// verification then reveals the envelope's true (verified)
  /// `[validFromEnin, relayExpiresAtEnin)` window, since those bounds are
  /// envelope-level constants independent of which ENIN inside them `verify`
  /// was asked about.
  ///
  /// `registryAgreement` is checked here, never left to
  /// `evaluateVenueCurrentLease`: `shared/` cannot verify that a
  /// `VenueVerifiedScheduling` actually came from the SDK or that it
  /// matches the anchored definition, so an envelope that verifies but
  /// disagrees with the registry is treated as rejected, exactly like a
  /// failed signature.
  ///
  /// Import has already rejected any bundle that does not provide complete
  /// signed schedule coverage. This method therefore keeps its responsibility
  /// narrow: re-verify the selected current lease through Barnard at the live
  /// clock ENIN and ask shared code which current lease is eligible.
  private nonisolated static func evaluateCurrentLease(
    identity: ExportedKotlinPackages.org.levarac.parallax.venue.VenueBundleIdentity,
    now: Int64,
    nameValidator: any BarnardB005DisplayNameNormalizing
  ) -> VenueServingDecision {
    let bundle = identity.bundle
    let barnardDefinition: BarnardEventDefinitionV1
    switch Self.barnardDefinition(from: identity.definition) {
    case .usable(let definition):
      barnardDefinition = definition
    case .gatedUnsupported:
      // `importBundle` already refuses a gated definition
      // (`.gatedEventUnsupported`), so reaching this arm means the registry
      // replaced the definition with a gated one AFTER a successful import.
      // That is exactly what `staleDefinition` means -- "this bundle's
      // registration truth changed" -- and its copy, which tells the operator
      // a newer definition exists and to load the current bundle, is true
      // here. A native-only `VenueServingBlock` case is not available:
      // `VenueCurrentLease.kt:50-53` requires these raw values to match
      // `shared/`'s block codes verbatim, with no translation step.
      return .blocked(VenueServingRejection(reason: .staleDefinition)!)
    case .unusable:
      // The anchored definition carries no usable joinMode/eventCodeHash
      // pair, so no envelope can be compared against it at all. There is no
      // dedicated outcome for this; every candidate is treated as rejected.
      return .blocked(VenueServingRejection(reason: .envelopeRejected)!)
    }

    let envelopeCount = Int(bundle.envelopeCount)
    var currentLeaseCandidates:
      [ExportedKotlinPackages.org.levarac.parallax.venue.VenueVerifiedScheduling?] = []
    var servableByIndex: [Int: (verified: BarnardB005VerifiedEnvelope, container: [UInt8])] = [:]

    for index in 0..<envelopeCount {
      guard let kotlinBytes = bundle.envelopeAt(index: Int32(index)) else {
        currentLeaseCandidates.append(nil)
        continue
      }
      let envelopeBytes = Self.swiftBytes(fromKotlin: kotlinBytes)
      guard
        let container = BarnardB005EnvelopeV2.encodeContainer(relayHopCount: 0, signedEnvelope: envelopeBytes),
        let hint = BarnardB005EnvelopeV2.schedulingFields(container: container),
        hint.eninSeconds > 0
      else {
        currentLeaseCandidates.append(nil)
        continue
      }

      let currentEninGuess = VenueBundleVerificationLogic.floorDiv(now, Int64(hint.eninSeconds))
      guard
        let leaseVerified = BarnardB005EnvelopeV2.verify(
          container: container, currentEnin: currentEninGuess, nameValidator: nameValidator
        ),
        BarnardB005EnvelopeV2.registryAgreement(leaseVerified, definition: barnardDefinition) == .agrees
      else {
        currentLeaseCandidates.append(nil)
        continue
      }
      currentLeaseCandidates.append(
        ExportedKotlinPackages.org.levarac.parallax.venue.VenueVerifiedScheduling(
          validFromEnin: leaseVerified.validFromEnin,
          validThroughEnin: leaseVerified.validThroughEnin,
          relayExpiresAtEnin: leaseVerified.relayExpiresAtEnin,
          eninSeconds: Int32(leaseVerified.eninSeconds),
          verifiedAtEnin: currentEninGuess
        )
      )
      servableByIndex[index] = (leaseVerified, container)
    }

    // Every envelope was verified at import and the complete schedule gate
    // ran against those verified bounds. The current-clock pass below remains
    // necessary because the selected lease must still be freshly verified at
    // the live ENIN before shared code can permit serving.
    let decision = ExportedKotlinPackages.org.levarac.parallax.venue.evaluateVenueCurrentLease(
      identity: identity, candidates: currentLeaseCandidates, clockUnixSeconds: now
    )
    if let lease = decision.lease {
      guard let servable = servableByIndex[Int(lease.selectedEnvelopeIndex)] else {
        // Unreachable in practice: shared/ can only select an index this
        // loop marked servable. Fails closed rather than force-unwrapping.
        return .blocked(VenueServingRejection(reason: .envelopeRejected)!)
      }
      let permit = VenueServePermit(
        identity: VenueArtifactIdentity(
          eventIdHex: Self.hexString(Self.swiftBytes(fromKotlin: bundle.eventId.toByteArray())),
          definitionSequence: bundle.definitionSequence,
          bundleDigestHex: Self.hexString(Self.swiftBytes(fromKotlin: bundle.bundleDigest.toByteArray()))
        ),
        container: Data(servable.container),
        displayName: servable.verified.eventDisplayName,
        payloadDigestHex: Self.sha256Hex(servable.verified.signedEnvelope),
        currentEnin: lease.currentEnin,
        // The ENIN's own inclusive start, from the SAME `eninSeconds` the
        // envelope was verified with and that `shared/` used to derive both
        // `currentEnin` (floorDiv of the clock) and `stopAtUnixSeconds`
        // ((currentEnin + 1) * eninSeconds). Multiplying here rather than
        // dividing `stopAtUnixSeconds` back down keeps this independent of
        // that relationship instead of assuming it.
        startAtUnixSeconds: lease.currentEnin * Int64(servable.verified.eninSeconds),
        stopAtUnixSeconds: lease.stopAtUnixSeconds,
        relayHopCount: Int(servable.verified.relayHopCount)
      )
      return .permitted(permit)
    }

    // shared/'s block codes match VenueServingBlock's case names verbatim
    // by design; a lookup miss means shared/ added a case native has not
    // caught up to yet, which fails closed to registryUnavailable rather
    // than guessing.
    let reason = VenueBundleVerificationLogic.servingBlock(forCode: decision.blockCode ?? "") ?? .registryUnavailable
    let recheck = reason == .notStarted ? decision.recheckAtUnixSeconds : nil
    return .blocked(
      VenueServingRejection(reason: reason, recheckAtUnixSeconds: recheck)
        ?? VenueServingRejection(reason: .registryUnavailable)!
    )
  }

  /// Why this is not an optional: see
  /// `VenueBundleVerificationLogic.DefinitionProjection`. A gated definition
  /// and a malformed one are different facts and must not share one `nil`.
  private enum DefinitionOutcome {
    case usable(BarnardEventDefinitionV1)
    case gatedUnsupported
    case unusable
  }

  /// The one place a `shared/` `EventDefinition` is read into the classifier,
  /// so `importBundle` and `evaluate` cannot drift apart on what "gated"
  /// means.
  private nonisolated static func definitionProjection(
    of definition: ExportedKotlinPackages.org.levarac.parallax.registry.EventDefinition
  ) -> VenueBundleVerificationLogic.DefinitionProjection {
    VenueBundleVerificationLogic.definitionProjection(
      for: ExportedKotlinPackages.org.levarac.parallax.venue.classifyVenueDefinition(definition: definition)
    )
  }

  private nonisolated static func barnardDefinition(
    from definition: ExportedKotlinPackages.org.levarac.parallax.registry.EventDefinition
  ) -> DefinitionOutcome {
    switch Self.definitionProjection(of: definition) {
    case .gatedUnsupported:
      return .gatedUnsupported
    case .unusable:
      return .unusable
    case .open:
      // `shared/` returns `OPEN_WITH_EVENT_CODE_HASH` only for an open
      // definition carrying a well-formed 8-byte hash, so all three of these
      // hold by construction. They are re-checked rather than force-unwrapped
      // because `BarnardEventDefinitionV1` is about to be handed these exact
      // bytes: the length is a precondition of the value being built here, not
      // a restatement of shared's verdict, and a later change on either side
      // degrades to a refusal instead of a crash.
      guard
        let eventCodeHash = definition.eventCodeHashHex.flatMap({ Self.bytes(fromHex: $0) }),
        eventCodeHash.count == 8,
        let joinMode = VenueBundleVerificationLogic.barnardJoinMode(definition.joinMode)
      else { return .unusable }
      return .usable(BarnardEventDefinitionV1(
        eventId: Self.swiftBytes(fromKotlin: definition.eventId.toByteArray()),
        keySetDigest: Self.swiftBytes(fromKotlin: definition.keySetDigest.toByteArray()),
        joinMode: joinMode,
        eventCodeHash: eventCodeHash,
        validFromUnixSeconds: definition.validFrom.value,
        validUntilUnixSeconds: definition.validUntil.value
      ))
    }
  }

  // MARK: - Byte/hex conversions

  private nonisolated static func swiftBytes(fromKotlin bytes: ExportedKotlinPackages.kotlin.ByteArray) -> [UInt8] {
    VenueKotlinBytes.swiftBytes(bytes)
  }

  private nonisolated static func hexString(_ bytes: [UInt8]) -> String {
    VenueKotlinBytes.hexString(bytes)
  }

  private nonisolated static func bytes(fromHex hex: String) -> [UInt8]? {
    let clean = hex.hasPrefix("0x") || hex.hasPrefix("0X") ? String(hex.dropFirst(2)) : hex
    guard clean.count % 2 == 0 else { return nil }
    var result: [UInt8] = []
    result.reserveCapacity(clean.count / 2)
    var index = clean.startIndex
    while index < clean.endIndex {
      let next = clean.index(index, offsetBy: 2)
      guard let byte = UInt8(clean[index..<next], radix: 16) else { return nil }
      result.append(byte)
      index = next
    }
    return result
  }

  private nonisolated static func sha256Hex(_ bytes: [UInt8]) -> String {
    SHA256.hash(data: Data(bytes)).map { String(format: "%02x", $0) }.joined()
  }
}

#if DEBUG
/// Only for the test-target scripted fake. These factories do not exist in a
/// shipping configuration and are not a replacement for provider verification.
enum VenueServingContractTestFactory {
  static func imported(
    identity: VenueArtifactIdentity,
    publicArtifact: VenuePublicArtifact
  ) -> VenueImportedBundle {
    VenueImportedBundle(identity: identity, publicArtifact: publicArtifact)
  }

  static func permit(
    identity: VenueArtifactIdentity,
    container: Data,
    displayName: String,
    payloadDigestHex: String,
    currentEnin: Int64,
    startAtUnixSeconds: Int64,
    stopAtUnixSeconds: Int64,
    relayHopCount: Int = 0
  ) -> VenueServePermit {
    VenueServePermit(
      identity: identity,
      container: container,
      displayName: displayName,
      payloadDigestHex: payloadDigestHex,
      currentEnin: currentEnin,
      startAtUnixSeconds: startAtUnixSeconds,
      stopAtUnixSeconds: stopAtUnixSeconds,
      relayHopCount: relayHopCount
    )
  }
}
#endif
