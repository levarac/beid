package org.levarac.beid.navigation

import androidx.activity.ComponentActivity
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.viewmodel.compose.viewModel
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.levarac.beid.R
import org.levarac.beid.sensing.EventJoinSession
import org.levarac.beid.sensing.EventJoinUiState
import org.levarac.beid.sensing.ReportSending
import org.levarac.beid.sensing.ScanEventSession
import org.levarac.beid.sensing.ScanPhase
import org.levarac.beid.sensing.ScanStopResult
import org.levarac.beid.sensing.SensingRadarPeerSignal
import org.levarac.beid.ui.screens.EventJoinViewModel
import org.levarac.beid.ui.screens.HomeRoute
import org.levarac.beid.ui.screens.SensingDetailsTestTags
import org.levarac.beid.ui.screens.sealedStop
import org.levarac.beid.ui.theme.BeidAppTheme
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A stop screen that comes due while Home is showing, because Sensing details was left with Back before. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HomeStopScreenTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @get:Rule val folder = TemporaryFolder()

    private val recording = EventJoinUiState.Sensing(
        ScanPhase.Recording(ScanEventSession("ABC123", eventName = "Nearby gathering"), peersVerified = 3),
    )
    private val sending by lazy { ReportSending(File(folder.root, "report-sending-allowed-v2"), enabled = true) }

    private fun fixture() = NowGraphFixture(folder.root, recording, sending).apply { storeRecord() }

    private fun NowGraphFixture.stopWithARecord() {
        compose.runOnIdle { fake.stopWith(sealedStop(recordId, "Nearby gathering")) }
        // Home reacts in an effect, and reading a plain counter does not wait for one.
        compose.waitForIdle()
    }

    private fun details() = compose.onNodeWithTag(SensingDetailsTestTags.ROOT)
    private fun question() = compose.onNodeWithText("Send observations?")

    /** Home opens the page of the stop screen. The question about waiting reports waits until it is done. */
    private fun assertHomeOpensTheStopScreen(
        result: (NowGraphFixture) -> ScanStopResult,
        title: String,
        action: String,
        nowHeadline: String,
    ) {
        val app = fixture()
        compose.setContent {
            BeidAppTheme { AppNavHost(app.session, app.store, clockPreflight = { rememberUnansweredClockPreflight() }) }
        }
        compose.onNodeWithText(app.context.getString(R.string.now_state_open_details)).performScrollTo().performClick()
        compose.onNodeWithTag(SensingDetailsTestTags.BACK).performClick()
        compose.runOnIdle { sending.reportWaits() }
        question().assertDoesNotExist()

        compose.runOnIdle { app.fake.stopWith(result(app)) }

        details().assertIsDisplayed()
        compose.onAllNodes(hasText(title) and isHeading()).onFirst().assertIsDisplayed()
        question().assertDoesNotExist()
        assertEquals(0, app.fake.finishStopScreenCalls)
        assertTrue(sending.choice.value.isAsking, "hiding the question must not answer it")

        compose.onNodeWithText(action).performClick()

        details().assertDoesNotExist()
        assertTrue(app.fake.finishStopScreenCalls > 0)
        compose.onNodeWithText(nowHeadline, useUnmergedTree = true).assertExists()
        question().assertIsDisplayed()
    }

    @Test fun homeOpensRecordSavedThatComesAfterBackAndAsksAboutWaitingReportsAfterwards() =
        assertHomeOpensTheStopScreen({ sealedStop(it.recordId, "Nearby gathering") }, "Record saved", "Done", "You're done.")

    @Test fun homeOpensRecordNotSavedThatComesAfterBackAndAsksAboutWaitingReportsAfterwards() =
        assertHomeOpensTheStopScreen(
            { ScanStopResult.NoRecordSaved("Nearby gathering") }, "Record not saved", "Back to Now", "Sensing stopped",
        )

    /**
     * The session ends while the page slides in and Home is still composed. Home
     * and every page follow [EventJoinSession.radarPeers], so a second page would be a third follower.
     */
    @Test fun aStopWhileDetailsOpenDoesNotPushThePageTwice() {
        val app = fixture()
        val peers = MutableStateFlow<List<SensingRadarPeerSignal>>(emptyList())
        val session = object : EventJoinSession by app.session {
            override val radarPeers = peers
        }
        compose.setContent {
            BeidAppTheme { AppNavHost(session, app.store, clockPreflight = { rememberUnansweredClockPreflight() }) }
        }
        val openDetails = compose.onNodeWithText(app.context.getString(R.string.now_state_open_details)).performScrollTo()
        compose.mainClock.autoAdvance = false
        openDetails.performClick()
        compose.mainClock.advanceTimeBy(100)
        assertEquals(2, peers.subscriptionCount.value, "Home and the page are both composed")
        app.fake.stopWith(sealedStop(app.recordId, "Nearby gathering"))
        val followers = List(60) {
            compose.mainClock.advanceTimeByFrame()
            peers.subscriptionCount.value
        }
        assertTrue(followers.all { it <= 2 }, "$followers")
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        details().assertIsDisplayed()
        assertEquals(1, peers.subscriptionCount.value)
        compose.onNodeWithText("Done").performClick()
        details().assertDoesNotExist()
    }

    @Test fun theQuestionAboutWaitingReportsIsNeverComposedWhileAStopScreenIsDue() {
        val app = fixture()
        val stopScreenWasDue = mutableListOf<Boolean>()
        var homeModel: EventJoinViewModel? = null
        compose.setContent {
            BeidAppTheme {
                HomeRoute(
                    session = app.session,
                    proofRecordStore = app.store,
                    selectedTab = HomeTab.Now,
                    onSelectTab = {},
                    onOpenAccount = {},
                    // Sensing details finishes the stop screen that Home opens.
                    onOpenSensingDetails = { homeModel?.finishStopScreen() },
                    onOpenEventCodeEntry = {},
                    onOpenRecord = {},
                    onOpenToday = {},
                    onOpenByEvent = {},
                    clockPreflight = rememberUnansweredClockPreflight(),
                    waitingQuestion = {
                        // Home's own instance: both live in the activity's store.
                        val model: EventJoinViewModel = viewModel()
                        homeModel = model
                        stopScreenWasDue += model.uiState.collectAsState().value.stopScreenPresented
                    },
                )
            }
        }
        compose.waitForIdle()
        val before = stopScreenWasDue.size

        app.stopWithARecord()

        assertTrue(stopScreenWasDue.size > before, "the question has its place again afterwards")
        assertEquals(emptyList(), stopScreenWasDue.filter { it })
    }
}
