package org.levarac.beid.ui.screens

import android.content.Context
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ApplicationProvider
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.levarac.beid.R
import org.levarac.beid.ui.theme.BeidAppTheme
import org.levarac.beid.ui.theme.BeidOnboarding
import org.levarac.beid.ui.theme.BeidSpacing
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * targetSdk 36 draws edge-to-edge on Android 15+, and the onboarding pages
 * apply [androidx.compose.foundation.layout.WindowInsets.safeDrawing]
 * themselves. Robolectric reports no insets by default, so real window insets
 * are dispatched to the compose view: a top bar, a bottom navigation bar and
 * a side navigation bar (landscape 3-button). For each screen the first line
 * must sit at `max(eyebrowY, top bar)`, the scrolling body must start below
 * the top bar (so scrolled content never passes under it), and the lowest
 * footer control must end [BeidOnboarding.footerBottom] above the navigation
 * bar and clear the side bar by the page margin.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
class OnboardingInsetsTest {
    @get:Rule
    val composeTestRule = createComposeRule()

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private class Screen(
        val content: @Composable () -> Unit,
        val first: (OnboardingInsetsTest) -> SemanticsNodeInteraction,
        val lowestFooterTag: String,
        val fullWidthFooterTag: String = lowestFooterTag,
    )

    private val welcome = Screen(
        content = { WelcomeScreen(onGetStarted = {}, versionName = "1.2.3") },
        first = { it.composeTestRule.onNodeWithTag(WelcomeScreenTestTags.VERSION) },
        lowestFooterTag = WelcomeScreenTestTags.GET_STARTED_BUTTON,
    )
    @Test fun welcomeClearsAStatusBarShorterThanTheAnchor() = assertClears(welcome, top = 24.dp)

    @Test fun welcomeClearsATopInsetTallerThanTheAnchor() = assertClears(welcome, top = 96.dp)

    // Bluetooth permission and off use BluetoothOnboardingLayout (iOS #864):
    // no eyebrow anchor; the scrolling body starts below the top bar and the
    // pinned actions sit DS.Space.s above the navigation bar.
    @Test fun bluetoothPermissionClearsTheSystemBars() = assertBluetoothLayoutClears(
        content = { BluetoothPermissionScreen(onContinue = {}) },
        lowestActionTag = BluetoothPermissionScreenTestTags.CONTINUE_BUTTON,
    )

    @Test fun bluetoothOffClearsTheSystemBars() = assertBluetoothLayoutClears(
        content = { BluetoothOffScreen(onCheckAgain = {}, onOpenSettings = {}) },
        lowestActionTag = BluetoothOffScreenTestTags.OPEN_SETTINGS_BUTTON,
    )

    private fun assertBluetoothLayoutClears(content: @Composable () -> Unit, lowestActionTag: String) {
        val top = 24.dp
        val bottom = 48.dp
        val right = 40.dp
        lateinit var view: View
        lateinit var density: Density
        composeTestRule.setContent {
            view = LocalView.current
            density = LocalDensity.current
            BeidAppTheme { content() }
        }
        composeTestRule.runOnUiThread {
            fun px(dp: Dp) = with(density) { dp.roundToPx() }
            val insets = WindowInsetsCompat.Builder()
                .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, px(top), 0, 0))
                .setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, px(right), px(bottom)))
                .build()
            ViewCompat.dispatchApplyWindowInsets(view, insets)
        }
        composeTestRule.waitForIdle()

        val root = composeTestRule.onRoot().getBoundsInRoot()
        val body = composeTestRule.onNode(hasScrollAction()).getBoundsInRoot()
        val action = composeTestRule.onNodeWithTag(lowestActionTag).getBoundsInRoot()

        assertEquals(top.value, (body.top - root.top).value, 0.5f, "scrolling body starts below the top bar")
        assertEquals(
            (bottom + BeidSpacing.s).value,
            (root.bottom - action.bottom).value,
            0.5f,
            "lowest action DS.Space.s above the navigation bar",
        )
        assertEquals(
            (right + BeidSpacing.pageMargin).value,
            (root.right - action.right).value,
            0.5f,
            "actions clear the side navigation bar by the page margin",
        )
        assertTrue(body.bottom <= action.top, "the actions are pinned below the scrolling body")
    }

    private fun assertClears(screen: Screen, top: Dp) {
        val bottom = 48.dp
        val right = 40.dp
        lateinit var view: View
        lateinit var density: Density
        composeTestRule.setContent {
            view = LocalView.current
            density = LocalDensity.current
            BeidAppTheme { screen.content() }
        }
        composeTestRule.runOnUiThread {
            fun px(dp: Dp) = with(density) { dp.roundToPx() }
            val insets = WindowInsetsCompat.Builder()
                .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, px(top), 0, 0))
                .setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, px(right), px(bottom)))
                .build()
            ViewCompat.dispatchApplyWindowInsets(view, insets)
        }
        composeTestRule.waitForIdle()

        val root = composeTestRule.onRoot().getBoundsInRoot()
        val first = screen.first(this).getBoundsInRoot()
        val body = composeTestRule.onNode(hasScrollAction()).getBoundsInRoot()
        val footer = composeTestRule.onNodeWithTag(screen.lowestFooterTag).getBoundsInRoot()
        val action = composeTestRule.onNodeWithTag(screen.fullWidthFooterTag).getBoundsInRoot()

        assertEquals(max(BeidOnboarding.eyebrowY, top).value, (first.top - root.top).value, 0.5f, "first line")
        assertEquals(top.value, (body.top - root.top).value, 0.5f, "scrolling body starts below the top bar")
        assertEquals(
            (bottom + BeidOnboarding.footerBottom).value,
            (root.bottom - footer.bottom).value,
            0.5f,
            "lowest footer control above the navigation bar",
        )
        assertEquals(
            (right + BeidSpacing.pageMargin).value,
            (root.right - action.right).value,
            0.5f,
            "footer clears the side navigation bar",
        )
    }
}
