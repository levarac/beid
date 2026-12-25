package org.levarac.beid.ui.designsystem

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test
import org.levarac.beid.ui.designsystem.NowStateCardStyle.Border
import org.levarac.beid.ui.designsystem.NowStateCardStyle.Fill
import org.levarac.beid.ui.theme.BeidColors

/**
 * Pins the per-state card treatment decided in beid#916 (DESIGN.md "Now
 * guidance exception"). Port of iOS `NowStateCardStyleTests`. Expected values
 * are literals from the decision, never read back from [NowStateCardStyle].
 */
class NowStateCardStyleTest {
    private val ink = "#0B0B0F"
    private val sub = "#6E6E78"
    private val bg = "#FFFFFF"
    private val onInkSub = "#8E8E96"

    private data class Row(val state: NowStateCard, val fill: Fill, val border: Border)

    private val expected = listOf(
        Row(NowStateCard.Listening, Fill.None, Border.Dashed),
        Row(NowStateCard.FoundOrJoining, Fill.None, Border.Ink),
        Row(NowStateCard.Sensing, Fill.Ink, Border.None),
        Row(NowStateCard.SignalLost, Fill.Amber, Border.None),
        Row(NowStateCard.NotFoundYet, Fill.Amber, Border.None),
        Row(NowStateCard.Sealed, Fill.Green, Border.None),
    )

    @Test
    fun tableCoversEverySixStatesOnce() {
        assertEquals(6, NowStateCard.entries.size)
        assertEquals(6, expected.size)
        for (state in NowStateCard.entries) {
            assertEquals(1, expected.count { it.state == state }, "$state")
        }
    }

    @Test
    fun everyStateHasTheDecidedFillAndBorder() {
        for (row in expected) {
            assertEquals(row.fill, row.state.style.fill, "${row.state} fill")
            assertEquals(row.border, row.state.style.border, "${row.state} border")
        }
    }

    @Test
    fun semanticFillsUseTheLibraryColorsExactly() {
        val hexByFill = listOf(
            Fill.Ink to ink, Fill.Amber to "#FF9F0A", Fill.Green to "#30D158",
        )
        for ((fill, hex) in hexByFill) {
            assertEquals(hex, NowStateCardStyle(fill, Border.None).fillColor(BeidColors)?.let(::hex), "$fill")
        }
        assertNull(NowStateCardStyle(Fill.None, Border.None).fillColor(BeidColors))
    }

    @Test
    fun textAndSymbolsOnSemanticFillsAreInkNeverSubOrBg() {
        for (row in expected.filter { it.fill in setOf(Fill.Amber, Fill.Green) }) {
            val foreground = hex(row.state.style.foreground(BeidColors))
            val secondary = hex(row.state.style.secondary(BeidColors))
            assertEquals(ink, foreground, "${row.state} foreground")
            assertEquals(ink, secondary, "${row.state} secondary")
            assertNotEquals(sub, secondary, "${row.state} must not use sub")
            assertNotEquals(bg, foreground, "${row.state} must not use bg")
        }
    }

    @Test
    fun plainAndInkCardsKeepTheirShippedTextColors() {
        for (state in listOf(NowStateCard.Listening, NowStateCard.FoundOrJoining)) {
            assertEquals(ink, hex(state.style.foreground(BeidColors)), "$state")
            assertEquals(sub, hex(state.style.secondary(BeidColors)), "$state")
        }
        assertEquals(bg, hex(NowStateCard.Sensing.style.foreground(BeidColors)))
        assertEquals(onInkSub, hex(NowStateCard.Sensing.style.secondary(BeidColors)))
    }

    /**
     * Every text color a card uses must clear AA (4.5:1) on that card's own
     * ground: its fill, or the white page when the card has no fill.
     */
    @Test
    fun everyStateTextClearsAAOnItsOwnGround() {
        for (state in NowStateCard.entries) {
            val style = state.style
            val ground = style.fillColor(BeidColors) ?: BeidColors.surfaceCanvas
            val foreground = contrast(style.foreground(BeidColors), ground)
            val secondary = contrast(style.secondary(BeidColors), ground)
            assertTrue(foreground >= 4.5, "$state foreground is $foreground:1")
            assertTrue(secondary >= 4.5, "$state secondary is $secondary:1")
        }
    }

    // WCAG 2.x contrast on 8-bit sRGB, written out here so a contrast claim
    // never reads its ratio from the code under test.

    private fun hex(color: Color): String = "#%06X".format(color.toArgb() and 0xFFFFFF)

    private fun luminance(color: Color): Double {
        fun linear(channel: Int): Double {
            val v = channel / 255.0
            return if (v <= 0.04045) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
        }
        val argb = color.toArgb()
        return 0.2126 * linear(argb shr 16 and 0xFF) + 0.7152 * linear(argb shr 8 and 0xFF) +
            0.0722 * linear(argb and 0xFF)
    }

    private fun contrast(a: Color, b: Color): Double {
        val (la, lb) = luminance(a) to luminance(b)
        return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)
    }
}
