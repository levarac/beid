package org.levarac.beid.venue

import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.security.MessageDigest
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.levarac.barnard.BarnardB005AssembleResult
import org.levarac.barnard.BarnardB005EncodeResult
import org.levarac.barnard.BarnardB005EnvelopeFields
import org.levarac.barnard.BarnardB005EnvelopeV2
import org.levarac.beid.sensing.TestCanonicalCbor
import org.levarac.beid.sensing.TestSecp256k1
import org.levarac.parallax.registry.createSepoliaRegistryClientWithRpcEndpoints

/**
 * Packs whose event starts inside an ENIN (beid#543), signed here because no recorded pack does. They go
 * through the production importer, with Barnard's checks, the registry client and shared.
 *
 * ENIN 5,999,991 is the first complete one at 300 seconds. It begins at 1,799,997,300.
 */
class VenueFirstEninBroadcastTest {
    private var now = 0L

    @Test fun packIsNotStartedUntilItsFirstCompleteEnin() = runTest {
        withPack(validFrom = 1_799_997_060) { importer, link ->
            for (time in listOf(1_799_997_059L, 1_799_997_060L, 1_799_997_299L)) {
                now = time
                assertEquals(VenueImportOutcome.NotReady("notStarted", 1_799_997_300), importer.import(link), "at $time")
            }
            now = 1_799_997_300
            assertEquals(1_799_997_600L, assertIs<VenueImportOutcome.Ready>(importer.import(link)).pack.stopAtUnixSeconds)
        }
    }

    @Test fun packThatStartsOnABoundaryIsReadyAtItsStart() = runTest {
        withPack(validFrom = 1_799_997_000) { importer, link ->
            now = 1_799_996_999
            assertEquals(VenueImportOutcome.NotReady("notStarted", 1_799_997_000), importer.import(link))
            now = 1_799_997_000
            assertEquals(1_799_997_300L, assertIs<VenueImportOutcome.Ready>(importer.import(link)).pack.stopAtUnixSeconds)
        }
    }

    @Test fun boundaryFollowsTheEninLengthThatThePackWasSignedWith() = runTest {
        withPack(validFrom = 1_799_997_060, eninSeconds = 600) { importer, link ->
            now = 1_799_997_300
            assertEquals(VenueImportOutcome.NotReady("notStarted", 1_799_997_600), importer.import(link))
            now = 1_799_997_600
            assertEquals(1_799_998_200L, assertIs<VenueImportOutcome.Ready>(importer.import(link)).pack.stopAtUnixSeconds)
        }
    }

    @Test fun clockSetBackBeforeTheStartResumesTheBroadcastAtTheFirstCompleteEnin() = runTest {
        whileBroadcasting { controller, radio, expiry ->
            expiry.setClock(1_799_997_050)
            settle(controller)
            assertFalse(controller.state.value.isBroadcasting)
            assertEquals(1_799_997_300L, expiry.armedFor)

            expiry.advanceTo(1_799_997_060)
            settle(controller)
            assertTrue(controller.state.value.isInterrupted)
            assertEquals(1, radio.starts)

            expiry.advanceTo(1_799_997_300)
            settle(controller)
            assertTrue(controller.state.value.isBroadcasting)
            assertEquals(2, radio.starts)
            assertEquals(1_799_997_600L, expiry.armedFor)
        }
    }

    @Test fun clockSetBackByAFewSecondsOverTheFirstBoundaryResumesTheBroadcast() = runTest {
        whileBroadcasting { controller, radio, expiry ->
            expiry.setClock(1_799_997_296)
            settle(controller)
            assertFalse(controller.state.value.isBroadcasting)
            assertTrue(controller.state.value.isInterrupted)
            assertEquals(1_799_997_300L, expiry.armedFor)

            expiry.advanceTo(1_799_997_300)
            settle(controller)
            assertTrue(controller.state.value.isBroadcasting)
            assertEquals(2, radio.starts)
        }
    }

    /** The event ends one ENIN after the only one that a pack can cover. */
    @Test fun shortEventResumesAtItsFirstCompleteEninAndEndsAfterIt() = runTest {
        whileBroadcasting(validUntil = 1_799_997_899) { controller, radio, expiry ->
            expiry.setClock(1_799_997_200)
            settle(controller)
            assertEquals(1_799_997_300L, expiry.armedFor)
            expiry.advanceTo(1_799_997_300)
            settle(controller)
            assertTrue(controller.state.value.isBroadcasting)
            assertEquals(1_799_997_600L, expiry.armedFor)

            expiry.advanceTo(1_799_997_600)
            settle(controller)
            assertFalse(controller.state.value.isBroadcasting)
            assertFalse(controller.state.value.isInterrupted)
            assertNull(expiry.armedFor)
            assertEquals(2, radio.starts)
        }
    }

    /** Runs [check] while the controller broadcasts, one second after the first complete ENIN began. */
    private suspend fun TestScope.whileBroadcasting(
        validUntil: Long = EVENT_END,
        check: suspend (VenueController, VenueTestRadio, VenueTestExpiry) -> Unit,
    ) {
        val expiry = VenueTestExpiry(now = 1_799_997_301)
        withPack(validFrom = 1_799_997_060, validUntil = validUntil, nowSeconds = { expiry.now }) { importer, link ->
            val radio = VenueTestRadio()
            val controller = VenueController(importer, radio, this, expiry.clock, expiry)
            controller.useLink(link)
            settle(controller)
            controller.start()
            settle(controller)
            assertTrue(controller.state.value.isBroadcasting)
            check(controller, radio, expiry)
            controller.dispose()
        }
    }

    /** Registry callbacks use a native dispatcher; await the terminal state. */
    private suspend fun settle(controller: VenueController) = withContext(Dispatchers.Default) {
        withTimeout(10_000) {
            while (controller.state.value.run { isImporting || isStarting }) delay(10)
        }
    }

    private suspend fun withPack(
        validFrom: Long,
        validUntil: Long = EVENT_END,
        eninSeconds: Int = 300,
        nowSeconds: () -> Long = { now },
        check: suspend (SharedVenuePackImporter, String) -> Unit,
    ) {
        val pack = SignedTestPack(validFrom, validUntil, eninSeconds)
        withRegistry(pack.registryContext) { endpoint ->
            val client = assertNotNull(createSepoliaRegistryClientWithRpcEndpoints(REGISTRY_READER, endpoint, endpoint))
            try {
                check(SharedVenuePackImporter(client, VenueBundleAcquirer { pack.bundle }, nowSeconds), pack.link)
            } finally {
                client.close()
            }
        }
    }

    /** Answers the two JSON-RPC reads of the registry client. */
    private suspend fun withRegistry(context: ByteArray, check: suspend (endpoint: String) -> Unit) {
        val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val worker = Thread {
            while (!server.isClosed) {
                val socket = try { server.accept() } catch (_: SocketException) { break }
                socket.use {
                    it.soTimeout = 5_000
                    val input = it.getInputStream().bufferedReader(Charsets.UTF_8)
                    val length = generateSequence(input::readLine).takeWhile(String::isNotEmpty)
                        .filter { line -> line.startsWith("Content-Length:", ignoreCase = true) }
                        .map { line -> line.substringAfter(':').trim().toInt() }.lastOrNull() ?: 0
                    val request = String(CharArray(length) { input.read().toChar() })
                    val answer = if ("eth_getBlockByNumber" in request) {
                        "\"id\":1,\"result\":{\"number\":\"0x2a\",\"hash\":\"0x${"22".repeat(32)}\"}"
                    } else {
                        "\"id\":2,\"result\":\"0x${context.toHexString()}\""
                    }
                    val body = "{\"jsonrpc\":\"2.0\",$answer}"
                    it.getOutputStream().write(
                        ("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${body.length}\r\n" +
                            "Connection: close\r\n\r\n$body").encodeToByteArray(),
                    )
                }
            }
        }.apply { isDaemon = true; start() }
        try {
            check("http://127.0.0.1:${server.localPort}/")
        } finally {
            server.close()
            worker.join(5_000)
        }
    }

    /**
     * A complete pack for one window, with the public test key (private scalar 3) of the repository's venue
     * vectors. Nothing here is a real event.
     */
    private class SignedTestPack(validFrom: Long, validUntil: Long, eninSeconds: Int) {
        private val cbor = TestCanonicalCbor
        private val registrar = ByteArray(20) { 0x11 }
        private val operator = ByteArray(20) { 0x22 }
        private val nonce = ByteArray(32) { 0x33 }
        private val authorityKey = "02f9308a019258c31049344f85f89d5229b531c845836f99b08601f113bce036f9".hexToByteArray()
        private val receiptKey = "02c6047f9441ed7d6d3045406e95c07cd85c778e4b8cef3ca7abac09b95c709ee5".hexToByteArray()
        private val keySet = assertNotNull(BarnardB005EnvelopeV2.eventKeySetBytes(listOf(authorityKey)))
        private val keySetDigest = assertNotNull(BarnardB005EnvelopeV2.keySetDigest(listOf(authorityKey)))
        private val eventId =
            assertNotNull(BarnardB005EnvelopeV2.computeEventId(registrar, operator, nonce, keySetDigest))
        private val eventCodeHash = assertNotNull(BarnardB005EnvelopeV2.openEventCodeHash(eventId))

        private val definition: ByteArray = run {
            val protected = map(
                1 to cbor.negint(-47),
                3 to cbor.text("application/vnd.levarac.event-definition+cbor"),
                4 to cbor.bstr(sha256("levarac:cose-kid:v1\u0000".encodeToByteArray() + authorityKey).copyOf(8)),
            )
            val payload = map(
                1 to cbor.uint(1), 2 to cbor.bstr(eventId), 3 to cbor.bstr(registrar), 4 to cbor.bstr(operator),
                5 to cbor.bstr(nonce), 6 to cbor.bstr(keySetDigest), 7 to cbor.uint(1), 8 to cbor.bstr(ByteArray(32)),
                9 to cbor.bstr(receiptKey),
                10 to cbor.bstr(sha256("levarac:operator-id:v1\u0000".encodeToByteArray() + receiptKey)),
                11 to cbor.text("https://operator.example/v1/observations"),
                12 to cbor.uint(validFrom), 13 to cbor.uint(validUntil), 14 to cbor.uint(0), 15 to cbor.bstr(eventCodeHash),
            )
            val signed = cbor.array(
                listOf(cbor.text("Signature1"), cbor.bstr(protected), cbor.bstr(ByteArray(0)), cbor.bstr(payload)),
            )
            val (r, s) = TestSecp256k1.sign(sha256(signed), privateScalar = 3)
            cbor.tag(18, cbor.array(listOf(cbor.bstr(protected), map(), cbor.bstr(payload), cbor.bstr(r + s))))
        }
        private val definitionDigest = sha256("levarac:event-definition-digest:v1\u0000".encodeToByteArray() + definition)

        val bundle: ByteArray = map(
            1 to cbor.uint(1), 2 to cbor.uint(SEPOLIA), 3 to cbor.bstr(EVENT_REGISTRY), 4 to cbor.bstr(DEFINITION_REGISTRY),
            5 to cbor.bstr(eventId), 6 to cbor.uint(1), 7 to cbor.bstr(definitionDigest), 8 to cbor.bstr(definition),
            9 to cbor.bstr(keySet), 10 to cbor.array(envelopes(validFrom, validUntil, eninSeconds).map(cbor::bstr)),
        )

        val link: String = "https://venue.example/#" + Base64.getUrlEncoder().withoutPadding().encodeToString(
            map(
                1 to cbor.uint(1), 2 to cbor.bstr(eventId), 3 to cbor.uint(SEPOLIA), 4 to cbor.bstr(EVENT_REGISTRY),
                5 to cbor.bstr(DEFINITION_REGISTRY),
                6 to cbor.bstr(sha256("levarac:venue-bundle-digest:v1\u0000".encodeToByteArray() + bundle)),
                7 to cbor.text("https://venue.example/pack.cbor"),
            ),
        )

        /** The registry reader's answer: ABI-encoded bytes that hold the event's registration and definition. */
        val registryContext: ByteArray = map(
            1 to cbor.uint(1),
            2 to map(
                1 to cbor.bstr(registrar), 2 to cbor.bstr(operator), 3 to cbor.bstr(keySetDigest),
                4 to cbor.uint(1_799_996_000),
            ),
            3 to map(
                1 to cbor.uint(1), 2 to cbor.uint(1),
                3 to cbor.array(
                    listOf(
                        cbor.array(
                            listOf(
                                cbor.uint(1), cbor.bstr(ByteArray(32)), cbor.bstr(definitionDigest), cbor.uint(validFrom),
                                cbor.uint(validUntil), cbor.uint(1_799_996_400),
                            ),
                        ),
                    ),
                ),
            ),
        ).let { abiWord(32) + abiWord(it.size) + it + ByteArray((32 - it.size % 32) % 32) }

        /** Barnard's window rule: the first complete ENIN to the last one, in steps of at most 12. */
        private fun envelopes(validFrom: Long, validUntil: Long, eninSeconds: Int): List<ByteArray> {
            val first = (validFrom + eninSeconds - 1) / eninSeconds
            val last = (validUntil + 1) / eninSeconds - 1
            return (first until last step 12).map { from ->
                val fields = BarnardB005EnvelopeFields(
                    registrar = registrar, anchorOperator = operator, nonce = nonce, authorityKeys = listOf(authorityKey),
                    joinMode = 0, eninSeconds = eninSeconds, validFromEnin = from, validThroughEnin = last,
                    relayExpiresAtEnin = minOf(from + 12, last), eventCodeHash = eventCodeHash,
                    eventDisplayName = "Example Event",
                )
                val unsigned = assertIs<BarnardB005EncodeResult.Encoded>(
                    BarnardB005EnvelopeV2.encodeUnsignedEnvelope(fields),
                ).envelope
                val (r, s) = TestSecp256k1.sign(unsigned.signatureDigest, privateScalar = 3)
                // The test signer does not say which of the two keys its signature recovers to.
                (0..1).firstNotNullOf { recovery ->
                    val signature = r + s + recovery.toByte()
                    val signed = assertIs<BarnardB005AssembleResult.Assembled>(
                        BarnardB005EnvelopeV2.assembleSignedEnvelope(unsigned.toBeSigned, signature),
                    ).signedEnvelope
                    val container = assertNotNull(BarnardB005EnvelopeV2.encodeContainer(0, signed))
                    signed.takeIf { BarnardB005EnvelopeV2.verify(container, from) != null }
                }
            }
        }

        private fun map(vararg entries: Pair<Int, ByteArray>): ByteArray =
            cbor.map(entries.map { (key, value) -> cbor.uint(key.toLong()) to value })

        private fun abiWord(value: Int): ByteArray = ByteArray(32).also {
            it[30] = (value shr 8).toByte()
            it[31] = value.toByte()
        }

        private fun sha256(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)
    }

    private companion object {
        const val EVENT_END = 1_800_003_299L
        const val SEPOLIA = 11_155_111L
        const val REGISTRY_READER = "0xd4852f8526a1555a1b2c34145f0ecda412a53c51"
        val EVENT_REGISTRY = "1284a559ce2e4ba7551a87a4fb66f34dcf9b0170".hexToByteArray()
        val DEFINITION_REGISTRY = "1f2eb14790f1108a3e54d8eb3f65b89ad08ec400".hexToByteArray()
    }
}
