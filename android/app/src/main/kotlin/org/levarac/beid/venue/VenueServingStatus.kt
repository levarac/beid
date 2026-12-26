package org.levarac.beid.venue

/**
 * Why a link never became a request. Nothing was fetched and nothing was verified, so this
 * is not a [VenueServingStatus]: a mistyped link must not end a running broadcast.
 */
internal enum class VenueLinkFailure {
    /** The shared decoder found no handoff in it. */
    MALFORMED_LINK,

    /** A valid handoff that does not say where its bundle is. */
    MISSING_BUNDLE_URL,

    /** The bundle's address is not one this app fetches. */
    UNSUPPORTED_BUNDLE_URL,
}

internal sealed interface VenueLinkReading {
    class Readable(val bundleUrl: String, val handoffBytes: ByteArray) : VenueLinkReading
    data class Refused(val failure: VenueLinkFailure) : VenueLinkReading
}

/** Why a pack's identity was not verified. [sharedCode] is the code `verifyVenueBundleIdentity` gives. */
internal enum class VenueImportFailure(val sharedCode: String? = null) {
    MALFORMED_OR_OUT_OF_BOUNDS,
    HANDOFF_MISMATCH("handoff_mismatch"),
    UNSUPPORTED_DEPLOYMENT("deployment_mismatch"),
    REGISTRY_UNAVAILABLE("registry_unavailable"),
    REGISTRY_SOURCE_MISMATCH("registry_source_mismatch"),
    ANCHORED_RECORD_MISSING("definition_not_registered"),
    DEFINITION_REJECTED("invalid_definition"),

    /** The event asks for a code to enter. This app does not broadcast such events. */
    GATED_EVENT_UNSUPPORTED,
    ;

    companion object {
        fun ofSharedCode(code: String?): VenueImportFailure =
            entries.firstOrNull { it.sharedCode != null && it.sharedCode == code } ?: DEFINITION_REJECTED
    }
}

/**
 * The public bytes of a pack whose identity was verified. This does not say that it may be
 * broadcast now: only [VenuePackImporter.evaluate] decides that, and it reads these bytes again.
 */
internal class VenueImportedPack(
    val bundleBytes: ByteArray,
    val handoffBytes: ByteArray,
    /** The end of the signed schedule. No permit reaches beyond it, and most end long before. */
    val scheduleEndsAtUnixSeconds: Long,
)

internal sealed interface VenueImportResult {
    class Imported(val pack: VenueImportedPack) : VenueImportResult
    data class Rejected(val failure: VenueImportFailure) : VenueImportResult
}

/** Permission to broadcast [container] from [startAtUnixSeconds] until just before [stopAtUnixSeconds]. */
internal data class VenueServePermit(
    val eventIdHex: String,
    val displayName: String,
    val registrarHex: String,
    val bundleDigestHex: String,
    val relayHopCount: Int,
    val scheduleEndsAtUnixSeconds: Long,
    val container: ByteArray,
    val startAtUnixSeconds: Long,
    val stopAtUnixSeconds: Long,
) {
    fun covers(unixSeconds: Long): Boolean = unixSeconds in startAtUnixSeconds until stopAtUnixSeconds
}

/** Why a verified pack may not be broadcast now. [sharedCode] is the code `evaluateVenueCurrentLease` gives. */
internal enum class VenueServingBlock(val sharedCode: String) {
    CLOCK_UNAVAILABLE("clockUnavailable"),
    NOT_STARTED("notStarted"),
    EXPIRED("expired"),
    NO_CURRENT_ENVELOPE("noCurrentEnvelope"),
    ENVELOPE_REJECTED("envelopeRejected"),
    STALE_DEFINITION("staleDefinition"),
    REGISTRY_UNAVAILABLE("registryUnavailable"),
    ;

    companion object {
        fun ofSharedCode(code: String?): VenueServingBlock =
            entries.firstOrNull { it.sharedCode == code } ?: REGISTRY_UNAVAILABLE
    }
}

internal sealed interface VenueServingDecision {
    data class Permitted(val permit: VenueServePermit) : VenueServingDecision

    /** Only [VenueServingBlock.NOT_STARTED] names a time at which another check can pass. */
    data class Blocked(val reason: VenueServingBlock, val recheckAtUnixSeconds: Long? = null) : VenueServingDecision
}

/** What the selected pack is doing. Android's counterpart of iOS's `VenueServingStatus`. */
internal sealed interface VenueServingStatus {
    /** Nothing is selected. A saved pack may exist, but it is unchecked. */
    data object Idle : VenueServingStatus
    data object Acquiring : VenueServingStatus
    data object Importing : VenueServingStatus
    data object Evaluating : VenueServingStatus
    data class Ready(val permit: VenueServePermit) : VenueServingStatus

    /** The radio accepted the container. That does not confirm that it is on air. */
    data class Serving(val permit: VenueServePermit) : VenueServingStatus
    data class Blocked(val rejection: VenueServingDecision.Blocked) : VenueServingStatus
    data class ImportRejected(val failure: VenueImportFailure) : VenueServingStatus

    /** The bundle did not arrive, so nothing was verified and nothing was rejected. */
    data object AcquisitionFailed : VenueServingStatus

    /** The radio failed. This says nothing about the pack. */
    data class RadioRefused(val failure: VenueRadioFailure) : VenueServingStatus
}
