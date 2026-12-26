package org.levarac.beid.venue

import java.io.File
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers

internal const val VENUE_LINK = "https://venue.example/#test"
internal const val VENUE_BUNDLE_URL = "https://packs.example/event.cbor"
internal val venueBundle = byteArrayOf(0, 1, -128)
internal val venueHandoff = byteArrayOf(4, 5, 6)

/** One lease of 300 seconds within an event of two days. */
internal fun venueTestPermit() = VenueServePermit(
    eventIdHex = "03".repeat(32),
    displayName = "Example Event",
    registrarHex = "0x" + "1a".repeat(20),
    bundleDigestHex = "0c".repeat(32),
    relayHopCount = 0,
    scheduleEndsAtUnixSeconds = 1_790_467_200,
    container = byteArrayOf(3),
    startAtUnixSeconds = 1_790_294_400,
    stopAtUnixSeconds = 1_790_294_700,
)

/** Records every step it is asked for, in [log], together with what the radio is asked for. */
internal class FakeVenueImporter(val log: MutableList<String> = mutableListOf()) : VenuePackImporter {
    var reading: VenueLinkReading = VenueLinkReading.Readable(VENUE_BUNDLE_URL, venueHandoff)
    var fetch: suspend () -> ByteArray? = { venueBundle }
    var importing: suspend (VenueImportedPack) -> VenueImportResult = { VenueImportResult.Imported(it) }
    var decide: suspend (nowUnixSeconds: Long) -> VenueServingDecision = {
        VenueServingDecision.Permitted(venueTestPermit())
    }
    val importedPacks = mutableListOf<VenueImportedPack>()

    override fun readLink(link: String): VenueLinkReading = reading

    override suspend fun fetchBundle(bundleUrl: String): ByteArray? {
        log += "fetch $bundleUrl"
        return fetch()
    }

    override suspend fun importBundle(bundleBytes: ByteArray, handoffBytes: ByteArray): VenueImportResult {
        log += "import"
        val pack = VenueImportedPack(bundleBytes, handoffBytes, 1_790_467_200)
        importedPacks += pack
        return importing(pack)
    }

    override suspend fun evaluate(pack: VenueImportedPack, nowUnixSeconds: Long): VenueServingDecision {
        log += "evaluate"
        return decide(nowUnixSeconds)
    }
}

internal class VenueTestRadio(private val log: MutableList<String> = mutableListOf()) : VenueRadio {
    override var onUpdate: ((VenueRadioUpdate) -> Unit)? = null
    var stops = 0
    var permission: ((Boolean) -> Unit)? = null
    var deferPermission = false
    var startResult = true
    val containers = mutableListOf<ByteArray>()
    val starts get() = containers.size
    override fun requestPermission(completion: (Boolean) -> Unit) {
        if (deferPermission) permission = completion else completion(true)
    }
    override fun start(container: ByteArray): Boolean {
        log += "radio start"
        containers += container
        return startResult
    }
    override fun stop() {
        log += "radio stop"
        stops++
    }
    override fun forwardPermissionResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) = false
    override fun dispose() = Unit
}

/**
 * Inside [venueTestPermit], and the file work happens at once. A test replaces what it is about.
 *
 * In `runTest`, pass `backgroundScope`. `runTest` waits for the children of its own scope even
 * after a failed check, and work that a test holds back would then never end.
 */
internal fun venueTestController(
    importer: VenuePackImporter,
    radio: VenueRadio,
    scope: CoroutineScope,
    file: File,
    fileWork: CoroutineDispatcher = Dispatchers.Unconfined,
    nowMillis: () -> Long = { 1_790_294_500_000 },
) = VenueController(importer, radio, scope, { VenuePublicArtifactStore(file) }, fileWork, nowMillis)

internal fun savedVenueRecord(source: String = "saved.example") =
    VenuePublicArtifactRecord(byteArrayOf(7), byteArrayOf(8), source, 1_790_000_000_000)

/** File work that waits until the test lets it happen. It ignores cancellation, like a file that is being written. */
internal class HeldFileWork : CoroutineDispatcher() {
    private val waiting = ArrayDeque<Runnable>()
    override fun dispatch(context: CoroutineContext, block: Runnable) { waiting += block }
    fun release() { while (waiting.isNotEmpty()) waiting.removeFirst().run() }
}
