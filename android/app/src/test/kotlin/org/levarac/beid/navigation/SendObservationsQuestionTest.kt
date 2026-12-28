package org.levarac.beid.navigation

import android.bluetooth.BluetoothAdapter
import android.content.Context
import androidx.activity.ComponentActivity
import androidx.activity.ComponentDialog
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.time.Instant
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.levarac.beid.onboarding.OnboardingPreferences
import org.levarac.beid.persistence.ProofRecord
import org.levarac.beid.persistence.ProofRecordStore
import org.levarac.beid.sensing.BluetoothPermissionState
import org.levarac.beid.sensing.EventJoinUiState
import org.levarac.beid.sensing.NearbyEventCard
import org.levarac.beid.sensing.ReportSending
import org.levarac.beid.sensing.ScanPhase
import org.levarac.beid.shared.event.EventJoinFailureReason
import org.levarac.beid.ui.screens.AboutSensingScreenTestTags
import org.levarac.beid.ui.screens.BluetoothDeniedScreenTestTags
import org.levarac.beid.ui.screens.BluetoothOffScreenTestTags
import org.levarac.beid.ui.screens.BluetoothPermissionScreenTestTags
import org.levarac.beid.ui.screens.EventJoinScreenTestTags
import org.levarac.beid.ui.screens.FakeEventJoinSession
import org.levarac.beid.ui.screens.HomeScreenTestTags
import org.levarac.beid.ui.screens.NowScreenTestTags
import org.levarac.beid.ui.screens.RecordsHomeScreenTestTags
import org.levarac.beid.ui.screens.RecordsScreenTestTags
import org.levarac.beid.ui.screens.SendObservationsTestTags
import org.levarac.beid.ui.screens.WelcomeScreenTestTags
import org.levarac.beid.ui.theme.BeidAppTheme
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

/**
 * beid#951: when the production graph asks "Send observations?", before a join
 * and for reports that already wait, and what each way out answers.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SendObservationsQuestionTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @get:Rule val folder = TemporaryFolder()

    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val sending by lazy { ReportSending(File(folder.root, "report-sending-allowed-v2"), enabled = true) }
    private val session by lazy {
        FakeEventJoinSession(
            nearbyEventCards = listOf(NearbyEventCard("Meetup", eventIdHex = "0xaa", eventCodeHashHex = "aa")),
            reportSending = sending,
        )
    }
    private val records by lazy { ProofRecordStore(File(folder.root, "records.json")) }

    @Before fun prepare() {
        OnboardingPreferences(context).hasCompletedOnboarding = true
        shadowOf(BluetoothAdapter.getDefaultAdapter()).setEnabled(true)
    }

    private fun launch(session: FakeEventJoinSession = this.session) {
        compose.activityRule.scenario.onActivity { activity ->
            activity.setContentView(
                ComposeView(activity).apply {
                    setContent {
                        BeidAppTheme {
                            AppNavHost(session, records, clockPreflight = { rememberUnansweredClockPreflight() })
                        }
                    }
                },
            )
        }
        compose.waitForIdle()
    }

    private fun tap(tag: String) {
        compose.onNodeWithTag(tag).performClick()
        compose.waitForIdle()
    }

    private fun tapJoin() {
        compose.onNodeWithTag(EventJoinScreenTestTags.nearbyEventJoin("aa")).performScrollTo().performClick()
        compose.waitForIdle()
    }

    private fun answer(text: String) {
        compose.onNodeWithText(text).performClick()
        compose.waitForIdle()
    }

    private fun backInTheQuestion() {
        compose.runOnUiThread { (ShadowDialog.getLatestDialog() as ComponentDialog).onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
    }

    private fun back() {
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
    }

    private fun aReportWaits() {
        sending.reportWaits()
        compose.waitForIdle()
    }

    /** `onNodeWithText` also fails when there are two questions. */
    private fun assertAsks(joining: Boolean) {
        compose.onNodeWithText(QUESTION).assertIsDisplayed()
        val line = compose.onNodeWithText("You can join either way.")
        if (joining) line.assertIsDisplayed() else line.assertDoesNotExist()
    }

    private fun assertAsksNothing() = compose.onNodeWithText(QUESTION).assertDoesNotExist()

    private fun assertHiddenWithoutAnAnswer() {
        assertAsksNothing()
        assertTrue(sending.choice.value.isAsking, "hiding the question must not answer it")
    }

    // Before a join

    @Test fun joinOnNowAsksAndNotNowJoins() {
        launch()
        tapJoin()
        assertAsks(joining = true)
        assertEquals(emptyList(), session.joins)

        answer("Not now")

        assertAsksNothing()
        assertEquals(listOf("aa"), session.joins)
        assertFalse(sending.choice.value.isAllowed)
    }

    @Test fun backIsNotNow() {
        launch()
        tapJoin()

        backInTheQuestion()

        assertAsksNothing()
        assertEquals(listOf("aa"), session.joins)
        assertFalse(sending.choice.value.isAllowed)
        compose.onNodeWithTag(HomeScreenTestTags.ROOT).assertIsDisplayed()
    }

    @Test fun joinWithACodeAsksAndAllowJoinsWithThePermission() {
        launch()
        openCodeEntry()
        compose.onNode(hasSetTextAction()).performTextInput("ABC")
        tap(EventJoinScreenTestTags.SUBMIT_BUTTON)
        assertAsks(joining = true)
        assertEquals(emptyList(), session.joins)

        answer("Allow sending")

        assertAsksNothing()
        assertEquals(listOf("abc"), session.joins)
        assertTrue(sending.choice.value.isAllowed)
    }

    @Test fun afterARotationTheQuestionReturnsAndTheJoinIsKept() {
        launch()
        tapJoin()

        compose.activityRule.scenario.recreate()
        launch()
        assertAsks(joining = true)
        assertEquals(emptyList(), session.joins)
        answer("Not now")

        assertEquals(listOf("aa"), session.joins)
    }

    @Test fun theQuestionBeforeAJoinTakesThePlaceOfTheOther() {
        launch()
        tapJoin()

        aReportWaits()

        assertAsks(joining = true)
        answer("Not now")
        assertAsksNothing()
        assertEquals(listOf("aa"), session.joins)
    }

    // For reports that already wait

    @Test fun aWaitingReportAsksOnNow() {
        launch()
        assertAsksNothing()
        aReportWaits()
        assertAsks(joining = false)

        answer("Allow sending")

        assertAsksNothing()
        assertTrue(sending.choice.value.isAllowed)
        assertEquals(emptyList(), session.joins)
    }

    @Test fun notNowAndBackEndTheQuestionWithoutThePermission() {
        launch()
        listOf<() -> Unit>({ answer("Not now") }, ::backInTheQuestion).forEach { decline ->
            aReportWaits()
            assertAsks(joining = false)
            decline()
            assertAsksNothing()
            assertFalse(sending.choice.value.isAsking)
            assertFalse(sending.choice.value.isAllowed)
        }
    }

    @Test fun afterAYesThatCannotBeStoredNotNowStillAnswers() = declinesAfterAYesThatCannotBeStored { answer("Not now") }

    @Test fun afterAYesThatCannotBeStoredBackStillAnswers() = declinesAfterAYesThatCannotBeStored(::backInTheQuestion)

    private fun declinesAfterAYesThatCannotBeStored(decline: () -> Unit) {
        launch()
        aReportWaits()
        // Only now: ReportSending takes a file that is there at its start for the permission.
        val permission = File(folder.root, "report-sending-allowed-v2")
        check(permission.mkdir())
        permission.resolve("keep").writeText("block atomic replacement")

        answer("Allow sending")
        assertAsks(joining = false)
        assertFalse(sending.choice.value.isAllowed)

        decline()
        assertAsksNothing()
        assertFalse(sending.choice.value.isAsking)
        assertFalse(sending.choice.value.isAllowed)
    }

    @Test fun nothingAsksWhileTheAppIsNotInFront() {
        launch()
        aReportWaits()
        // Not through the nodes: the rule finds none in an activity that is not resumed.
        val question = ShadowDialog.getLatestDialog()
        assertTrue(question.isShowing)
        compose.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        compose.waitForIdle()
        assertFalse(question.isShowing)
        assertTrue(sending.choice.value.isAsking, "hiding the question must not answer it")

        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        compose.waitForIdle()
        assertAsks(joining = false)
    }

    @Test fun nothingAsksWhileAJoinRunsOrASessionSenses() {
        launch()
        aReportWaits()
        listOf(
            EventJoinUiState.RequestingPermission,
            EventJoinUiState.VerifyingRegistry,
            EventJoinUiState.Sensing(ScanPhase.Sensing),
        ).forEach { busy ->
            session.emit(busy)
            compose.waitForIdle()
            assertHiddenWithoutAnAnswer()
            session.emit(EventJoinUiState.JoinFailed(EventJoinFailureReason.UNKNOWN))
            compose.waitForIdle()
            assertAsks(joining = false)
        }
    }

    @Test fun nothingAsksBeforeOnboardingEnds() {
        OnboardingPreferences(context).hasCompletedOnboarding = false
        shadowOf(BluetoothAdapter.getDefaultAdapter()).setEnabled(false)
        launch()
        aReportWaits()
        compose.onNodeWithTag(WelcomeScreenTestTags.GET_STARTED_BUTTON).assertExists()
        assertHiddenWithoutAnAnswer()

        tap(WelcomeScreenTestTags.GET_STARTED_BUTTON)
        compose.onNodeWithTag(BluetoothPermissionScreenTestTags.CONTINUE_BUTTON).assertExists()
        assertHiddenWithoutAnAnswer()

        tap(BluetoothPermissionScreenTestTags.CONTINUE_BUTTON)
        compose.onNodeWithTag(BluetoothOffScreenTestTags.CHECK_AGAIN_BUTTON).assertExists()
        assertHiddenWithoutAnAnswer()

        shadowOf(BluetoothAdapter.getDefaultAdapter()).setEnabled(true)
        tap(BluetoothOffScreenTestTags.CHECK_AGAIN_BUTTON)
        assertAsks(joining = false)
    }

    @Test fun nothingAsksOverTheGuidanceForADeniedPermission() {
        val denied = FakeEventJoinSession(
            initialBluetoothPermissionState = BluetoothPermissionState.Denied,
            reportSending = sending,
        )
        launch(denied)
        aReportWaits()
        compose.onNodeWithTag(BluetoothDeniedScreenTestTags.OPEN_SETTINGS_BUTTON).assertExists()
        assertHiddenWithoutAnAnswer()
    }

    @Test fun nothingAsksOverAccountAnEventCodeOrAboutSensing() {
        launch()
        val screens = listOf<() -> Unit>(
            { tap(EventJoinScreenTestTags.ACCOUNT_ENTRY) },
            ::openCodeEntry,
            ::openAboutSensing,
        )
        screens.forEach { open ->
            open()
            aReportWaits()
            assertHiddenWithoutAnAnswer()
            back()
            assertAsks(joining = false)
            answer("Not now")
        }
    }

    @Test fun theScreensOfRecordsAsk() {
        val record = ProofRecord(UUID.randomUUID(), "meetup", Instant.parse("2026-10-24T09:30:00Z"), 3, eventName = "Meetup")
        records.add(record)
        launch()
        tap(HomeScreenTestTags.RECORDS_TAB)
        fun opens(tag: String) {
            compose.onNodeWithTag(tag).performScrollTo()
            tap(tag)
            aReportWaits()
            assertAsks(joining = false)
            answer("Not now")
        }
        opens(RecordsHomeScreenTestTags.BY_EVENT_CONTROL)
        opens(RecordsHomeScreenTestTags.byEventRow(record.id))
        opens(RecordsScreenTestTags.recordRow(record.id))
        repeat(3) { back() }
        opens(RecordsHomeScreenTestTags.TODAY_CONTROL)
        back()
        assertAsksNothing()
    }

    // Both questions

    @Test fun bothQuestionsNameEarlierObservationsAndOpenThePrivacyPolicy() {
        launch()
        listOf(::tapJoin to true, ::aReportWaits to false).forEach { (ask, joining) ->
            sending.earlierObservationsExist(false)
            ask()
            assertAsks(joining)
            compose.onNodeWithText(EARLIER, substring = true).assertDoesNotExist()

            sending.earlierObservationsExist(true)
            compose.waitForIdle()
            compose.onNodeWithText(EARLIER, substring = true).assertExists()

            compose.onNodeWithTag(SendObservationsTestTags.PRIVACY_POLICY).performScrollTo()
            tap(SendObservationsTestTags.PRIVACY_POLICY)
            val opened = shadowOf(compose.activity).nextStartedActivity
            assertEquals("https://levarac.org/privacy", opened.dataString)

            compose.onNodeWithText(QUESTION).assertExists()
            answer("Not now")
            sending.sessionEnded()
        }
    }

    // Account and About sensing

    @Test fun accountChangesTheSameChoice() {
        launch()
        tap(EventJoinScreenTestTags.ACCOUNT_ENTRY)
        compose.onNodeWithTag(SendObservationsTestTags.SWITCH).performScrollTo()
        tap(SendObservationsTestTags.SWITCH)
        answer("Allow sending")
        assertTrue(sending.choice.value.isAllowed)

        tap(SendObservationsTestTags.SWITCH)
        assertFalse(sending.choice.value.isAllowed)
    }

    @Test fun aboutSensingFollowsTheChoiceWhileItIsOpen() {
        launch()
        openAboutSensing()
        sendingLine("Sending is off. You can turn it on in Account.")

        sending.answer(allows = true)
        compose.waitForIdle()

        sendingLine("Sending is on.")
    }

    private fun sendingLine(text: String) {
        compose.onNodeWithText(text, useUnmergedTree = true).performScrollTo().assertIsDisplayed()
    }

    /** Now offers both ways only while there is no event to join. */
    private fun withoutCards() {
        session.emitNearbyEventCards(emptyList())
        compose.waitForIdle()
    }

    private fun openCodeEntry() {
        withoutCards()
        compose.onNodeWithTag(NowScreenTestTags.ENTER_CODE).performScrollTo()
        tap(NowScreenTestTags.ENTER_CODE)
        compose.onNodeWithTag(EventJoinScreenTestTags.SUBMIT_BUTTON).assertExists()
    }

    private fun openAboutSensing() {
        withoutCards()
        compose.onNodeWithTag(NowScreenTestTags.HOW_SENSING_WORKS).performScrollTo()
        tap(NowScreenTestTags.HOW_SENSING_WORKS)
        compose.onNodeWithTag(AboutSensingScreenTestTags.SCROLL).assertExists()
    }

    private companion object {
        const val QUESTION = "Send observations?"
        const val EARLIER = "Observations saved by an earlier version of beid stay on this device"
    }
}
