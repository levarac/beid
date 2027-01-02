package org.levarac.beid.venue

import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import org.levarac.parallax.venue.decodeVenueBundle
import org.levarac.parallax.venue.decodeVenueHandoffLinkBytes
import org.levarac.parallax.registry.createSepoliaRegistryClientWithRpcEndpoints
import org.levarac.parallax.venue.decodeVenueHandoff

/** Uses the exact signed gap/full-schedule artifacts and registry recordings used on iOS. */
class VenueScheduleImportTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun stopDuringScheduleVerificationDiscardsThePendingPack() = runTest {
        withImporter(full = true, now = 1_790_294_401) { importer, link ->
            val caller = Thread.currentThread()
            val checking = CompletableDeferred<Thread>()
            val resume = CountDownLatch(1)
            val radio = VenueTestRadio()
            val expiry = VenueTestExpiry(now = 1_790_294_401)
            val controller = coroutineScope {
                val session = VenueController(importer, radio, this, expiry.clock, expiry)
                session.useLink(link)
                settle(session)
                session.start()
                settle(session)
                assertTrue(session.state.value.isBroadcasting)
                nowSeconds = {
                    checking.complete(Thread.currentThread())
                    if (Thread.currentThread() !== caller) check(resume.await(10, TimeUnit.SECONDS))
                    1_790_294_401L
                }
                try {
                    session.useLink(link)
                    assertTrue(checking.await() !== caller)
                    session.stop()
                    assertFalse(session.state.value.isBroadcasting)
                    assertEquals(1, radio.stops)
                } finally {
                    resume.countDown()
                }
                session
            }
            assertNull(controller.state.value.pendingPack)
            assertEquals(VenueNotice.STOPPED, controller.state.value.message)
        }
    }

    @Test fun leaseEndingDuringVerificationIsCheckedAgainBeforeItIsReturned() = runTest {
        withImporter(full = true, now = 1_790_466_899) { importer, link ->
            val reads = AtomicInteger()
            nowSeconds = { if (reads.incrementAndGet() == 1) 1_790_466_899L else 1_790_467_201L }
            assertEquals(VenueImportOutcome.NotReady("expired"), importer.import(link))
        }
    }

    @Test fun anImplausibleClockDoesNotScheduleTheEventStart() = runTest {
        withImporter(full = true, now = 1_756_943_999) { importer, link ->
            assertEquals(VenueImportOutcome.NotReady("clockUnavailable"), importer.import(link))
            nowSeconds = { 1_756_944_000L }
            assertEquals(VenueImportOutcome.NotReady("notStarted", 1_790_294_400), importer.import(link))
        }
    }

    @Test fun gapBundleIsRejectedAtImportEvenWhileItsCurrentLeaseVerifies() = runTest {
        withImporter(full = false, now = 1_800_000_000) { importer, link ->
            assertEquals(VenueImportOutcome.VerificationFailed(VenueImportFailure.DEFINITION_REJECTED), importer.import(link))
        }
    }

    @Test fun validScheduleImportsAndStillNeedsCurrentEligibility() = runTest {
        withImporter(full = true, now = 1_790_294_401) { importer, link ->
            val pack = assertIs<VenueImportOutcome.Ready>(importer.import(link)).pack
            assertEquals("996ab4d7cd0785199b715e6ff004f41ef740ead3b3363602ce1cb14b812d1f94", pack.eventIdHex)
            assertEquals(1_790_294_400L, pack.startAtUnixSeconds)
            assertEquals(1_790_294_700L, pack.stopAtUnixSeconds)
            assertEquals(
                VenuePackDetails(
                    registrarHex = "0xdf6986bbadd189309d52d437851c10e47ca02e20",
                    bundleDigestHex = "060042290e515f7bfdad6d9d82b45ded2fb18e26d8aa8c6d0afddce9be2bb59c",
                    relayHopCount = 0,
                    scheduleEndsAtUnixSeconds = 1_790_466_900,
                ),
                pack.details,
            )
        }
    }

    @Test fun validImportScheduleDoesNotOverrideNotStartedServingGate() = runTest {
        withImporter(full = true, now = 1_790_294_399) { importer, link ->
            assertEquals(VenueImportOutcome.NotReady("notStarted", 1_790_294_400), importer.import(link))
        }
    }

    @Test fun modifiedDigestRemainsReadableButIsRejectedAsLinkPackMismatch() = runTest {
        withImporter(full = true, now = 1_790_294_401) { importer, link ->
            val changed = linkWithAlteredDigest(link)
            kotlin.test.assertNotNull(decodeVenueHandoffLinkBytes(changed))
            assertEquals(VenueImportOutcome.LinkPackMismatch, importer.import(changed))
        }
    }

    @Test fun linkPackMismatchIsReportedWithoutARegistryClient() = runTest {
        withImporter(full = true, now = 1_790_294_401) { _, link ->
            val importer = SharedVenuePackImporter(null, VenueBundleAcquirer { fixture("full-schedule.venue-bundle.hex") })
            assertEquals(VenueImportOutcome.LinkPackMismatch, importer.import(linkWithAlteredDigest(link)))
            assertEquals(VenueImportOutcome.VerificationFailed(VenueImportFailure.REGISTRY_UNAVAILABLE), importer.import(link))
        }
    }

    @Test fun linkPackMismatchDuringARegistryOutageSendsNoRequest() = runTest {
        withImporter(full = true, now = 1_790_294_401, outage = true) { importer, link ->
            assertEquals(VenueImportOutcome.LinkPackMismatch, importer.import(linkWithAlteredDigest(link)))
            assertEquals(0, registryRequests.get())

            // The agreeing pair does ask the registry, so the zero above is not a dead counter.
            assertEquals(VenueImportOutcome.VerificationFailed(VenueImportFailure.REGISTRY_UNAVAILABLE), importer.import(link))
            assertTrue(registryRequests.get() > 0)
        }
    }

    @Test fun packForAnotherDeploymentIsRejectedWithoutARegistryRequest() = runTest {
        val bundle = onAnotherChain(fixture("full-schedule.venue-bundle.hex"))
        val digest = requireNotNull(decodeVenueBundle(bundle)).bundleDigest.toByteArray()
        withImporter(full = true, now = 1_790_294_401, bundle = bundle) { importer, link ->
            val handoff = onAnotherChain(requireNotNull(decodeVenueHandoffLinkBytes(link)))
            val original = requireNotNull(decodeVenueHandoff(handoff)).bundleDigest.toByteArray()
            val agreeing = linkFor(handoff.replacingFirst(original, digest))
            assertEquals(VenueImportOutcome.VerificationFailed(VenueImportFailure.UNSUPPORTED_DEPLOYMENT), importer.import(agreeing))
            assertEquals(0, registryRequests.get())
        }
    }

    @Test fun productionImportThroughControllerChecksScheduleWithoutStartingRadio() = runTest {
        withImporter(full = true, now = 1_790_294_401) { importer, link ->
            val radio = VenueTestRadio()
            val controller = VenueController(importer, radio, this)
            controller.useLink(link)
            settle(controller)
            assertEquals(0, radio.starts)
            kotlin.test.assertNotNull(controller.state.value.pack)
        }
    }

    @Test fun savedPackThatFailsNamesTheReason() = runTest {
        val good = fixture("full-schedule.venue-bundle.hex")
        withImporter(full = true, now = 1_790_294_401, outage = true) { importer, link ->
            assertEquals(
                VenueImportOutcome.VerificationFailed(VenueImportFailure.REGISTRY_UNAVAILABLE), importer.importSaved(link, good) {},
            )
            assertEquals(
                VenueImportOutcome.VerificationFailed(VenueImportFailure.MALFORMED_OR_OUT_OF_BOUNDS),
                importer.importSaved(link, byteArrayOf(1)) {},
            )
        }
        // The registry knows the event, but not with this definition.
        withImporter(full = false, now = 1_790_294_401) { importer, _ ->
            assertEquals(
                VenueImportOutcome.VerificationFailed(VenueImportFailure.ANCHORED_RECORD_MISSING),
                importer.importSaved(linkFor(fixture("full-schedule.venue-handoff.hex")), good) {},
            )
        }
    }

    @Test fun savedPackIsCheckedAndStartedWithTheRegistryAndWithoutADownload() = runTest {
        withSavedPack { controller, radio ->
            packServerIsDown = true
            controller.checkSavedPack()
            settle(controller)
            assertEquals(VenueNotice.CHECKED, controller.state.value.message)
            assertEquals(
                "996ab4d7cd0785199b715e6ff004f41ef740ead3b3363602ce1cb14b812d1f94", controller.state.value.linkEventIdHex,
            )
            val requests = registryRequests.get()
            assertTrue(requests > 0)

            controller.start()
            settle(controller)

            assertTrue(controller.state.value.isBroadcasting)
            assertEquals(1, radio.starts)
            assertTrue(registryRequests.get() > requests)
            assertEquals(0, packDownloads.get())
        }
    }

    @Test fun savedPackIsNotTrustedWhenTheRegistryDoesNotAnswer() = runTest {
        withSavedPack { controller, radio ->
            registryIsDown = true
            controller.checkSavedPack()
            settle(controller)
            assertEquals(VenueNotice.VERIFICATION_FAILED, controller.state.value.message)

            controller.start()
            settle(controller)
            assertEquals(0, radio.starts)
        }
    }

    @Test fun savedBytesThatChangedNoLongerMatchTheirLink() = runTest {
        withSavedPack(change = ::onAnotherChain) { controller, _ ->
            controller.checkSavedPack()
            settle(controller)
            assertEquals(VenueNotice.LINK_PACK_MISMATCH, controller.state.value.message)
            assertNull(controller.state.value.pack)
        }
    }

    /** Runs [check] on a device that saved the full schedule earlier, after [change]. */
    private suspend fun TestScope.withSavedPack(
        change: (ByteArray) -> ByteArray = { it },
        check: suspend (VenueController, VenueTestRadio) -> Unit,
    ) {
        val expiry = VenueTestExpiry(1_790_294_401)
        withImporter(full = true, now = 1_790_294_401) { importer, link ->
            val bundle = change(fixture("full-schedule.venue-bundle.hex"))
            val store = VenuePublicArtifactStore(File(folder.root, "saved.json"))
            store.store(VenuePublicArtifactRecord(bundle, link, "venue.example", 1_790_000_000_000))
            val radio = VenueTestRadio()
            val controller = VenueController(
                importer, radio, this, expiry.clock, expiry, openStore = { store }, fileWork = Dispatchers.Unconfined,
            )
            check(controller, radio)
            controller.dispose()
        }
    }

    @Test fun outageOfThePacksServerDoesNotEndTheBroadcastAtItsStopTime() = runTest {
        whileBroadcasting { controller, radio, expiry ->
            packServerIsDown = true
            for (stopAt in listOf(1_790_294_700L, 1_790_295_000L)) {
                val (starts, stops) = radio.starts to radio.stops
                assertEquals(stopAt, expiry.armedFor)

                expiry.advanceTo(stopAt)
                assertEquals(stops + 1, radio.stops)
                assertFalse(controller.state.value.isBroadcasting)
                settle(controller)

                assertTrue(controller.state.value.isBroadcasting)
                assertEquals(starts + 1, radio.starts)
                assertEquals(stopAt, controller.state.value.pack?.startAtUnixSeconds)
            }
            assertEquals(1_790_295_300L, expiry.armedFor)
            assertEquals(2, packDownloads.get(), "one for the link and one for the start")
        }
    }

    @Test fun outageOfTheRegistryStopsTheBroadcastUntilACheckOfTheSamePackPasses() = runTest {
        whileBroadcasting { controller, radio, expiry ->
            packServerIsDown = true
            registryIsDown = true
            expiry.advanceTo(1_790_294_700)
            settle(controller)
            assertFalse(controller.state.value.isBroadcasting)
            assertTrue(controller.state.value.isInterrupted)
            assertEquals(1_790_294_730L, expiry.armedFor)

            registryIsDown = false
            val requests = registryRequests.get()
            expiry.advanceTo(1_790_294_730)
            settle(controller)

            assertTrue(registryRequests.get() > requests)
            assertTrue(controller.state.value.isBroadcasting)
            assertEquals(1_790_295_000L, expiry.armedFor)
            assertEquals(2, radio.starts)
            assertEquals(2, packDownloads.get())
        }
    }

    @Test fun broadcastStaysOffWhenNoPartOfThePackCoversTheStopTime() = runTest {
        whileBroadcasting { controller, radio, expiry ->
            // The first second after the last signed period.
            expiry.advanceTo(1_790_466_900)
            settle(controller)

            assertEquals(1, radio.stops)
            assertEquals(1, radio.starts)
            assertFalse(controller.state.value.isBroadcasting)
            assertFalse(controller.state.value.isInterrupted)
            assertNull(expiry.armedFor)
        }
    }

    @Test fun lastCompleteEninHasNoCurrentEnvelopeUntilTheEventEnds() = runTest {
        withImporter(full = true, now = 1_790_466_899) { importer, link ->
            assertEquals(1_790_466_900L, assertIs<VenueImportOutcome.Ready>(importer.import(link)).pack.stopAtUnixSeconds)
            for (time in listOf(1_790_466_900L, 1_790_467_199L, 1_790_467_200L)) {
                nowSeconds = { time }
                assertEquals(VenueImportOutcome.NotReady("noCurrentEnvelope"), importer.import(link), "at $time")
            }
            nowSeconds = { 1_790_467_201 }
            assertEquals(VenueImportOutcome.NotReady("expired"), importer.import(link))
        }
    }

    @Test fun refreshAfterTheLastStopTimeSaysThatNoPartOfThePackIsCurrent() = runTest {
        whileBroadcasting { controller, radio, expiry ->
            expiry.advanceTo(1_790_466_900)
            settle(controller)
            assertEquals(VenueNotice.EXPIRED, controller.state.value.message)

            // The button that starts the broadcast again.
            controller.start()
            settle(controller)
            assertNoCurrentPeriod(controller, expiry)
            assertEquals(1, radio.starts)
        }
    }

    @Test fun startAfterTheLastCompleteEninBeganSaysThatNoPartOfThePackIsCurrent() = runTest {
        withController(now = 1_790_466_899) { controller, radio, expiry, link ->
            controller.useLink(link)
            settle(controller)
            assertEquals(VenueNotice.CHECKED, controller.state.value.message)

            expiry.advanceTo(1_790_466_900)
            controller.start()
            settle(controller)
            assertNoCurrentPeriod(controller, expiry)
            assertEquals(0, radio.starts)
        }
    }

    @Test fun linkLoadedInTheLastCompleteEninSaysThatNoPartOfThePackIsCurrent() = runTest {
        withController(now = 1_790_466_900) { controller, radio, expiry, link ->
            controller.useLink(link)
            settle(controller)
            assertNoCurrentPeriod(controller, expiry)
            assertEquals(0, radio.starts)
        }
    }

    /** The reason that a pack is refused at import comes before the question whether its time is over. */
    @Test fun packWithABadSignatureKeepsItsReasonInTheLastCompleteEnin() = runTest {
        val good = fixture("full-schedule.venue-bundle.hex")
        val envelope = requireNotNull(requireNotNull(decodeVenueBundle(good)).envelopeAt(0))
        val altered = envelope.copyOf().also { it[it.size - 5] = (it[it.size - 5].toInt() xor 1).toByte() }
        val bundle = good.replacingFirst(envelope, altered)
        val digest = requireNotNull(decodeVenueBundle(bundle)).bundleDigest.toByteArray()
        withImporter(full = true, now = 1_790_466_900, bundle = bundle) { importer, link ->
            val handoff = requireNotNull(decodeVenueHandoffLinkBytes(link))
            val original = requireNotNull(decodeVenueHandoff(handoff)).bundleDigest.toByteArray()
            assertEquals(
                VenueImportOutcome.VerificationFailed(VenueImportFailure.DEFINITION_REJECTED),
                importer.import(linkFor(handoff.replacingFirst(original, digest))),
            )
        }
    }

    private fun assertNoCurrentPeriod(controller: VenueController, expiry: VenueTestExpiry) {
        assertEquals(VenueNotice.NO_CURRENT_PERIOD, controller.state.value.message)
        assertFalse(controller.state.value.isBroadcasting)
        assertFalse(controller.state.value.isInterrupted)
        assertNull(expiry.armedFor, "no further check")
    }

    @Test fun clockSetBackBeforeTheEventStopsTheBroadcastUntilTheEventStarts() = runTest {
        whileBroadcasting { controller, radio, expiry ->
            expiry.setClock(1_790_294_000)
            assertEquals(1, radio.stops)
            settle(controller)
            assertFalse(controller.state.value.isBroadcasting)
            assertEquals(1_790_294_400L, expiry.armedFor)

            expiry.advanceTo(1_790_294_400)
            settle(controller)
            assertTrue(controller.state.value.isBroadcasting)
            assertEquals(1_790_294_700L, expiry.armedFor)
        }
    }

    /** Runs [check] while the controller broadcasts the full schedule, one second after its start. */
    private suspend fun TestScope.whileBroadcasting(
        check: suspend (VenueController, VenueTestRadio, VenueTestExpiry) -> Unit,
    ) = withController(now = 1_790_294_401) { controller, radio, expiry, link ->
        controller.useLink(link)
        settle(controller)
        controller.start()
        settle(controller)
        assertTrue(controller.state.value.isBroadcasting)
        check(controller, radio, expiry)
    }

    /** Runs [check] with a controller for the link of the full schedule. Its clock and the importer's are one. */
    private suspend fun TestScope.withController(
        now: Long,
        check: suspend (VenueController, VenueTestRadio, VenueTestExpiry, String) -> Unit,
    ) {
        val expiry = VenueTestExpiry(now)
        withImporter(full = true, now = now) { importer, link ->
            nowSeconds = { expiry.now }
            val radio = VenueTestRadio()
            val controller = VenueController(importer, radio, this, expiry.clock, expiry)
            check(controller, radio, expiry, link)
            controller.dispose()
        }
    }

    /** Registry callbacks use a native dispatcher; await the terminal state. */
    private suspend fun settle(controller: VenueController) = withContext(Dispatchers.Default) {
        withTimeout(10_000) {
            while (controller.state.value.run { isImporting || isStarting }) delay(10)
        }
    }

    private val registryRequests = AtomicInteger()
    private val packDownloads = AtomicInteger()
    private var nowSeconds: () -> Long = { 0 }
    @Volatile private var registryIsDown = false
    @Volatile private var packServerIsDown = false

    private fun linkFor(handoff: ByteArray): String =
        "https://venue.example/#" + Base64.getUrlEncoder().withoutPadding().encodeToString(handoff)

    private fun linkWithAlteredDigest(link: String): String {
        val bytes = requireNotNull(decodeVenueHandoffLinkBytes(link))
        val digest = requireNotNull(decodeVenueHandoff(bytes)).bundleDigest.toByteArray()
        val altered = digest.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() }
        return linkFor(bytes.replacingFirst(digest, altered))
    }

    /** Sepolia's chain id 11155111 as CBOR, replaced with the next number. */
    private fun onAnotherChain(artifact: ByteArray): ByteArray = artifact.replacingFirst(
        byteArrayOf(0x1a, 0x00, 0xaa.toByte(), 0x36, 0xa7.toByte()),
        byteArrayOf(0x1a, 0x00, 0xaa.toByte(), 0x36, 0xa8.toByte()),
    )

    private fun ByteArray.replacingFirst(old: ByteArray, new: ByteArray): ByteArray {
        val start = (0..size - old.size).first { copyOfRange(it, it + old.size).contentEquals(old) }
        return copyOf().also { new.copyInto(it, start) }
    }

    private suspend fun withImporter(
        full: Boolean,
        now: Long,
        outage: Boolean = false,
        bundle: ByteArray = fixture(if (full) "full-schedule.venue-bundle.hex" else "valid.venue-bundle.cbor"),
        check: suspend (SharedVenuePackImporter, String) -> Unit,
    ) {
        nowSeconds = { now }
        registryIsDown = outage
        val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val worker = Thread {
            while (!server.isClosed) {
                val socket = try { server.accept() } catch (_: SocketException) { break }
                registryRequests.incrementAndGet()
                socket.use {
                    it.soTimeout = 5_000
                    val input = it.getInputStream().bufferedReader(Charsets.UTF_8)
                    input.readLine()
                    var length = 0
                    while (true) {
                        val line = input.readLine() ?: break
                        if (line.isEmpty()) break
                        if (line.startsWith("Content-Length:", ignoreCase = true)) length = line.substringAfter(':').trim().toInt()
                    }
                    val chars = CharArray(length)
                    var read = 0
                    while (read < length) {
                        val count = input.read(chars, read, length - read)
                        require(count > 0)
                        read += count
                    }
                    val blockRead = String(chars).contains("eth_getBlockByNumber")
                    val result = if (blockRead) {
                        "{\"number\":\"0x2a\",\"hash\":\"0x${"22".repeat(32)}\"}"
                    } else "\"0x${if (full) FULL_CONTEXT else GAP_CONTEXT}\""
                    val answer = if (registryIsDown) "\"error\":{\"code\":-32000,\"message\":\"unavailable\"}" else "\"result\":$result"
                    val bytes = "{\"jsonrpc\":\"2.0\",\"id\":${if (blockRead) 1 else 2},$answer}".encodeToByteArray()
                    val headers = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
                    it.getOutputStream().apply { write(headers.encodeToByteArray()); write(bytes); flush() }
                }
            }
        }.apply { isDaemon = true; start() }
        val endpoint = "http://127.0.0.1:${server.localPort}/"
        val client = requireNotNull(createSepoliaRegistryClientWithRpcEndpoints(
            "0xd4852f8526a1555a1b2c34145f0ecda412a53c51", endpoint, endpoint,
        ))
        try {
            val handoff = fixture(if (full) "full-schedule.venue-handoff.hex" else "valid.venue-handoff.cbor")
            val url = "https://venue.example/pack.cbor".encodeToByteArray()
            // Add the acquisition address to the existing canonical handoff, without changing its expected digest.
            val linked = if (requireNotNull(decodeVenueHandoff(handoff)).bundleUrl == null) {
                byteArrayOf(0xa7.toByte()) + handoff.drop(1) + byteArrayOf(7, 0x78, url.size.toByte()) + url
            } else handoff
            val acquirer = VenueBundleAcquirer {
                packDownloads.incrementAndGet()
                bundle.takeUnless { packServerIsDown }
            }
            check(SharedVenuePackImporter(client, acquirer, { nowSeconds() }), linkFor(linked))
        } finally {
            client.close()
            server.close()
            worker.join(5_000)
        }
    }

    private fun fixture(name: String): ByteArray {
        val bytes = requireNotNull(javaClass.getResourceAsStream("/$name")).use { it.readBytes() }
        return if (name.endsWith(".hex")) {
            bytes.decodeToString().trim().chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        } else bytes
    }

    private companion object {
        // Recorded registry reader ABI results; same bytes as ProductionVenueBundleVerifierTests.
        const val GAP_CONTEXT = "000000000000000000000000000000000000000000000000000000000000002000000000000000000000000000000000000000000000000000000000000000b7a3010102a40154111111111111111111111111111111111111111102542222222222222222222222222222222222222222035820cba59e50c7666ef2468a14f2e53f04decfd078933cd245a9a2d77532eb23b700041a6b49c26003a30101020103818601582000000000000000000000000000000000000000000000000000000000000000005820f1b4b54e6c911f1f02c1c9383c4914af56ffa3888ec28910f9f3204812276d7f1a6b49c6481a6b49dee31a6b49c3f0000000000000000000"
        const val FULL_CONTEXT = "000000000000000000000000000000000000000000000000000000000000002000000000000000000000000000000000000000000000000000000000000000b7a3010102a40154df6986bbadd189309d52d437851c10e47ca02e200254d34c8acff6dbc4dc192e0712aa97b1c836770512035820e8dab1e251bac55f04aa0316e67916b7fff99c15c9ee4e4f41ba44599b5bf223041a6ab4641803a301010201038186015820000000000000000000000000000000000000000000000000000000000000000058203440ccbda7e59782ff36f7760275298ee2ebb71e994f11d4127fb1259efb5c2c1a6ab5b9801a6ab85c801a6ab46800000000000000000000"
    }
}
