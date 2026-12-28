package org.levarac.beid.ui.screens

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextLayoutResult
import kotlin.test.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.levarac.beid.sensing.ScanEventSession
import org.levarac.beid.sensing.ScanSessionMetrics
import org.levarac.beid.ui.theme.BeidAppTheme
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Native graphics, because the event name must be measured in its real font. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rUS-w360dp-h740dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SensingStopConfirmScreenTest {
    @get:Rule val compose = createComposeRule()

    @Test fun theEventNameBreaksBetweenWords() =
        assertEquals(listOf("Community", "meetup"), linesOf("Community meetup"))

    @Test fun aLongWordInTheEventNameStaysWhole() =
        assertEquals(listOf("Programming"), linesOf("Programming"))

    private fun linesOf(name: String): List<String> {
        compose.setContent {
            BeidAppTheme {
                SensingStopConfirmScreen(
                    event = ScanEventSession(eventCode = "ABC123", eventName = name),
                    metrics = ScanSessionMetrics(),
                    onStop = {},
                    onKeepSensing = {},
                )
            }
        }
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(name).fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult].action!!(layouts)
        val layout = layouts.single()
        return (0 until layout.lineCount).map { name.substring(layout.getLineStart(it), layout.getLineEnd(it)).trim() }
    }
}
