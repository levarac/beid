package org.levarac.beid.ui.screens

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import java.io.File
import org.junit.Assume.assumeTrue
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.levarac.beid.ui.designsystem.captureNode
import org.levarac.beid.ui.theme.BeidAppTheme
import org.levarac.beid.ui.theme.BeidSpacing
import org.levarac.beid.ui.theme.BeidTheme
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Opt-in review PNG of every Now state view, `now-state-<sample>.png`.
 *
 * Same opt-in contract as `designsystem/SigilComponentsScreenshotTest`: pass
 * -Dbeid.screenshots.dir=<absolute-directory> to the TEST JVM through
 * JAVA_TOOL_OPTIONS. Skipped when the property is absent.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NowStateScreenshotTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    companion object {
        @JvmStatic @BeforeClass fun requireOptIn() {
            assumeTrue("Review screenshots are opt-in", !System.getProperty("beid.screenshots.dir").isNullOrBlank())
        }
    }

    private fun shoot(suffix: String, fontScale: Float) {
        val directory = File(requireNotNull(System.getProperty("beid.screenshots.dir")))
        check(directory.isAbsolute) { "Screenshot directory must be absolute" }
        check(directory.isDirectory || directory.mkdirs())
        for (sample in nowStateSamples) {
            val bitmap = compose.captureNode("shot") {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                    BeidAppTheme {
                        Box(
                            Modifier.testTag("shot").fillMaxWidth().background(BeidTheme.colors.surfaceCanvas)
                                .padding(horizontal = BeidSpacing.pageMargin, vertical = BeidSpacing.l),
                        ) { sample.draw {} }
                    }
                }
            }
            val first = bitmap.getPixel(0, 0)
            check((0 until bitmap.height).any { y ->
                (0 until bitmap.width).any { x -> bitmap.getPixel(x, y) != first }
            }) { "Screenshot must not be blank or a single color" }
            val name = "now-state-${sample.name}$suffix.png"
            File(directory, name).outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            println("Screenshot: $name ${bitmap.width}x${bitmap.height}")
        }
    }

    @Test
    @Config(sdk = [34], qualifiers = "w411dp-h1600dp-xhdpi")
    fun everyState() = shoot("", fontScale = 1f)

    @Test
    @Config(sdk = [34], qualifiers = "w320dp-h3200dp-xhdpi")
    fun everyStateAtTwiceTheTextSizeOnANarrowScreen() = shoot("-200pct-320dp", fontScale = 2f)
}
