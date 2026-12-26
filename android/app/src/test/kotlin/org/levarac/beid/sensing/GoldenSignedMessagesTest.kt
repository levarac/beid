package org.levarac.beid.sensing

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.security.MessageDigest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Test
import org.junit.runner.RunWith
import org.levarac.barnard.BarnardIdentity
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Checks Android against the bytes iOS recorded in
 * `shared/src/commonTest/fixtures/golden/signed-messages-v1.json` (beid#999;
 * iOS recomputes the same file in `ios/BeidTests/GoldenSignedMessagesTests.swift`).
 * Every expected value below is read from the fixture and compared with what
 * the production Android code or Barnard Android produces for the fixture's
 * inputs; nothing here restates an expected value.
 *
 * The fixture's public keys and wallet address are inputs taken as recorded.
 * This test proves how each message is assembled and signed from them, not how
 * a key is derived. The one exception is the owner key: the fixture's owner
 * seed is put into the production [OwnerKeyProvider] through its storage seam,
 * and a separate test compares the provider's public key with the recorded
 * one. The recorded RFC 6979 signatures then pin the
 * argument order of `OwnerKeyProvider.signSelfProof` and
 * `signWalletAcknowledgement` and of the [BarnardSensingCryptography] facade.
 *
 * Covered: the event id hash, the self-proof input and its owner-key
 * signature, the account-binding text and the hex handed to the wallet, the
 * wallet-acknowledgement input and its owner-key signature, and every refusal
 * case of those families.
 *
 * Left out, and why (checked against this tree):
 * - `windowReport` is `SensingCoordinator.windowReportPayload`, which exists only
 *   under `ios/Beid`; Android has no such builder (it signs the prepared
 *   observation Sig_structure in `WindowObservationAccumulator`).
 * - `canonicalObservation` is built by shared `prepareMutualSensingObservation`,
 *   which Android calls unchanged. shared's `MutualSensingObservationTest` pins
 *   the Sig_structure of one Parallax vector, and this fixture's scenario
 *   (the iOS `ReportSubmissionGoldenScenario`) is not pinned in shared or in an
 *   Android test; only iOS reads it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GoldenSignedMessagesTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val identity = BarnardIdentity(context)
    private val cryptography: SensingCryptography = BarnardSensingCryptography(context)

    private val fixture: JsonObject = Json.parseToJsonElement(
        requireNotNull(javaClass.getResourceAsStream("/golden/signed-messages-v1.json")) {
            "golden fixture is not on the Android test classpath"
        }.use { String(it.readBytes(), Charsets.UTF_8) },
    ).jsonObject

    private val derivedKeys: JsonObject = fixture.getValue("derivedKeys").jsonObject
    private val ownerPublicKey = derivedKeys.string("ownerPublicKeyHex").hexToByteArray()
    private val walletAddress = derivedKeys.string("walletAddressHex").hexToByteArray()

    /** Production owner-key path (provider and facade) rooted in the fixture's test-only owner seed. */
    private val signingCryptography: BarnardSensingCryptography by lazy {
        val seed = fixture.getValue("testKeys").jsonObject.string("ownerSeedHex").hexToByteArray()
        BarnardSensingCryptography(
            context = context,
            keyStorage = FixedSeedStorage(seed),
            randomSource = NoRandomSource,
        )
    }

    @Test
    fun fixtureSchemaIsTheOneThisTestReads() {
        assertEquals("beid-golden/signed-messages/v1", fixture.string("schema"))
    }

    @Test
    fun ownerKeyFromTheFixtureSeedHasTheRecordedPublicKey() {
        assertEquals(derivedKeys.string("ownerPublicKeyHex"), signingCryptography.ownerPublicKey().toLowercaseHex())
    }

    @Test
    fun selfProofInputAndSignatureMatchTheFixture() {
        val cases = fixture.cases("selfProof")
        assertEquals(
            listOf("one-enin", "range", "start-after-end-refused"),
            cases.map { it.string("name") },
            "selfProof cases changed: cover the new case and update this list",
        )

        var refusals = 0
        cases.forEach { case ->
            val name = case.string("name")
            val expected = case.getValue("expected").jsonObject
            val eventIdHash = EventIdHash.compute(case.string("eventCode"))
            val eventSigningPublicKey = expected.string("eventSigningPublicKeyHex").hexToByteArray()
            val eninStart = case.long("eninStart")
            val eninEnd = case.long("eninEnd")

            assertEquals(expected.string("eventIdHashHex"), eventIdHash.toLowercaseHex(), "$name: event id hash")

            val message = identity.buildSelfProofMessage(
                eventIdHash,
                eventSigningPublicKey,
                eninStart.toULong(),
                eninEnd.toULong(),
                ownerPublicKey,
            )
            val signature = signingCryptography.signSelfProof(eventIdHash, eventSigningPublicKey, eninStart, eninEnd)
            if (expected.getValue("signingInputHex") is JsonNull) {
                refusals++
                assertNull(message, "$name: Barnard must refuse this input")
                assertNull(signature, "$name: the owner key must refuse to sign this input")
                assertTrue(expected.getValue("signedDigestSha256Hex") is JsonNull, "$name: fixture refusal has no digest")
                assertTrue(expected.getValue("signature") is JsonNull, "$name: fixture refusal has no signature")
            } else {
                val bytes = assertNotNull(message, "$name: Barnard must build this input")
                assertEquals(expected.string("signingInputHex"), bytes.toLowercaseHex(), "$name: signing input")
                assertEquals(expected.string("signedDigestSha256Hex"), sha256Hex(bytes), "$name: signed digest")
                assertSignature(expected.getValue("signature").jsonObject, signature, "$name: owner-key signature")
            }
        }
        assertEquals(1, refusals, "selfProof refusal case count changed")
    }

    @Test
    fun accountBindingTextAndWalletMessageMatchTheFixture() {
        val cases = fixture.cases("accountBinding")
        assertEquals(
            listOf("sepolia", "mainnet-id", "non-canonical-issued-at-refused"),
            cases.map { it.string("name") },
            "accountBinding cases changed: cover the new case and update this list",
        )

        var refusals = 0
        cases.forEach { case ->
            val name = case.string("name")
            val expected = case.getValue("expected").jsonObject
            val message = BindingMessage(
                walletAddress = walletAddress,
                ownerPublicKey = ownerPublicKey,
                chainId = case.long("chainId"),
                nonce = case.string("nonceHex").hexToByteArray(),
                issuedAt = case.string("issuedAt"),
            )

            val text = message.canonicalText(cryptography)
            val walletMessageHex = message.walletMessageHex(cryptography)
            if (expected.getValue("text") is JsonNull) {
                refusals++
                assertNull(text, "$name: text must be refused")
                assertTrue(expected.getValue("walletMessageHex") is JsonNull, "$name: fixture refusal has no wallet message")
                assertNull(walletMessageHex, "$name: wallet message must be refused")
            } else {
                assertEquals(expected.string("text"), text, "$name: canonical text")
                assertEquals(expected.string("walletMessageHex"), walletMessageHex, "$name: wallet message hex")
            }
        }
        assertEquals(1, refusals, "accountBinding refusal case count changed")
    }

    @Test
    fun walletAcknowledgementInputAndSignatureMatchTheFixture() {
        val cases = fixture.cases("walletAcknowledgement")
        assertEquals(
            listOf("after-sepolia-binding", "empty-wallet-signature-refused"),
            cases.map { it.string("name") },
            "walletAcknowledgement cases changed: cover the new case and update this list",
        )

        // A case may name the binding whose recorded test-wallet signature it acknowledges.
        val bindingSignaturesHex = fixture.cases("accountBinding").mapNotNull { binding ->
            val signatureHex = binding.getValue("expected").jsonObject["testWalletSignatureHex"]
            if (signatureHex == null) null else binding.string("name") to signatureHex.jsonPrimitive.content
        }.toMap()

        var refusals = 0
        cases.forEach { case ->
            val name = case.string("name")
            val expected = case.getValue("expected").jsonObject
            val source = case["walletSignatureFrom"]
            val walletSignature = (
                if (source != null) bindingSignaturesHex.getValue(source.jsonPrimitive.content)
                else case.string("walletSignatureHex")
                ).hexToByteArray()

            val message = identity.buildWalletAcknowledgementMessage(walletAddress, walletSignature)
            val signature = signingCryptography.signWalletAcknowledgement(walletAddress, walletSignature)
            if (expected.getValue("signingInputHex") is JsonNull) {
                refusals++
                assertNull(message, "$name: Barnard must refuse this input")
                assertNull(signature, "$name: the owner key must refuse to sign this input")
                assertTrue(expected.getValue("signedDigestSha256Hex") is JsonNull, "$name: fixture refusal has no digest")
                assertTrue(expected.getValue("signature") is JsonNull, "$name: fixture refusal has no signature")
            } else {
                val bytes = assertNotNull(message, "$name: Barnard must build this input")
                assertEquals(expected.string("signingInputHex"), bytes.toLowercaseHex(), "$name: signing input")
                assertEquals(expected.string("signedDigestSha256Hex"), sha256Hex(bytes), "$name: signed digest")
                assertSignature(expected.getValue("signature").jsonObject, signature, "$name: owner-key signature")
            }
        }
        assertEquals(1, refusals, "walletAcknowledgement refusal case count changed")
    }

    /**
     * docs/kmp-shared-foundation.md section 4 step 6: the venue pack importer
     * reads the shared bundle limit and floor division and keeps no copy. A
     * source check on purpose: the limit is a constant, so class files do not
     * show where it came from. Imports and comments do not count as use.
     */
    @Test
    fun venuePackImporterKeepsNoOwnBundleLimitOrFloorDivision() {
        val source = File("src/main/kotlin/org/levarac/beid/venue/VenuePackImporterAdapter.kt").readText()
        val code = source
            .replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "")
            .replace(Regex("//.*"), "")
            .lines()
            .filterNot { it.startsWith("import ") }
            .joinToString("\n")

        assertTrue(source.contains("import org.levarac.parallax.venue.MAX_VENUE_BUNDLE_BYTES\n"), "shared bundle limit")
        assertTrue(source.contains("import org.levarac.parallax.venue.venueFloorDiv\n"), "shared floor division")
        assertTrue(code.contains("if (connection.contentLengthLong > MAX_VENUE_BUNDLE_BYTES)"), "announced size check")
        assertTrue(code.contains("readBoundedVenueBundle(input, MAX_VENUE_BUNDLE_BYTES)"), "size check while reading")
        assertTrue(code.contains("?.let { venueFloorDiv(nowUnixSeconds, it.toLong()) }"), "window number")
        assertFalse(Regex("1_?048_?576|floorDiv\\(").containsMatchIn(code.replace("venueFloorDiv(", "")), "own copy")
        // A declaration with a shared name would hide the import. Only the uses above may name them.
        assertEquals(2, Regex("\\bMAX_VENUE_BUNDLE_BYTES\\b").findAll(code).count(), "uses of the bundle limit")
        assertEquals(1, Regex("\\bvenueFloorDiv\\b").findAll(code).count(), "uses of the floor division")
    }

    private fun assertSignature(expected: JsonObject, actual: SensingRecoverableSignature?, label: String) {
        val signature = assertNotNull(actual, "$label: the owner key must sign this input")
        assertEquals(expected.string("r"), signature.r.toLowercaseHex(), "$label: r")
        assertEquals(expected.string("s"), signature.s.toLowercaseHex(), "$label: s")
        assertEquals(expected.getValue("v").jsonPrimitive.long.toInt(), signature.v, "$label: v")
    }

    private fun JsonObject.string(key: String): String = getValue(key).jsonPrimitive.content

    private fun JsonObject.long(key: String): Long = getValue(key).jsonPrimitive.long

    private fun JsonObject.cases(section: String): List<JsonObject> =
        getValue(section).jsonArray.map { it.jsonObject }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).toLowercaseHex()

    private class FixedSeedStorage(private val seed: ByteArray) : OwnerKeyStorage {
        override fun readBytes(key: String): OwnerKeyReadResult = OwnerKeyReadResult.Present(seed)
        override fun putBytes(key: String, bytes: ByteArray) = error("the fixture seed must not be rewritten")
    }

    private object NoRandomSource : OwnerKeyRandomSource {
        override fun randomBytes(count: Int): ByteArray = error("the fixture seed is present; no entropy is needed")
    }
}
