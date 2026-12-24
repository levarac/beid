package org.levarac.parallax.submission

import org.levarac.parallax.observation.COSE_SIGN1_TAG
import org.levarac.parallax.observation.toHex

/** What a signed Observation says about its Event Definition: its own time, and the definition it names. */
public class StoredObservationDefinition internal constructor(
    public val observedAtEpochSeconds: Long,
    /** 64 lowercase hexadecimal characters. */
    public val eventDefinitionDigestHex: String,
)

/**
 * Reads the time and the definition digest back from exact signed bytes, or
 * returns `null` when they are not an Observation of this profile.
 *
 * A host that did not know the operator of a window when it signed it asks the
 * registry later. The question must use the time in the signed bytes, and the
 * answer fits only if it is the definition the bytes name. This function does
 * not verify the signature. The host reads bytes it signed and stored itself.
 */
public fun storedObservationDefinition(stored: StoredObservationV1): StoredObservationDefinition? = try {
    val root = requireNotNull(readWhole(stored.signedBytes.toByteArray()) as? SubmissionCborValue.Tag) {
        "a stored Observation must be tagged"
    }
    require(root.tag == COSE_SIGN1_TAG) { "a stored Observation must use COSE_Sign1 tag 18" }
    val cose = requireNotNull(root.value as? SubmissionCborValue.ArrayValue) { "COSE_Sign1 must be an array" }
    require(cose.values.size == 4) { "COSE_Sign1 must contain four fields" }
    val fields = requireNotNull(
        readWhole(cose.values[2].asBytes("Observation")) as? SubmissionCborValue.MapValue,
    ) { "an Observation must be a map" }.entries
    require(fields.size == OBSERVATION_FIELD_COUNT) { "an Observation must contain eight fields" }
    fields.forEachIndexed { index, field ->
        require(field.first.asUnsigned("Observation field key") == index + 1L) {
            "Observation keys must be ordered and complete"
        }
    }
    StoredObservationDefinition(
        observedAtEpochSeconds = fields[OBSERVED_AT_INDEX].second.asUnsigned("observedAt"),
        eventDefinitionDigestHex = definitionDigestHex(fields[PAYLOAD_INDEX].second.asBytes("payload")),
    )
} catch (_: IllegalArgumentException) {
    null
}

private fun readWhole(bytes: ByteArray): SubmissionCborValue {
    val reader = SubmissionCborReader(bytes)
    return reader.readValue().also { reader.requireFinished() }
}

/**
 * The digest is the first of the five payload fields. The payload can contain
 * `null` further on, which the receipt reader refuses on purpose, so only the
 * fixed start of the deterministic encoding is read here.
 */
private fun definitionDigestHex(payload: ByteArray): String {
    require(payload.size >= PAYLOAD_START.size + DIGEST_BYTES) { "truncated mutual-sensing payload" }
    require(payload.copyOf(PAYLOAD_START.size).contentEquals(PAYLOAD_START)) { "unexpected mutual-sensing payload" }
    return payload.copyOfRange(PAYLOAD_START.size, PAYLOAD_START.size + DIGEST_BYTES)
        .toHex()
}

private const val OBSERVATION_FIELD_COUNT = 8
private const val OBSERVED_AT_INDEX = 5
private const val PAYLOAD_INDEX = 7
private const val DIGEST_BYTES = 32

/** A map of five fields, the key 1, and a byte string of 32 bytes. */
private val PAYLOAD_START = byteArrayOf(0xa5.toByte(), 0x01, 0x58, 0x20)
