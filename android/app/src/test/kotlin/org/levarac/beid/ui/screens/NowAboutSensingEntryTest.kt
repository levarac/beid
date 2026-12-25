package org.levarac.beid.ui.screens

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import kotlin.test.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.levarac.beid.R
import org.levarac.beid.navigation.LocalOpenAboutSensing
import org.levarac.beid.navigation.NowStandbyPresentation
import org.levarac.beid.sensing.NearbyEventCard
import org.levarac.beid.shared.event.HomeStandbyCodeEntryStyle
import org.levarac.beid.ui.theme.BeidAppTheme
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Now's "HOW SENSING WORKS →":
 * drawn uppercase from the sentence-case "How sensing works", which is also
 * its spoken label. It is shown unless code entry is primary or a nearby
 * card can be joined, and it opens About sensing through
 * [LocalOpenAboutSensing].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NowAboutSensingEntryTest {
    @get:Rule
    val composeTestRule = createComposeRule()

    private var opened = 0
    private var cards by mutableStateOf(emptyList<NearbyEventCard>())
    private var standby by mutableStateOf(NowStandbyPresentation(listening = true))

    private fun show(provideEntry: Boolean = true) {
        val entry: (() -> Unit)? = if (provideEntry) { { opened += 1 } } else null
        composeTestRule.setContent {
            BeidAppTheme {
                CompositionLocalProvider(LocalOpenAboutSensing provides entry) {
                    NowContent(
                        state = EventJoinScreenState(nearbyEventCards = cards),
                        standby = standby,
                        bluetoothOff = false,
                        onJoinNearbyEvent = {},
                        onOpenCodeEntry = {},
                        onFixBluetooth = {},
                        onOpenBluetoothSettings = {},
                        onOpenSettings = {},
                        onSimulateSignalLost = {},
                        onResumeSensing = {},
                    )
                }
            }
        }
    }

    private fun control() = composeTestRule.onNodeWithTag(NowScreenTestTags.HOW_SENSING_WORKS)

    @Test
    fun shownWhileListeningWithNothingToJoinAndOpensAboutSensing() {
        show()

        control()
            .performScrollTo()
            // Spoken as words: the label replaces the drawn capitals, which
            // are not exposed as text for TalkBack to spell out.
            .assertContentDescriptionEquals("How sensing works")
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Text))
            .performClick()
        assertEquals(1, opened)
    }

    // DESIGN.md §15 / PM choice 2: the source string is sentence case and the
    // style uppercases it. The production control hides its drawn text from
    // semantics (its label replaces it), so the drawn text is read from the
    // same control drawing the same string resource without a label: what
    // the label adds is only the content description asserted above.
    @Test
    fun theSourceIsSentenceCaseAndTheControlDrawsItUppercase() {
        val source = ApplicationProvider.getApplicationContext<android.content.Context>()
            .getString(R.string.now_how_sensing_works)
        assertEquals("How sensing works", source)
        composeTestRule.setContent {
            BeidAppTheme {
                NowTextControl(label = source, trailingArrow = true, onClick = {}, modifier = Modifier.testTag("drawn"))
            }
        }

        composeTestRule.onNodeWithTag("drawn").assertTextEquals("HOW SENSING WORKS →")
    }

    @Test
    fun visibleAlongsideCompactCodeEntryAndHiddenWhenCodeEntryBecomesPrimary() {
        standby = NowStandbyPresentation(listening = true, codeEntryStyle = HomeStandbyCodeEntryStyle.COMPACT)
        show()
        control().assertExists()
        composeTestRule.onNodeWithTag(NowScreenTestTags.ENTER_CODE).assertExists()

        standby = standby.copy(codeEntryStyle = HomeStandbyCodeEntryStyle.PRIMARY)
        composeTestRule.waitForIdle()

        control().assertDoesNotExist()
        composeTestRule.onNodeWithTag(NowScreenTestTags.ENTER_CODE).assertExists()
    }

    @Test
    fun hiddenWhileACardCanBeJoinedButNotForAnUnverifiedCard() {
        cards = listOf(NearbyEventCard(beaconDisplayName = "Venue", eventCodeHashHex = "aa"))
        show()
        control().assertExists()

        cards = listOf(NearbyEventCard(beaconDisplayName = "Venue", eventIdHex = "0x01", eventCodeHashHex = "aa"))
        composeTestRule.waitForIdle()

        control().assertDoesNotExist()
    }

    @Test
    fun absentOutsideTheNavGraph() {
        show(provideEntry = false)

        control().assertDoesNotExist()
    }
}
