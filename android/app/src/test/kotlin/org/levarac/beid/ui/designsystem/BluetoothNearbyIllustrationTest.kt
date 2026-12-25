package org.levarac.beid.ui.designsystem

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import kotlin.test.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.levarac.beid.ui.theme.BeidAppTheme
import org.levarac.beid.ui.theme.BeidColorScheme
import org.levarac.beid.ui.theme.BeidTheme
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The state mark between the two devices (iOS `BluetoothNearbyIllustration`):
 * `statusOff` when Bluetooth is off, `textPrimary` otherwise.
 *
 * The mark is decorative, so it has no semantics to read a tint from; its
 * colour is sampled from a NATIVE render instead, drawn onto a Canvas as
 * `NowBluetoothOffNoticeTest` does. The sample is the illustration's centre,
 * which is the mark's centre: the row centres its three children, the two
 * devices are the same width, and the row is as tall as the tallest child,
 * centred vertically. At that point the off mark's two 2dp diagonals cross
 * and the on mark has its filled 6dp dot, so the pixel is solid fill, never
 * an antialiased edge.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BluetoothNearbyIllustrationTest {
    @get:Rule
    val composeTestRule = createAndroidComposeRule<ComponentActivity>()

    private fun markCentreColor(isOff: Boolean): Pair<Int, BeidColorScheme> {
        lateinit var colors: BeidColorScheme
        composeTestRule.setContent {
            BeidAppTheme {
                colors = BeidTheme.colors
                BluetoothNearbyIllustration(isOff = isOff)
            }
        }
        composeTestRule.waitForIdle()
        val centre = composeTestRule.onNodeWithTag(BluetoothOnboardingTestTags.ILLUSTRATION)
            .fetchSemanticsNode().boundsInRoot.center
        val composition = composeTestRule.activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0)
        val render = composeTestRule.runOnIdle {
            Bitmap.createBitmap(composition.width, composition.height, Bitmap.Config.ARGB_8888).also {
                composition.draw(Canvas(it))
            }
        }
        return render.getPixel(centre.x.toInt(), centre.y.toInt()) to colors
    }

    @Test
    fun theOffMarkIsStatusOff() {
        val (pixel, colors) = markCentreColor(isOff = true)
        assertEquals(colors.statusOff.toArgb(), pixel, "off mark centre")
    }

    @Test
    fun theSignalMarkIsTextPrimary() {
        val (pixel, colors) = markCentreColor(isOff = false)
        assertEquals(colors.textPrimary.toArgb(), pixel, "signal mark centre")
    }
}
