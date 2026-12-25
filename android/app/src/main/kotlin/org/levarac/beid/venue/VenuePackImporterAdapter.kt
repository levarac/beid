package org.levarac.beid.venue

import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.levarac.barnard.BarnardB005EnvelopeV2
import org.levarac.barnard.BarnardEventDefinitionV1
import org.levarac.barnard.BarnardRegistryAgreement
import org.levarac.parallax.registry.EventJoinMode
import org.levarac.parallax.registry.RegistryClient
import org.levarac.parallax.registry.RegistryResolution
import org.levarac.parallax.registry.safeRegistryReadPin
import org.levarac.parallax.venue.MAX_VENUE_BUNDLE_BYTES
import org.levarac.parallax.venue.VenueHandoff
import org.levarac.parallax.venue.VenueVerifiedScheduling
import org.levarac.parallax.venue.classifyVenueDefinition
import org.levarac.parallax.venue.decodeVenueBundle
import org.levarac.parallax.venue.decodeVenueHandoffLink
import org.levarac.parallax.venue.decodeVenueHandoffLinkBytes
import org.levarac.parallax.venue.evaluateVenueCurrentLease
import org.levarac.parallax.venue.venueBundlePreflightFailureCode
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
    private val nowSeconds: () -> Long = { System.currentTimeMillis() / 1_000L },
) : VenuePackImporter {
    override suspend fun import(link: String): VenueImportOutcome = import(link) {}

    override suspend fun import(link: String, onProgress: (VenueImportProgress) -> Unit): VenueImportOutcome {
        val handoffBytes = decodeVenueHandoffLinkBytes(link) ?: return VenueImportOutcome.LinkUnreadable
        val handoff = decodeVenueHandoffLink(link) ?: return VenueImportOutcome.LinkUnreadable
        val eventIdHex = handoff.eventId.toByteArray().toHex()
        onProgress(VenueImportProgress(eventIdHex, VenueImportStage.GETTING))
        val bundleUrl = handoff.bundleUrl ?: return VenueImportOutcome.BundleAddressMissing
        val uri = runCatching { URI(bundleUrl) }.getOrNull()
        if (uri?.isAbsolute != true || uri.scheme.lowercase() != "https") {
            return VenueImportOutcome.BundleAddressUnsupported
        }
        val bundleBytes = acquirer.acquire(bundleUrl) ?: return VenueImportOutcome.FetchFailed
        onProgress(VenueImportProgress(eventIdHex, VenueImportStage.CHECKING))
        return check(bundleBytes, handoff)
    }

    override suspend fun recheck(link: String, pack: VenuePack): VenueImportOutcome {
        val handoff = decodeVenueHandoffLink(link) ?: return VenueImportOutcome.LinkUnreadable
        return check(pack.bundle, handoff)
    }

    /** Asks the registry each time, because an event can be replaced after its pack was downloaded. */
    private suspend fun check(bundleBytes: ByteArray, handoff: VenueHandoff): VenueImportOutcome {
        val bundle = decodeVenueBundle(bundleBytes) ?: return VenueImportOutcome.VerificationFailed
        venueBundlePreflightFailureCode(bundle, handoff)?.let { return identityFailure(it) }
        val registry = resolve(bundle.eventId.toByteArray().toHex())
            ?: return VenueImportOutcome.VerificationFailed
        val identityCheck = verifyVenueBundleIdentity(bundle, handoff, registry)
        val identity = identityCheck.identity ?: return identityFailure(identityCheck.failureCode)

        // Gated/no-declaration packs cannot be projected into Barnard's B005 agreement input.
        if (classifyVenueDefinition(identity.definition).name != "OPEN_WITH_EVENT_CODE_HASH") {
            return VenueImportOutcome.VerificationFailed
        }
        val definition = identity.definition
        val eventCodeHash = definition.eventCodeHashHex?.hexBytes(8)
            ?: return VenueImportOutcome.VerificationFailed
        val barnardDefinition = BarnardEventDefinitionV1(
            eventId = definition.eventId.toByteArray(),
            keySetDigest = definition.keySetDigest.toByteArray(),
            joinMode = if (definition.joinMode == EventJoinMode.OPEN) 0 else 1,
            eventCodeHash = eventCodeHash,
            validFromUnixSeconds = definition.validFrom.value,
            validUntilUnixSeconds = definition.validUntil.value,
        )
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
        ).schedule ?: return VenueImportOutcome.VerificationFailed

        // Separate serve-time gate: a valid import alone neither permits nor starts radio.
        val now = nowSeconds()
        val candidates = ArrayList<VenueVerifiedScheduling?>(bundle.envelopeCount)
        val servable = HashMap<Int, Servable>()
        repeat(bundle.envelopeCount) { index ->
            val signed = bundle.envelopeAt(index)
            val container = signed?.let { BarnardB005EnvelopeV2.encodeContainer(0, it) }
            val hint = container?.let(BarnardB005EnvelopeV2::schedulingFields)
            val currentEnin = hint?.eninSeconds?.takeIf { it > 0 }?.let { venueFloorDiv(now, it.toLong()) }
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
                servable[index] = Servable(container, verified.eventDisplayName, verified.eninSeconds)
            }
        }
        val decision = evaluateVenueCurrentLease(identity, candidates, now, schedule)
        val lease = decision.lease ?: return VenueImportOutcome.NotReady(decision.blockCode ?: "unknown", decision.recheckAtUnixSeconds)
        val selected = servable[lease.selectedEnvelopeIndex]
            ?: return VenueImportOutcome.VerificationFailed
        return VenueImportOutcome.Ready(
            VenuePack(
                eventIdHex = bundle.eventId.toByteArray().toHex(),
                displayName = selected.displayName,
                validFromUnixSeconds = definition.validFrom.value,
                validUntilUnixSeconds = definition.validUntil.value,
                container = selected.container,
                startAtUnixSeconds = lease.currentEnin * selected.eninSeconds,
                stopAtUnixSeconds = lease.stopAtUnixSeconds,
                bundle = bundleBytes,
            ),
        )
    }

    private class Servable(val container: ByteArray, val displayName: String, val eninSeconds: Int)

    private fun identityFailure(code: String?): VenueImportOutcome =
        if (code == "handoff_mismatch") VenueImportOutcome.LinkPackMismatch else VenueImportOutcome.VerificationFailed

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

private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

private fun String.hexBytes(expectedBytes: Int): ByteArray? {
    val value = removePrefix("0x")
    if (value.length != expectedBytes * 2) return null
    return runCatching {
        ByteArray(expectedBytes) { index -> value.substring(index * 2, index * 2 + 2).toInt(16).toByte() }
    }.getOrNull()
}
