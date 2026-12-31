package org.levarac.beid.ui.screens

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.levarac.beid.shared.nowstate.NowStateKind
import org.levarac.beid.ui.theme.BeidAppTheme
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The brightest pixel of the RECORD CREATED row, [afterMillis] after the Record was stored. White is fully drawn. */
private fun androidx.compose.ui.test.junit4.AndroidComposeTestRule<*, ComponentActivity>.rowBrightness(
    afterMillis: Long,
    initiallyCreated: Boolean = false,
): Int {
    var created by mutableStateOf(initiallyCreated)
    setContent { BeidAppTheme { SampleLive(NowStateKind.RECORDING, {}, recordCreated = created) } }
    waitForIdle()
    assertEquals(
        if (initiallyCreated) 1 else 0,
        onAllNodesWithTag(NowStateTestTags.RECORD_CREATED).fetchSemanticsNodes().size,
    )
    mainClock.autoAdvance = false
    runOnUiThread { Snapshot.withMutableSnapshot { created = true } }
    mainClock.advanceTimeBy(afterMillis)
    val row = onNodeWithTag(NowStateTestTags.RECORD_CREATED).fetchSemanticsNode().boundsInRoot
    val composition = activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0)
    return runOnUiThread<Int> {
        val bitmap = Bitmap.createBitmap(composition.width, composition.height, Bitmap.Config.ARGB_8888)
        composition.draw(Canvas(bitmap))
        (row.top.toInt() until row.bottom.toInt()).maxOf { y ->
            (row.left.toInt() until row.right.toInt()).maxOf { x -> Color.green(bitmap.getPixel(x, y)) }
        }
    }
}

/** With animations on, the row fades in once; DESIGN.md allows nothing else to move. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NowStateRecordCreatedMotionTest {
    @get:Rule
    val composeTestRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun theRowIsPartlyDrawnSoonAfterTheRecordIsStored() {
        val brightness = composeTestRule.rowBrightness(afterMillis = 80)
        assertTrue(brightness in 30..230, "mid-fade, not $brightness")
    }

    @Test
    fun theRowIsFullyDrawnWhenTheFadeEnds() =
        assertEquals(255, composeTestRule.rowBrightness(afterMillis = 1_500))

    @Test
    fun aRecordThatAlreadyExistsDoesNotFadeIn() =
        assertEquals(255, composeTestRule.rowBrightness(afterMillis = 0, initiallyCreated = true))
}

/** The system's animations off reach Compose as a [MotionDurationScale] of 0. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NowStateRecordCreatedNoMotionTest {
    @get:Rule
    val composeTestRule = createAndroidComposeRule<ComponentActivity>(
        object : MotionDurationScale {
            override val scaleFactor = 0f
        },
    )

    @Test
    fun theRowIsFullyDrawnAtOnceWhenAnimationsAreOff() =
        assertEquals(255, composeTestRule.rowBrightness(afterMillis = 80))
}
