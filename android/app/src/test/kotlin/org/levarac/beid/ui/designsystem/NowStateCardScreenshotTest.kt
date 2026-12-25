package org.levarac.beid.ui.designsystem

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import java.io.File
import org.junit.Assume.assumeTrue
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.levarac.beid.ui.theme.BeidAppTheme
import org.levarac.beid.ui.theme.BeidFont
import org.levarac.beid.ui.theme.BeidSpacing
import org.levarac.beid.ui.theme.BeidTheme
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Opt-in review PNG of the six Now state cards and the live-session panel.
 *
 * Same opt-in contract as [SigilComponentsScreenshotTest]: pass
 * -Dbeid.screenshots.dir=<absolute-directory> to the TEST JVM through
 * JAVA_TOOL_OPTIONS. Skipped when the property is absent.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h1400dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NowStateCardScreenshotTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    companion object {
        @JvmStatic @BeforeClass fun requireOptIn() {
            assumeTrue("Review screenshots are opt-in", !System.getProperty("beid.screenshots.dir").isNullOrBlank())
        }
    }

    @Composable
    private fun Sample(state: NowStateCard, label: String) {
        // Only the supporting line names a color; the rest take the card's.
        Text(label, style = BeidFont.Library.labelMono11.textStyle)
        Text(state.name, style = BeidFont.Library.title19.textStyle)
        Text(
            "Supporting text",
            style = BeidFont.Library.body13.textStyle,
            color = state.style.secondary(BeidTheme.colors),
        )
    }

    @Test fun everyCardAndThePanel() {
        val bitmap = compose.captureNode("shot") {
            BeidAppTheme {
                Column(
                    Modifier.testTag("shot").fillMaxWidth().background(BeidTheme.colors.surfaceCanvas)
                        .padding(BeidSpacing.pageMargin),
                    verticalArrangement = Arrangement.spacedBy(BeidSpacing.m),
                ) {
                    for (state in NowStateCard.entries) {
                        NowStateCardSurface(state, Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(BeidSpacing.m)) { Sample(state, "CARD") }
                        }
                    }
                    BeidLiveSessionPanel { Sample(NowStateCard.Sensing, "PANEL · DEFAULT") }
                    BeidLiveSessionPanel(state = NowStateCard.SignalLost) {
                        Sample(NowStateCard.SignalLost, "PANEL · SIGNAL LOST")
                    }
                }
            }
        }
        val first = bitmap.getPixel(0, 0)
        check((0 until bitmap.height).any { y -> (0 until bitmap.width).any { x -> bitmap.getPixel(x, y) != first } }) {
            "Screenshot must not be blank or a single color"
        }
        val directory = File(requireNotNull(System.getProperty("beid.screenshots.dir")))
        check(directory.isAbsolute) { "Screenshot directory must be absolute" }
        check(directory.isDirectory || directory.mkdirs())
        File(directory, "now-state-cards.png").outputStream().use {
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
        println("Screenshot: now-state-cards.png ${bitmap.width}x${bitmap.height}")
    }
}
