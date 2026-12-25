package org.levarac.beid.ui.screens

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import java.io.File
import org.junit.Assume.assumeTrue
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.levarac.beid.ui.theme.BeidAppTheme
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Opt-in review renders of the first-run screens, About sensing and
 * Account with Bluetooth off, following
 * `CollectionHomeScreenshotTest`'s opt-in pattern. Pass
 * -Dbeid.screenshots.dir=<absolute-directory> to the TEST JVM (for example
 * through JAVA_TOOL_OPTIONS). PNGs are evidence, never repository assets.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rUS-w411dp-h891dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OnboardingScreenshotTest {
    @get:Rule val composeTestRule = createAndroidComposeRule<ComponentActivity>()
    private lateinit var screenshotView: ComposeView

    companion object {
        @JvmStatic @BeforeClass fun requireOptIn() {
            assumeTrue("Review screenshots are opt-in", !System.getProperty("beid.screenshots.dir").isNullOrBlank())
        }
    }

    private fun render(content: @Composable () -> Unit) {
        composeTestRule.runOnUiThread {
            screenshotView = ComposeView(composeTestRule.activity)
            composeTestRule.activity.setContentView(screenshotView)
            screenshotView.setContent { BeidAppTheme { content() } }
        }
    }

    private fun capture(name: String) {
        composeTestRule.waitForIdle()
        val bitmap = composeTestRule.runOnIdle {
            check(screenshotView.isAttachedToWindow)
            check(screenshotView.width > 0 && screenshotView.height > 0)
            Bitmap.createBitmap(screenshotView.width, screenshotView.height, Bitmap.Config.ARGB_8888).also {
                screenshotView.draw(Canvas(it))
            }
        }
        val firstPixel = bitmap.getPixel(0, 0)
        check((0 until bitmap.height).any { y ->
            (0 until bitmap.width).any { x -> bitmap.getPixel(x, y) != firstPixel }
        }) { "Screenshot must not be blank or a single color" }
        val directory = File(requireNotNull(System.getProperty("beid.screenshots.dir")))
        check(directory.isAbsolute) { "Screenshot directory must be absolute" }
        check(directory.isDirectory || directory.mkdirs())
        File(directory, "$name.png").outputStream().use {
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
        println("Screenshot: $name.png ${bitmap.width}x${bitmap.height}")
    }

    @Test fun welcome() {
        render { WelcomeScreen(onGetStarted = {}) }
        capture("welcome")
    }

    @Test fun bluetoothPermission() {
        render { BluetoothPermissionScreen(onContinue = {}) }
        capture("bluetooth-permission")
    }

    @Test fun bluetoothOff() {
        render { BluetoothOffScreen(onCheckAgain = {}, onOpenSettings = {}) }
        capture("bluetooth-off")
    }

    @Test fun bluetoothDenied() {
        render { BluetoothDeniedScreen(onOpenSettings = {}) }
        capture("bluetooth-denied")
    }

    @Test fun aboutSensing() {
        // Today's main cannot send (#1230), so the render shows that line.
        render { AboutSensingScreen(sendingState = AboutSensingSendingState.Unavailable) }
        capture("about-sensing")
    }

    @Test fun accountBluetoothOff() {
        render { AccountScreen(isBluetoothOn = false) }
        capture("account-bluetooth-off")
    }
}
