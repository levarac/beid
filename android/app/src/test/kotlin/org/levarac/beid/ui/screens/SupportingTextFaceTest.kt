package org.levarac.beid.ui.screens

import android.content.Context
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontListFontFamily
import androidx.compose.ui.text.font.ResourceFont
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.test.core.app.ApplicationProvider
import java.time.Instant
import java.util.UUID
import kotlin.test.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.levarac.beid.R
import org.levarac.beid.persistence.ProofRecord
import org.levarac.beid.shared.aggregation.addAggregationObservation
import org.levarac.beid.shared.aggregation.aggregateObservationsForSession
import org.levarac.beid.shared.aggregation.createAggregationObservationInput
import org.levarac.beid.ui.theme.BeidAppTheme
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The face each supporting line actually renders in, read from its laid-out
 * text. Prose matches iOS's `Library.body13` (DM Sans 13); identifiers match
 * iOS's mono value styles (DM Mono), and Account's version footer matches
 * iOS's `Library.labelMono9` (DM Mono 9, 6% tracking). Expected faces are bundled-font
 * resources, never production style constants, so a regressed mapping in
 * Type.kt or at a call site turns a test red.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SupportingTextFaceTest {
    @get:Rule
    val composeTestRule = createComposeRule()

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private val dmSans = setOf(R.font.dm_sans_regular, R.font.dm_sans_bold)
    private val dmMono = setOf(R.font.dm_mono_medium)

    private fun SemanticsNodeInteraction.renderedStyle(): TextStyle {
        val results = mutableListOf<TextLayoutResult>()
        val action = fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action
        checkNotNull(action).invoke(results)
        return results.single().layoutInput.style
    }

    private fun TextStyle.faces(): Set<Int> =
        (fontFamily as FontListFontFamily).fonts.map { (it as ResourceFont).resId }.toSet()

    private fun assertBody13(name: String, node: SemanticsNodeInteraction) {
        val style = node.renderedStyle()
        assertEquals(dmSans, style.faces(), "$name face")
        assertEquals(13.sp, style.fontSize, "$name size")
    }

    private fun assertMono13(name: String, node: SemanticsNodeInteraction) {
        val style = node.renderedStyle()
        assertEquals(dmMono, style.faces(), "$name face")
        assertEquals(13.sp, style.fontSize, "$name size")
    }

    private fun assertLabelMono9(name: String, node: SemanticsNodeInteraction) {
        val style = node.renderedStyle()
        assertEquals(dmMono, style.faces(), "$name face")
        assertEquals(9.sp, style.fontSize, "$name size")
        assertEquals(0.06.em, style.letterSpacing, "$name tracking")
    }

    @Test
    fun accountProseIsDmSansAndTheVersionLineIsDmMono9() {
        composeTestRule.setContent {
            BeidAppTheme {
                AccountScreen(isBluetoothOn = true)
            }
        }

        assertBody13("relay note", composeTestRule.onNodeWithTag(AccountScreenTestTags.RELAY_NOTE))
        assertBody13(
            "support description",
            composeTestRule.onNodeWithText(context.getString(R.string.account_support_description)),
        )
        assertLabelMono9("version line", composeTestRule.onNodeWithTag(AccountScreenTestTags.VERSION_TEXT))
    }

    @Test
    fun recordDetailEventIdIsDmMonoAndWindowLinesAreDmSans() {
        val input = createAggregationObservationInput()
        addAggregationObservation(input, 7L, "peer-7", "device-7", false)
        val aggregate = aggregateObservationsForSession(input, windowsPerBand = 1)
        val record = ProofRecord(
            id = UUID.randomUUID(),
            eventCode = "ETHTOKYO2026",
            createdAt = Instant.parse("2026-01-01T00:00:00Z"),
            peersVerified = 1,
            hasSelfProof = false,
            hasBinding = false,
            eventName = "ETHTokyo",
            eventIdHex = "00112233445566778899aabbccddeeff",
        )
        composeTestRule.setContent {
            BeidAppTheme { RecordDetailScreen(record = record, aggregate = aggregate) }
        }

        assertMono13("event ID", composeTestRule.onNodeWithText("00112233445566778899aabbccddeeff"))
        assertBody13("window line", composeTestRule.onNodeWithText("7: 1"))
    }
}
