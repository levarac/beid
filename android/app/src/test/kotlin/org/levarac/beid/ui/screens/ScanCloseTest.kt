package org.levarac.beid.ui.screens

import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.semantics.SemanticsActions
import java.io.File
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.levarac.beid.navigation.backInTheDialog
import org.levarac.beid.navigation.confirmStop
import org.levarac.beid.navigation.stopQuestion
import org.levarac.beid.navigation.tapStop
import org.levarac.beid.persistence.BindingRecordStore
import org.levarac.beid.persistence.SelfProofRecordStore
import org.levarac.beid.persistence.ProofRecordStore
import org.levarac.beid.sensing.ProofRecordingBridge
import org.levarac.beid.sensing.EventBindingState
import org.levarac.beid.sensing.EventJoinCoordinator
import org.levarac.beid.sensing.EventJoinSession
import org.levarac.beid.sensing.EventJoinUiState
import org.levarac.beid.sensing.FakeEventJoinEngine
import org.levarac.beid.sensing.FakeNearbyEventRegistry
import org.levarac.beid.sensing.FakeSensingCryptography
import org.levarac.beid.sensing.NearbyEventPromotionFixture
import org.levarac.beid.sensing.ScanEventSession
import org.levarac.beid.sensing.ScanPhase
import org.levarac.beid.sensing.joinPromotedVectorEvent
import org.levarac.beid.ui.theme.BeidAppTheme
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@OptIn(ExperimentalCoroutinesApi::class)
class ScanCloseTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val files = TemporaryFolder()

    private val event = ScanEventSession(eventCode = "ABC123")

    @Test fun closeFromIdlePhase() = closesToHome(ScanPhase.Idle, asksFirst = false)
    @Test fun closeFromSensing() = closesToHome(ScanPhase.Sensing, asksFirst = false)
    @Test fun closeFromEventFound() = closesToHome(ScanPhase.EventFound(event), asksFirst = true)
    @Test fun closeFromRecording() = closesToHome(ScanPhase.Recording(event, 3), asksFirst = true)
    @Test fun closeFromSignalLost() = closesToHome(ScanPhase.SignalLost(event, 3), asksFirst = true)

    /** The session has no Record. After a detection it asks all the same. */
    private fun closesToHome(phase: ScanPhase, asksFirst: Boolean) {
        val fake = FakeEventJoinSession(EventJoinUiState.Sensing(phase))
        val session = object : EventJoinSession by fake {
            override fun leaveEvent() {
                fake.leaveEvent()
                fake.emit(EventJoinUiState.Idle)
            }
        }
        var accountOpens = 0
        val model = EventJoinViewModel(session)
        compose.setContent {
            BeidAppTheme {
                EventJoinScreen(model, onOpenAccount = { accountOpens++ }, onOpenManualEventCode = {})
            }
        }
        // Account remains reachable in every phase, independently of Stop.
        compose.onNodeWithTag(EventJoinScreenTestTags.ACCOUNT_ENTRY).assertIsDisplayed().performClick()
        assertEquals(1, accountOpens)
        compose.onNodeWithText("Close").assertDoesNotExist()
        compose.tapStop()
        if (asksFirst) {
            compose.stopQuestion().assertIsDisplayed()
            assertEquals(0, fake.leaveEventCallCount)
            compose.confirmStop()
        }
        compose.stopQuestion().assertDoesNotExist()
        compose.onNodeWithTag(EventJoinScreenTestTags.NEARBY_EVENT_LIST).assertIsDisplayed()
        compose.onNodeWithTag("scan.stop-sensing").assertDoesNotExist()
        compose.onNodeWithTag(EventJoinScreenTestTags.ACCOUNT_ENTRY).assertIsDisplayed()
        assertEquals(1, fake.leaveEventCallCount)
        assertEquals(EventJoinUiState.Idle, model.uiState.value.sessionState)
    }

    @Test fun closeFinalizesRecordingThroughExistingCoordinatorLeavePath() = closesRealSession(signalLost = false)
    @Test fun closeFinalizesSignalLostThroughExistingCoordinatorLeavePath() = closesRealSession(signalLost = true)

    @Test fun keepSensingPreservesRecording() = closesRealSession(keepSensing = true)
    @Test fun keepSensingPreservesSignalLost() = closesRealSession(signalLost = true, keepSensing = true)
    @Test fun staleConfirmationCannotFinalizeNewerSession() = closesRealSession(replaceSession = true)
    @Test fun systemBackOnConfirmationKeepsSensing() = closesRealSession(keepSensing = true, dismissWithBack = true)
    @Test fun systemBackOnConfirmationKeepsSensingAfterSignalLoss() =
        closesRealSession(signalLost = true, keepSensing = true, dismissWithBack = true)

    /** A coordinator that has joined the vector event and stores what it records. */
    private inner class RealSession(scope: TestScope, devicesForARecord: Int = 1) {
        val engine = FakeEventJoinEngine()
        val registry = FakeNearbyEventRegistry()
        val proofFile = File(files.root, "self-proofs.json")
        val proofs = SelfProofRecordStore(proofFile)
        val records = ProofRecordStore(File(files.root, "proof-records.json"))
        val collected = mutableListOf<UUID>()
        val coordinator = EventJoinCoordinator(
            engine = engine,
            nearbyRegistry = registry,
            nowEpochMillis = { NearbyEventPromotionFixture.VECTOR_NOW_EPOCH_MILLIS + scope.testScheduler.currentTime },
            coroutineScope = scope.backgroundScope,
            sensingCryptography = FakeSensingCryptography(),
            selfProofRecordStore = proofs,
            bindingRecordStore = BindingRecordStore(File(files.root, "bindings.json")),
            eventConfirmThreshold = devicesForARecord,
        )

        init {
            val bridge = coordinator.sharedProofRecordingBridge(ProofRecordingBridge(records))
            coordinator.onProofCollected = { id, session, peers ->
                collected += id
                bridge.onProofCollected(id, session, peers)
            }
            scope.joinPromotedVectorEvent(coordinator, engine, registry)
        }
    }

    /** On the real page with the real session: "Record saved" shows the numbers of the session that just ended. */
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "en-rUS-w411dp-h891dp")
    @Test fun aRecordCreatedWhileTheQuestionIsOpenIsSavedAndShown() = runTest {
        val real = RealSession(this, devicesForARecord = 3)
        val start = NearbyEventPromotionFixture.VECTOR_NOW_EPOCH_MILLIS
        try {
            real.engine.emitDetection(enin = 1, rpid = "aa", detectedDisplayId = "device-1", timestampMs = start)
            real.engine.emitDetection(enin = 1, rpid = "bb", detectedDisplayId = "device-2", timestampMs = start + 60_000)
            assertNull(real.coordinator.currentProofId)
            val model = EventJoinViewModel(real.coordinator)
            var closed = 0
            compose.setContent { BeidAppTheme { SensingDetailsRoute(model, real.coordinator, onClose = { closed++ }, onOpenEventCodeEntry = {}, onOpenBluetoothSettings = {}) } }

            compose.tapStop()
            compose.onNodeWithText("This ends your sensing session at this event. No Record has been created yet.")
                .assertIsDisplayed()
            compose.runOnIdle {
                real.engine.emitDetection(enin = 3, rpid = "cc", detectedDisplayId = "device-3", timestampMs = start + 125_000)
            }
            assertEquals(1, real.collected.size)
            compose.stopQuestion().assertIsDisplayed()
            compose.confirmStop()

            assertEquals(EventJoinUiState.Idle, real.coordinator.state.value)
            assertEquals(real.collected.single(), real.records.records.single().id)
            assertEquals(0, closed)
            compose.onNode(hasText("Record saved") and isHeading()).assertIsDisplayed()
            compose.onNodeWithTag(EventJoinScreenTestTags.PEERS_VERIFIED_ROW).performScrollTo()
                .assertTextEquals("3", "DEVICES HEARD")
            compose.onNodeWithTag("scan.elapsed").assertTextEquals("2:05", "ELAPSED")
            // The windows are read off the main thread.
            compose.waitUntil(5_000) {
                compose.onAllNodes(hasContentDescription("oldest first: 2, 0, 1.", substring = true))
                    .fetchSemanticsNodes().size == 1
            }
        } finally {
            real.coordinator.dispose()
        }
    }

    private fun closesRealSession(
        signalLost: Boolean = false,
        keepSensing: Boolean = false,
        replaceSession: Boolean = false,
        dismissWithBack: Boolean = false,
    ) = runTest {
        val real = RealSession(this)
        val (engine, registry, coordinator) = Triple(real.engine, real.registry, real.coordinator)
        val (proofFile, proofs, records) = Triple(real.proofFile, real.proofs, real.records)
        val collected = real.collected
        try {
            engine.emitDetection(enin = 1, rpid = "aa", detectedDisplayId = "device-1")
            engine.emitDetection(enin = 2, rpid = "bb", detectedDisplayId = "device-2")
            engine.emitDetection(enin = 3, rpid = "cc", detectedDisplayId = "device-3")
            assertIs<ScanPhase.Recording>(assertIs<EventJoinUiState.Sensing>(coordinator.state.value).phase)
            if (signalLost) coordinator.simulateSignalLost()
            var leaveCalls = 0
            val session = object : EventJoinSession by coordinator {
                override fun leaveEvent() {
                    leaveCalls++
                    coordinator.leaveEvent()
                }
            }
            val model = EventJoinViewModel(session)
            lateinit var backDispatcher: OnBackPressedDispatcher
            compose.setContent {
                backDispatcher = LocalOnBackPressedDispatcherOwner.current!!.onBackPressedDispatcher
                BeidAppTheme { EventJoinScreen(model, onOpenAccount = {}, onOpenManualEventCode = {}) }
            }

            compose.tapStop()

            compose.stopQuestion().assertIsDisplayed()
            compose.onNodeWithText("This ends your sensing session at this event. Any saved Record stays in Records on this device.")
                .assertIsDisplayed()
            assertEquals(0, leaveCalls)
            assertEquals(0, proofs.records.size)
            val liveState = coordinator.state.value
            val originalProof = collected.single()
            if (keepSensing) {
                if (dismissWithBack) {
                    // System Back on the question means "Cancel", not leaving the activity.
                    compose.backInTheDialog()
                } else {
                    compose.onNodeWithText("Cancel").assertIsDisplayed().performClick()
                }
                compose.stopQuestion().assertDoesNotExist()
                assertEquals(liveState, coordinator.state.value)
                assertEquals(originalProof, records.records.single().id)
                assertEquals(0, leaveCalls)
                assertEquals(0, proofs.records.size)
                if (dismissWithBack) {
                    // Once dismissed, the screen no longer intercepts Back.
                    compose.runOnIdle { assertFalse(backDispatcher.hasEnabledCallbacks()) }
                }
                return@runTest
            }
            // Retain the old callback before any external session change removes its screen.
            val confirm = compose.onNodeWithTag("scan.stop-confirm.stop").assertIsDisplayed()
                .fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
            if (replaceSession) {
                coordinator.leaveEvent()
                joinPromotedVectorEvent(coordinator, engine, registry)
                engine.emitDetection(enin = 4, rpid = "dd", detectedDisplayId = "device-4")
                engine.emitDetection(enin = 5, rpid = "ee", detectedDisplayId = "device-5")
                engine.emitDetection(enin = 6, rpid = "ff", detectedDisplayId = "device-6")
                assertEquals(2, collected.size)
                compose.stopQuestion().assertDoesNotExist()
            }
            val beforeConfirm = coordinator.state.value
            // Invoke the same captured callback twice, including after its screen disappears.
            compose.runOnIdle { confirm(); confirm() }
            if (replaceSession) {
                assertEquals(0, leaveCalls)
                assertEquals(beforeConfirm, coordinator.state.value)
                compose.stopQuestion().assertDoesNotExist()
                assertEquals(1, proofs.records.size)
                return@runTest
            }

            compose.onNode(hasText("Sensing stopped") and isHeading()).assertIsDisplayed()
            compose.onNodeWithTag(EventJoinScreenTestTags.NEARBY_EVENT_LIST).assertDoesNotExist()
            assertEquals(1, leaveCalls)
            assertEquals(EventJoinUiState.Idle, coordinator.state.value)
            assertNull(engine.getCurrentEventCode())
            assertNull(engine.configuredRelayVerifier)
            assertEquals(EventBindingState.None, coordinator.bindingState)
            assertEquals(collected.single(), SelfProofRecordStore(proofFile).records.single().proofId)
            // Close ends the session; like iOS reset(), it preserves automatic transport.
            assertEquals(0, engine.disposeCalls)
            assertEquals(true, engine.engineState.isScanning)
            assertEquals(true, engine.engineState.isAdvertising)
            coordinator.dispose()
            assertEquals(1, SelfProofRecordStore(proofFile).records.size)
        } finally {
            coordinator.dispose()
        }
    }
}
