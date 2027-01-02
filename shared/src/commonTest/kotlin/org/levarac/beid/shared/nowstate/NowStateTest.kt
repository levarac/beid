package org.levarac.beid.shared.nowstate

import kotlin.test.Test
import kotlin.test.assertEquals
import org.levarac.beid.shared.sensing.ScanPhaseKind

/**
 * Every combination of the inputs, against literal expectations taken from iOS
 * `CollectionHomeView` at `d1ef71a9`.
 *
 * Each row writes the six flags as one string in the order Bluetooth off, code
 * entry offered, joinable candidate, saved Record, stopped, advertising:
 * `1` is true, `0` is false and `*` is either. Every combination must match
 * exactly one row, so the table has no order of its own that could hide one.
 */
class NowStateTest {
    private data class Row(
        val phase: ScanPhaseKind,
        val flags: String,
        val kind: NowStateKind,
        val card: NowCardRole?,
        val warning: Boolean,
    )

    private val table = listOf(
        Row(ScanPhaseKind.SENSING, "******", NowStateKind.JOINING, NowCardRole.FOUND_OR_JOINING, false),
        Row(ScanPhaseKind.EVENT_FOUND, "0*****", NowStateKind.EVENT_FOUND, NowCardRole.FOUND_OR_JOINING, false),
        Row(ScanPhaseKind.EVENT_FOUND, "1*****", NowStateKind.EVENT_FOUND, NowCardRole.FOUND_OR_JOINING, true),
        Row(ScanPhaseKind.RECORDING, "0*****", NowStateKind.RECORDING, NowCardRole.SENSING, false),
        Row(ScanPhaseKind.RECORDING, "1*****", NowStateKind.RECORDING_PAUSED, NowCardRole.SENSING, true),
        Row(ScanPhaseKind.SIGNAL_LOST, "0*****", NowStateKind.SIGNAL_LOST, NowCardRole.SIGNAL_LOST, false),
        Row(ScanPhaseKind.SIGNAL_LOST, "1*****", NowStateKind.SIGNAL_LOST, NowCardRole.SIGNAL_LOST, true),

        Row(ScanPhaseKind.IDLE, "***1**", NowStateKind.SAVED, NowCardRole.SAVED, false),
        Row(ScanPhaseKind.IDLE, "***01*", NowStateKind.STOPPED, null, false),
        Row(ScanPhaseKind.IDLE, "0**001", NowStateKind.SENSING_CONTINUES, NowCardRole.SENSING, false),
        Row(ScanPhaseKind.IDLE, "1**001", NowStateKind.SENSING_CONTINUES_PAUSED, NowCardRole.SENSING, true),

        Row(ScanPhaseKind.IDLE, "000000", NowStateKind.LISTENING, NowCardRole.LISTENING, false),
        Row(ScanPhaseKind.IDLE, "001000", NowStateKind.EVENT_NEARBY, NowCardRole.FOUND_OR_JOINING, false),
        Row(ScanPhaseKind.IDLE, "010000", NowStateKind.NOT_FOUND_YET, NowCardRole.NOT_FOUND_YET, false),
        Row(ScanPhaseKind.IDLE, "011000", NowStateKind.NOT_FOUND_YET, NowCardRole.FOUND_OR_JOINING, false),
        Row(ScanPhaseKind.IDLE, "100000", NowStateKind.LISTENING_PAUSED, null, true),
        Row(ScanPhaseKind.IDLE, "101000", NowStateKind.EVENT_NEARBY, NowCardRole.FOUND_OR_JOINING, true),
        Row(ScanPhaseKind.IDLE, "110000", NowStateKind.NOT_FOUND_YET, null, true),
        Row(ScanPhaseKind.IDLE, "111000", NowStateKind.NOT_FOUND_YET, NowCardRole.FOUND_OR_JOINING, true),
    )

    @Test
    fun everyCombinationResolvesToItsLiteralState() {
        var combinations = 0
        val mismatches = mutableListOf<String>()
        for (phase in ScanPhaseKind.entries) {
            for (bits in 0 until 64) {
                val flags = bits.toString(radix = 2).padStart(6, '0')
                val rows = table.filter { row ->
                    row.phase == phase && row.flags.indices.all { row.flags[it] == '*' || row.flags[it] == flags[it] }
                }
                assertEquals(1, rows.size, "$phase $flags must match exactly one row")
                val expected = rows.single()
                val actual = resolveNowState(
                    phase = phase,
                    isBluetoothOff = flags[0] == '1',
                    offersCodeEntry = flags[1] == '1',
                    hasJoinableCandidate = flags[2] == '1',
                    hasSavedRecord = flags[3] == '1',
                    isStopped = flags[4] == '1',
                    isAdvertising = flags[5] == '1',
                )
                val want = "${expected.kind}/${expected.card}/${expected.warning}"
                val got = "${actual.kind}/${actual.card}/${actual.showsBluetoothWarning}"
                if (want != got) mismatches += "$phase $flags: expected $want, got $got"
                combinations += 1
            }
        }
        assertEquals(320, combinations)
        assertEquals(emptyList(), mismatches, "${mismatches.size} of $combinations combinations differ")
    }

    @Test
    fun radioRecoveryPreservesTheActiveCardAndDoesNotImplyBluetoothIsOff() {
        fun paused(phase: ScanPhaseKind, saved: Boolean = false, stopped: Boolean = false) =
            resolveNowState(phase, false, false, false, saved, stopped, false, isRadioPaused = true)

        for (phase in listOf(ScanPhaseKind.SENSING, ScanPhaseKind.IDLE)) {
            assertEquals(NowStateKind.SENSING_CONTINUES_PAUSED, paused(phase).kind)
            assertEquals(false, paused(phase).showsBluetoothWarning)
        }
        assertEquals(NowStateKind.SAVED, paused(ScanPhaseKind.IDLE, saved = true).kind)
        assertEquals(NowStateKind.STOPPED, paused(ScanPhaseKind.IDLE, stopped = true).kind)
        assertEquals(NowCardRole.FOUND_OR_JOINING, paused(ScanPhaseKind.EVENT_FOUND).card)
        assertEquals(NowCardRole.SIGNAL_LOST, paused(ScanPhaseKind.SIGNAL_LOST).card)
        assertEquals(NowStateKind.RECORDING_PAUSED, paused(ScanPhaseKind.RECORDING).kind)
        for (phase in listOf(ScanPhaseKind.EVENT_FOUND, ScanPhaseKind.SIGNAL_LOST, ScanPhaseKind.RECORDING)) {
            assertEquals(true, paused(phase).isRecordingPaused)
            assertEquals(false, paused(phase).showsBluetoothWarning)
        }
    }
}
