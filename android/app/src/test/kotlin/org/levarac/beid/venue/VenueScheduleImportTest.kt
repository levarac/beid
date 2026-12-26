package org.levarac.beid.venue

import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.util.Base64
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlinx.coroutines.test.runCurrent
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import org.levarac.parallax.venue.decodeVenueHandoffLinkBytes
import org.levarac.parallax.registry.createSepoliaRegistryClientWithRpcEndpoints
import org.levarac.parallax.venue.decodeVenueHandoff

/** Uses the exact signed gap/full-schedule artifacts and registry recordings used on iOS. */
class VenueScheduleImportTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun gapBundleIsRejectedAtImportEvenWhileItsCurrentLeaseVerifies() = runTest {
        withImporter(full = false) { importer, link ->
            assertEquals(VenueImportResult.Rejected(VenueImportFailure.DEFINITION_REJECTED), importer.importLink(link))
        }
    }

    @Test fun validScheduleImportsAndStillNeedsCurrentEligibility() = runTest {
        withImporter(full = true) { importer, link ->
            val pack = assertIs<VenueImportResult.Imported>(importer.importLink(link)).pack
            val permit = assertIs<VenueServingDecision.Permitted>(importer.evaluate(pack, 1_790_294_401)).permit
            assertEquals("996ab4d7cd0785199b715e6ff004f41ef740ead3b3363602ce1cb14b812d1f94", permit.eventIdHex)
            assertEquals(1_790_294_400L, permit.startAtUnixSeconds)
            assertEquals(1_790_294_700L, permit.stopAtUnixSeconds)
            assertEquals("0xdf6986bbadd189309d52d437851c10e47ca02e20", permit.registrarHex)
            assertEquals("060042290e515f7bfdad6d9d82b45ded2fb18e26d8aa8c6d0afddce9be2bb59c", permit.bundleDigestHex)
            assertEquals(0, permit.relayHopCount)
            assertEquals(1_790_466_900L, permit.scheduleEndsAtUnixSeconds)
            // A later lease has its own start, so the start is not just that of the event.
            val later = assertIs<VenueServingDecision.Permitted>(importer.evaluate(pack, 1_790_294_700)).permit
            assertEquals(1_790_294_700L, later.startAtUnixSeconds)
            assertEquals(1_790_295_000L, later.stopAtUnixSeconds)
        }
    }

    @Test fun validImportScheduleDoesNotOverrideNotStartedServingGate() = runTest {
        withImporter(full = true) { importer, link ->
            val pack = assertIs<VenueImportResult.Imported>(importer.importLink(link)).pack
            assertEquals(
                VenueServingDecision.Blocked(VenueServingBlock.NOT_STARTED, recheckAtUnixSeconds = 1_790_294_400),
                importer.evaluate(pack, 1_790_294_399),
            )
        }
    }

    @Test fun evaluationAsksTheRegistryAgainInsteadOfTrustingTheImport() = runTest {
        withImporter(full = true) { importer, link ->
            val pack = assertIs<VenueImportResult.Imported>(importer.importLink(link)).pack
            val offline = SharedVenuePackImporter(null)
            assertEquals(
                VenueServingDecision.Blocked(VenueServingBlock.REGISTRY_UNAVAILABLE),
                offline.evaluate(pack, 1_790_294_401),
            )
        }
    }

    @Test fun modifiedDigestRemainsReadableButIsRejectedAsLinkPackMismatch() = runTest {
        withImporter(full = true) { importer, link ->
            val bytes = requireNotNull(decodeVenueHandoffLinkBytes(link))
            val digest = requireNotNull(decodeVenueHandoff(bytes)).bundleDigest.toByteArray()
            val index = bytes.indices.first { start ->
                start + digest.size <= bytes.size && bytes.copyOfRange(start, start + digest.size).contentEquals(digest)
            }
            bytes[index] = (bytes[index].toInt() xor 1).toByte()
            val changed = "https://venue.example/#" + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
            kotlin.test.assertNotNull(decodeVenueHandoffLinkBytes(changed))
            assertEquals(VenueImportResult.Rejected(VenueImportFailure.HANDOFF_MISMATCH), importer.importLink(changed))
            // The same answer for a pack that was imported before means that something about the event changed.
            val pack = VenueImportedPack(requireNotNull(importer.fetchBundle("https://venue.example/pack.cbor")), bytes, 0)
            assertEquals(
                VenueServingDecision.Blocked(VenueServingBlock.STALE_DEFINITION),
                importer.evaluate(pack, 1_790_294_401),
            )
        }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test fun productionImportThroughControllerChecksScheduleWithoutStartingRadio() = runTest {
        withImporter(full = true) { importer, link ->
            val radio = VenueTestRadio()
            val file = File(folder.root, "venue-public-artifact.json")
            val controller = venueTestController(importer, radio, backgroundScope, file) { 1_790_294_401_000 }
            controller.useLink(link)
            runCurrent()
            // Registry callbacks use a native dispatcher; await the terminal state.
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                kotlinx.coroutines.withTimeout(10_000) {
                    while (controller.state.value.isChecking) kotlinx.coroutines.delay(10)
                }
            }
            assertEquals(0, radio.starts)
            assertIs<VenueServingStatus.Ready>(controller.state.value.status)
        }
    }

    private suspend fun SharedVenuePackImporter.importLink(link: String): VenueImportResult {
        val reading = assertIs<VenueLinkReading.Readable>(readLink(link))
        return importBundle(requireNotNull(fetchBundle(reading.bundleUrl)), reading.handoffBytes)
    }

    private suspend fun withImporter(full: Boolean, check: suspend (SharedVenuePackImporter, String) -> Unit) {
        val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val worker = Thread {
            while (!server.isClosed) {
                val socket = try { server.accept() } catch (_: SocketException) { break }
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
                    val bytes = "{\"jsonrpc\":\"2.0\",\"id\":${if (blockRead) 1 else 2},\"result\":$result}".encodeToByteArray()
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
            val bundle = fixture(if (full) "full-schedule.venue-bundle.hex" else "valid.venue-bundle.cbor")
            val handoff = fixture(if (full) "full-schedule.venue-handoff.hex" else "valid.venue-handoff.cbor")
            val url = "https://venue.example/pack.cbor".encodeToByteArray()
            // Add the acquisition address to the existing canonical handoff, without changing its expected digest.
            val linked = if (requireNotNull(decodeVenueHandoff(handoff)).bundleUrl == null) {
                byteArrayOf(0xa7.toByte()) + handoff.drop(1) + byteArrayOf(7, 0x78, url.size.toByte()) + url
            } else handoff
            val link = "https://venue.example/#" + Base64.getUrlEncoder().withoutPadding().encodeToString(linked)
            check(SharedVenuePackImporter(client, VenueBundleAcquirer { bundle }), link)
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
