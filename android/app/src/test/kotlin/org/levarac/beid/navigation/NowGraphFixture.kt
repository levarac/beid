package org.levarac.beid.navigation

import android.bluetooth.BluetoothAdapter
import android.content.Context
import android.content.Intent
import android.os.Looper
import androidx.activity.ComponentDialog
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.time.Duration
import java.time.Instant
import java.util.UUID
import org.levarac.beid.onboarding.OnboardingPreferences
import org.levarac.beid.persistence.ProofRecord
import org.levarac.beid.persistence.ProofRecordStore
import org.levarac.beid.sensing.EventJoinSession
import org.levarac.beid.sensing.EventJoinUiState
import org.levarac.beid.sensing.NearbyEventCard
import org.levarac.beid.sensing.ReportSending
import org.levarac.beid.sensing.ScanStopResult
import org.levarac.beid.ui.screens.FakeEventJoinSession
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowLooper

/**
 * What the Now tests that run the production [AppNavHost] share: a session
 * whose join, Stop and end move its state and its stop result in the
 * coordinator's order.
 */
internal class NowGraphFixture(
    folder: File,
    initial: EventJoinUiState = EventJoinUiState.Idle,
    reportSending: ReportSending? = null,
) {
    val context: Context get() = ApplicationProvider.getApplicationContext()
    val recordId: UUID = UUID.fromString("00000000-0000-0000-0000-000000000042")
    val card = NearbyEventCard("Nearby gathering", eventIdHex = "ab".repeat(16), eventCodeHashHex = "cd".repeat(8))
    val fake = FakeEventJoinSession(initial, currentProofId = recordId, reportSending = reportSending)
    val store = ProofRecordStore(File(folder, "now-graph-records.json"))

    /** Set false for a session that ignores a Join tap, as when the event is already gone. */
    var acceptsJoins = true

    /** What the next Stop leaves behind. */
    var stopResult: ScanStopResult = ScanStopResult.Stopped(recordId = null, eventName = "Nearby gathering")

    /** The Record of the running session. A test can start without one and create it later. */
    var currentRecordId: UUID? = recordId

    val session = object : EventJoinSession by fake {
        override val currentProofId: UUID? get() = currentRecordId

        override fun joinNearbyEvent(eventCodeHashHex: String) {
            if (!acceptsJoins) return
            fake.joinNearbyEvent(eventCodeHashHex)
            fake.emit(EventJoinUiState.RequestingPermission)
            fake.clearScanStopResult()
        }

        override fun leaveEvent() {
            fake.leaveEvent()
            fake.stopWith(stopResult)
        }
    }

    /** The registered period is over: the session ends, and no Stop left a result. */
    fun endPeriod() = fake.emit(EventJoinUiState.Idle)

    init {
        OnboardingPreferences(context).hasCompletedOnboarding = true
        shadowOf(BluetoothAdapter.getDefaultAdapter()).setEnabled(true)
    }

    fun storeRecord(eventName: String? = "Nearby gathering") = store.add(
        ProofRecord(recordId, "nearby-gathering", Instant.parse("2026-12-23T01:00:00Z"), 3, eventName = eventName),
    )

    /** The radio broadcast `AppNavHost`'s `BluetoothStateMonitor` follows. */
    fun radioOff() {
        shadowOf(BluetoothAdapter.getDefaultAdapter()).setEnabled(false)
        context.sendBroadcast(
            Intent(BluetoothAdapter.ACTION_STATE_CHANGED).putExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.STATE_OFF),
        )
        ShadowLooper.idleMainLooper()
    }
}

/** Settles the last interaction first, so its effects start any wait before the clock jumps. */
internal fun ComposeTestRule.idleFor(seconds: Long) {
    waitForIdle()
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(seconds))
    waitForIdle()
}

internal fun ComposeTestRule.onHeading(text: String) = onNode(hasText(text) and isHeading())

/** System Back while a dialog is open. Its window gets the key, not the activity's. */
internal fun ComposeTestRule.backInTheDialog() = runOnIdle {
    (ShadowDialog.getLatestDialog() as ComponentDialog).onBackPressedDispatcher.onBackPressed()
}

/** The Stop button of the page, and Stop sensing in the question that follows. */
internal fun ComposeTestRule.tapStop() = onNodeWithTag("scan.stop-sensing").assertIsDisplayed().performClick()
internal fun ComposeTestRule.confirmStop() = onNodeWithTag("scan.stop-confirm.stop").performClick()
internal fun ComposeTestRule.stopQuestion() = onNodeWithText("Stop sensing?")
