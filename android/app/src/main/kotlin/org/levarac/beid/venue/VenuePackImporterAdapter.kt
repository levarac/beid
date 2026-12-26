package org.levarac.beid.venue

import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.levarac.barnard.BarnardB005EnvelopeV2
import org.levarac.barnard.BarnardB005VerifiedEnvelope
import org.levarac.barnard.BarnardEventDefinitionV1
import org.levarac.barnard.BarnardRegistryAgreement
import org.levarac.parallax.registry.EventDefinition
import org.levarac.parallax.registry.EventJoinMode
import org.levarac.parallax.registry.RegistryClient
import org.levarac.parallax.registry.RegistryResolution
import org.levarac.parallax.registry.safeRegistryReadPin
import org.levarac.parallax.venue.MAX_VENUE_BUNDLE_BYTES
import org.levarac.parallax.venue.VenueBundleIdentity
import org.levarac.parallax.venue.VenueDefinitionClassification
import org.levarac.parallax.venue.VenueVerifiedScheduling
import org.levarac.parallax.venue.classifyVenueDefinition
import org.levarac.parallax.venue.decodeVenueBundle
import org.levarac.parallax.venue.decodeVenueHandoff
import org.levarac.parallax.venue.decodeVenueHandoffLink
import org.levarac.parallax.venue.decodeVenueHandoffLinkBytes
import org.levarac.parallax.venue.evaluateVenueCurrentLease
import org.levarac.parallax.venue.venueFloorDiv
import org.levarac.parallax.venue.verifyVenueBundleSchedule
import org.levarac.parallax.venue.verifyVenueBundleIdentity
import kotlin.coroutines.resume

internal fun interface VenueBundleAcquirer {
    suspend fun acquire(url: String): ByteArray?
}

/** Reads at most [maxBytes] plus one lookahead byte, rejecting oversized bodies. */
internal fun readBoundedVenueBundle(input: InputStream, maxBytes: Int): ByteArray? {
    val buffer = ByteArray(maxBytes + 1)
    var total = 0
    while (total < buffer.size) {
        val count = input.read(buffer, total, buffer.size - total)
        if (count == -1) break
        total += count
    }
    return if (total <= maxBytes) buffer.copyOf(total) else null
}

/** HTTPS-only, redirect-refusing, bounded acquisition for the public pack. */
internal class HttpsVenueBundleAcquirer : VenueBundleAcquirer {
    override suspend fun acquire(url: String): ByteArray? = withContext(Dispatchers.IO) {
        val parsed = runCatching { URI(url) }.getOrNull() ?: return@withContext null
        if (!parsed.isAbsolute || parsed.scheme.lowercase() != "https") return@withContext null
        val connection = runCatching { URL(url).openConnection() as HttpURLConnection }.getOrNull()
            ?: return@withContext null
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 30_000
            connection.readTimeout = 30_000
            if (connection.responseCode !in 200..299) return@withContext null
            if (connection.contentLengthLong > MAX_VENUE_BUNDLE_BYTES) return@withContext null
            connection.inputStream.use { input ->
                readBoundedVenueBundle(input, MAX_VENUE_BUNDLE_BYTES)
            }
        } catch (_: Exception) {
            null
        } finally {
            connection.disconnect()
        }
    }
}

/** Thin native composition: shared decodes, verifies identity, and decides readiness. */
internal class SharedVenuePackImporter(
    private val registryClient: RegistryClient?,
    private val acquirer: VenueBundleAcquirer = HttpsVenueBundleAcquirer(),
) : VenuePackImporter {
    override fun readLink(link: String): VenueLinkReading {
        val handoffBytes = decodeVenueHandoffLinkBytes(link)
            ?: return VenueLinkReading.Refused(VenueLinkFailure.MALFORMED_LINK)
        val handoff = decodeVenueHandoffLink(link)
            ?: return VenueLinkReading.Refused(VenueLinkFailure.MALFORMED_LINK)
        val bundleUrl = handoff.bundleUrl
            ?: return VenueLinkReading.Refused(VenueLinkFailure.MISSING_BUNDLE_URL)
        val uri = runCatching { URI(bundleUrl) }.getOrNull()
        if (uri?.isAbsolute != true || uri.scheme.lowercase() != "https") {
            return VenueLinkReading.Refused(VenueLinkFailure.UNSUPPORTED_BUNDLE_URL)
        }
        return VenueLinkReading.Readable(bundleUrl, handoffBytes)
    }

    override suspend fun fetchBundle(bundleUrl: String): ByteArray? = acquirer.acquire(bundleUrl)

    override suspend fun importBundle(bundleBytes: ByteArray, handoffBytes: ByteArray): VenueImportResult {
        val identity = when (val check = verifyIdentity(bundleBytes, handoffBytes)) {
            is IdentityCheck.Verified -> check.identity
            is IdentityCheck.Failed -> return VenueImportResult.Rejected(check.failure)
        }
        val bundle = identity.bundle
        val definition = identity.definition
        val barnardDefinition = when (classifyVenueDefinition(definition)) {
            VenueDefinitionClassification.GATED_REQUIRES_EXTERNAL_HASH ->
                return VenueImportResult.Rejected(VenueImportFailure.GATED_EVENT_UNSUPPORTED)
            VenueDefinitionClassification.NO_USABLE_JOIN_DECLARATION -> null
            VenueDefinitionClassification.OPEN_WITH_EVENT_CODE_HASH -> barnardDefinition(definition)
        } ?: return VenueImportResult.Rejected(VenueImportFailure.DEFINITION_REJECTED)
        // Import is clock-free: even future envelopes must verify at their own start.
        // Never use a current lease as evidence of complete signed schedule coverage.
        val importScheduling = List(bundle.envelopeCount) { index ->
            val container = bundle.envelopeAt(index)?.let { BarnardB005EnvelopeV2.encodeContainer(0, it) }
            val hint = container?.let(BarnardB005EnvelopeV2::schedulingFields)
            val verified = if (container != null && hint != null && hint.eninSeconds > 0) {
                BarnardB005EnvelopeV2.verify(container, hint.validFromEnin)
            } else null
            if (verified == null || BarnardB005EnvelopeV2.registryAgreement(verified, barnardDefinition) !is BarnardRegistryAgreement.Agrees) {
                null
            } else {
                VenueVerifiedScheduling(
                    verified.validFromEnin, verified.validThroughEnin, verified.relayExpiresAtEnin,
                    verified.eninSeconds, hint!!.validFromEnin,
                )
            }
        }
        val schedule = verifyVenueBundleSchedule(
            importScheduling, definition.validFrom.value, definition.validUntil.value,
        ).schedule ?: return VenueImportResult.Rejected(VenueImportFailure.DEFINITION_REJECTED)
        return VenueImportResult.Imported(
            VenueImportedPack(bundleBytes, handoffBytes, schedule.requiredEndEnin * schedule.eninSeconds),
        )
    }

    // Separate serve-time gate: a valid import alone neither permits nor starts radio.
    override suspend fun evaluate(pack: VenueImportedPack, nowUnixSeconds: Long): VenueServingDecision {
        val identity = when (val check = verifyIdentity(pack.bundleBytes, pack.handoffBytes)) {
            is IdentityCheck.Verified -> check.identity
            is IdentityCheck.Failed -> return VenueServingDecision.Blocked(check.failure.asServingBlock())
        }
        val bundle = identity.bundle
        val definition = identity.definition
        val barnardDefinition = when (classifyVenueDefinition(definition)) {
            // The import refuses gated events, so the definition was replaced after it.
            VenueDefinitionClassification.GATED_REQUIRES_EXTERNAL_HASH ->
                return VenueServingDecision.Blocked(VenueServingBlock.STALE_DEFINITION)
            VenueDefinitionClassification.NO_USABLE_JOIN_DECLARATION -> null
            VenueDefinitionClassification.OPEN_WITH_EVENT_CODE_HASH -> barnardDefinition(definition)
        } ?: return VenueServingDecision.Blocked(VenueServingBlock.ENVELOPE_REJECTED)
        val candidates = ArrayList<VenueVerifiedScheduling?>(bundle.envelopeCount)
        val containers = HashMap<Int, Pair<ByteArray, BarnardB005VerifiedEnvelope>>()
        repeat(bundle.envelopeCount) { index ->
            val signed = bundle.envelopeAt(index)
            val container = signed?.let { BarnardB005EnvelopeV2.encodeContainer(0, it) }
            val hint = container?.let(BarnardB005EnvelopeV2::schedulingFields)
            val currentEnin = hint?.eninSeconds?.takeIf { it > 0 }?.let { venueFloorDiv(nowUnixSeconds, it.toLong()) }
            val verified = container?.let { BarnardB005EnvelopeV2.verify(it, currentEnin) }
            if (verified == null || BarnardB005EnvelopeV2.registryAgreement(verified, barnardDefinition) !is BarnardRegistryAgreement.Agrees) {
                candidates += null
            } else {
                candidates += VenueVerifiedScheduling(
                    verified.validFromEnin,
                    verified.validThroughEnin,
                    verified.relayExpiresAtEnin,
                    verified.eninSeconds,
                    currentEnin!!,
                )
                containers[index] = container to verified
            }
        }
        val decision = evaluateVenueCurrentLease(identity, candidates, nowUnixSeconds)
        val lease = decision.lease ?: return VenueServingDecision.Blocked(
            VenueServingBlock.ofSharedCode(decision.blockCode), decision.recheckAtUnixSeconds,
        )
        val selected = containers[lease.selectedEnvelopeIndex]
        val eninSeconds = candidates[lease.selectedEnvelopeIndex]?.eninSeconds
        if (selected == null || eninSeconds == null) {
            return VenueServingDecision.Blocked(VenueServingBlock.ENVELOPE_REJECTED)
        }
        return VenueServingDecision.Permitted(
            VenueServePermit(
                eventIdHex = bundle.eventId.toByteArray().toHex(),
                displayName = selected.second.eventDisplayName,
                registrarHex = definition.registrarHex,
                bundleDigestHex = bundle.bundleDigest.toByteArray().toHex(),
                relayHopCount = selected.second.relayHopCount,
                scheduleEndsAtUnixSeconds = pack.scheduleEndsAtUnixSeconds,
                container = selected.first,
                startAtUnixSeconds = lease.currentEnin * eninSeconds,
                stopAtUnixSeconds = lease.stopAtUnixSeconds,
            ),
        )
    }

    private sealed interface IdentityCheck {
        class Verified(val identity: VenueBundleIdentity) : IdentityCheck
        class Failed(val failure: VenueImportFailure) : IdentityCheck
    }

    private suspend fun verifyIdentity(bundleBytes: ByteArray, handoffBytes: ByteArray): IdentityCheck {
        val bundle = decodeVenueBundle(bundleBytes)
            ?: return IdentityCheck.Failed(VenueImportFailure.MALFORMED_OR_OUT_OF_BOUNDS)
        val handoff = decodeVenueHandoff(handoffBytes)
            ?: return IdentityCheck.Failed(VenueImportFailure.MALFORMED_OR_OUT_OF_BOUNDS)
        val registry = resolve(bundle.eventId.toByteArray().toHex())
            ?: return IdentityCheck.Failed(VenueImportFailure.REGISTRY_UNAVAILABLE)
        val check = verifyVenueBundleIdentity(bundle, handoff, registry)
        return check.identity?.let(IdentityCheck::Verified)
            ?: IdentityCheck.Failed(VenueImportFailure.ofSharedCode(check.failureCode))
    }

    /** Null if the definition cannot be projected into Barnard's B005 agreement input. */
    private fun barnardDefinition(definition: EventDefinition): BarnardEventDefinitionV1? {
        val eventCodeHash = definition.eventCodeHashHex?.hexBytes(8) ?: return null
        return BarnardEventDefinitionV1(
            eventId = definition.eventId.toByteArray(),
            keySetDigest = definition.keySetDigest.toByteArray(),
            joinMode = if (definition.joinMode == EventJoinMode.OPEN) 0 else 1,
            eventCodeHash = eventCodeHash,
            validFromUnixSeconds = definition.validFrom.value,
            validUntilUnixSeconds = definition.validUntil.value,
        )
    }

    private suspend fun resolve(eventIdHex: String): RegistryResolution? {
        val client = registryClient ?: return null
        return suspendCancellableCoroutine { continuation ->
            val request = client.resolve(eventIdHex, safeRegistryReadPin()) {
                if (continuation.isActive) continuation.resume(it)
            }
            continuation.invokeOnCancellation { request.cancel() }
        }
    }
}

/**
 * What a failed identity check means for a pack that was imported before. Its bytes have not
 * changed, so either the registry gave no answer, or its answer about the event is a new one.
 * iOS maps them the same way.
 */
private fun VenueImportFailure.asServingBlock(): VenueServingBlock = when (this) {
    VenueImportFailure.MALFORMED_OR_OUT_OF_BOUNDS,
    VenueImportFailure.REGISTRY_UNAVAILABLE,
    VenueImportFailure.REGISTRY_SOURCE_MISMATCH,
    -> VenueServingBlock.REGISTRY_UNAVAILABLE
    VenueImportFailure.HANDOFF_MISMATCH,
    VenueImportFailure.UNSUPPORTED_DEPLOYMENT,
    VenueImportFailure.ANCHORED_RECORD_MISSING,
    VenueImportFailure.DEFINITION_REJECTED,
    VenueImportFailure.GATED_EVENT_UNSUPPORTED,
    -> VenueServingBlock.STALE_DEFINITION
}

private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

private fun String.hexBytes(expectedBytes: Int): ByteArray? {
    val value = removePrefix("0x")
    if (value.length != expectedBytes * 2) return null
    return runCatching {
        ByteArray(expectedBytes) { index -> value.substring(index * 2, index * 2 + 2).toInt(16).toByte() }
    }.getOrNull()
}
