package org.levarac.beid.navigation

import android.bluetooth.BluetoothAdapter
import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import kotlin.test.assertEquals
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.levarac.beid.onboarding.OnboardingPreferences
import org.levarac.beid.persistence.ProofRecordStore
import org.levarac.beid.sensing.EventJoinUiState
import org.levarac.beid.shared.event.SuggestedEvents
import org.levarac.beid.shared.event.suggestedEventsFromJson
import org.levarac.beid.ui.screens.BluetoothPermissionScreenTestTags
import org.levarac.beid.ui.screens.EventJoinScreenTestTags
import org.levarac.beid.ui.screens.EventJoinViewModel
import org.levarac.beid.ui.screens.FakeEventJoinSession
import org.levarac.beid.ui.screens.ManualEventCodeScreen
import org.levarac.beid.ui.screens.NowScreenTestTags
import org.levarac.beid.ui.screens.WelcomeScreenTestTags
import org.levarac.beid.ui.theme.BeidAppTheme
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PracticeEventTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @get:Rule val folder = TemporaryFolder()

    private val session = FakeEventJoinSession()
    private val events = suggestedEventsFromJson(
        """{"version":1,"events":[{"code":"SAMPLE-ONE","startsAt":1000,"endsAt":2000}]}""",
    )

    private fun explanation() = compose.onNodeWithText(
        "Don't have a code? Try beid with two or more devices nearby. Tap this button on each one.",
    )
    private fun practice() = compose.onNodeWithText("Join a practice event")

    @Test fun theReadBelongsToOneOpeningAcrossActivityRecreationAndBackCancelsIt() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        OnboardingPreferences(context).hasCompletedOnboarding = false
        shadowOf(BluetoothAdapter.getDefaultAdapter()).setEnabled(true)
        val store = ProofRecordStore(folder.root.resolve("records.json"))
        var reads = 0
        var cancellations = 0
        val read: suspend () -> SuggestedEvents = {
            reads++
            if (reads == 1) {
                try {
                    awaitCancellation()
                } finally {
                    cancellations++
                }
            }
            suggestedEventsFromJson("""{"version":1,"events":[{"code":"NEW","startsAt":0,"endsAt":4102444800}]}""")
        }
        fun attach() {
            compose.activityRule.scenario.onActivity { activity ->
                activity.setContentView(ComposeView(activity).apply {
                    setContent {
                        BeidAppTheme {
                            AppNavHost(
                                session, store, loadSuggestedEvents = read,
                                clockPreflight = { rememberUnansweredClockPreflight() },
                            )
                        }
                    }
                })
            }
            compose.waitForIdle()
        }
        attach()
        compose.onNodeWithTag(WelcomeScreenTestTags.GET_STARTED_BUTTON).performClick()
        compose.onNodeWithTag(BluetoothPermissionScreenTestTags.CONTINUE_BUTTON).performClick()
        val enter = compose.onNodeWithTag(NowScreenTestTags.ENTER_CODE)
        enter.assertExists()
        assertEquals(0, reads)

        enter.performScrollTo().performClick()
        practice().assertDoesNotExist()
        assertEquals(1, reads)
        compose.activityRule.scenario.recreate()
        attach()
        compose.onNode(hasSetTextAction()).assertExists()
        assertEquals(1, reads)
        assertEquals(0, cancellations)

        compose.onNodeWithTag(EventJoinScreenTestTags.MANUAL_BACK_BUTTON).performClick()
        enter.assertExists()
        assertEquals(1, cancellations)
        enter.performScrollTo().performClick()
        practice().performScrollTo().performClick()
        assertEquals(2, reads)
        assertEquals(listOf("new"), session.joins)
    }

    @Test fun aLateAnswerAndAnExpiredTapBothKeepTheTypedCode() {
        val answer = CompletableDeferred<SuggestedEvents>()
        var now = 1999L
        val model = EventJoinViewModel(session, loadSuggestedEvents = { answer.await() }, epochSeconds = { now })
        compose.setContent { BeidAppTheme { ManualEventCodeScreen(model) } }
        val field = compose.onNode(hasSetTextAction())
        field.performTextInput("TYPED-")
        practice().assertDoesNotExist()
        explanation().assertDoesNotExist()
        val top = field.fetchSemanticsNode().boundsInRoot.top
        compose.runOnIdle { answer.complete(events) }
        explanation().assertExists()
        field.assertTextContains("TYPED-")
        assertEquals(top, field.fetchSemanticsNode().boundsInRoot.top)

        now = 2000L
        practice().performScrollTo().performClick()
        practice().assertDoesNotExist()
        explanation().assertDoesNotExist()
        compose.onNodeWithTag(EventJoinScreenTestTags.FIELD_ERROR).assertDoesNotExist()
        assertEquals(emptyList(), session.joins)
        field.assertTextContains("TYPED-")
        compose.onNodeWithText("Join event").performScrollTo().performClick()
        assertEquals(listOf("typed-"), session.joins)
    }

    @Test
    @Config(qualifiers = "en-rUS-w360dp-h640dp")
    fun bothActionsAndTheExplanationAreReachableAtTwiceTheTextSize() {
        RuntimeEnvironment.setFontScale(2f)
        compose.activityRule.scenario.recreate()
        val model = EventJoinViewModel(session, loadSuggestedEvents = { events }, epochSeconds = { 1500L })
        compose.setContent { BeidAppTheme { ManualEventCodeScreen(model) } }
        explanation().performScrollTo().assertIsDisplayed()
        val join = compose.onNodeWithText("Join event")
        join.performScrollTo().assertIsDisplayed().assertIsEnabled()
        assertEquals(emptyList(), session.joins)
        practice().performScrollTo().assertIsDisplayed().performClick()
        assertEquals(listOf("sample-one"), session.joins)
        compose.runOnIdle { session.emit(EventJoinUiState.VerifyingRegistry) }
        practice().assertIsNotEnabled()
        join.assertIsNotEnabled()
    }
}
