package org.levarac.beid.navigation

import androidx.activity.ComponentActivity
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.viewmodel.compose.viewModel
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.levarac.beid.R
import org.levarac.beid.sensing.EventJoinUiState
import org.levarac.beid.sensing.ReportSending
import org.levarac.beid.sensing.ScanEventSession
import org.levarac.beid.sensing.ScanPhase
import org.levarac.beid.sensing.ScanStopResult
import org.levarac.beid.ui.screens.EventJoinViewModel
import org.levarac.beid.ui.screens.HomeRoute
import org.levarac.beid.ui.screens.SensingDetailsTestTags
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
        compose.runOnIdle { fake.stopWith(ScanStopResult.Sealed(recordId, "Nearby gathering")) }
        // Home reacts in an effect, and reading a plain counter does not wait for one.
        compose.waitForIdle()
    }

    @Test fun homeFinishesAStopScreenThatComesAfterBackAndThenAsksAboutWaitingReports() {
        val app = fixture()
        compose.setContent {
            BeidAppTheme { AppNavHost(app.session, app.store, clockPreflight = { rememberUnansweredClockPreflight() }) }
        }
        compose.onNodeWithText(app.context.getString(R.string.now_state_open_details)).performScrollTo().performClick()
        compose.onNodeWithTag(SensingDetailsTestTags.BACK).performClick()
        compose.runOnIdle { sending.reportWaits() }
        compose.onNodeWithText("Send observations?").assertDoesNotExist()
        assertEquals(0, app.fake.finishStopScreenCalls)

        app.stopWithARecord()

        assertTrue(app.fake.finishStopScreenCalls > 0)
        compose.onNodeWithTag(SensingDetailsTestTags.ROOT).assertDoesNotExist()
        compose.onNodeWithText("You're done.", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("Send observations?").assertIsDisplayed()
    }

    @Test fun theQuestionAboutWaitingReportsIsNeverComposedWhileAStopScreenIsDue() {
        val app = fixture()
        val stopScreenWasDue = mutableListOf<Boolean>()
        compose.setContent {
            BeidAppTheme {
                HomeRoute(
                    session = app.session,
                    proofRecordStore = app.store,
                    selectedTab = HomeTab.Now,
                    onSelectTab = {},
                    onOpenAccount = {},
                    onOpenSensingDetails = {},
                    onOpenEventCodeEntry = {},
                    onOpenRecord = {},
                    onOpenToday = {},
                    onOpenByEvent = {},
                    clockPreflight = rememberUnansweredClockPreflight(),
                    waitingQuestion = {
                        // Home's own instance: both live in the activity's store.
                        val model: EventJoinViewModel = viewModel()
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
