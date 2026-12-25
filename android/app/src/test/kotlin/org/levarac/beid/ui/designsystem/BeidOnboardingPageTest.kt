package org.levarac.beid.ui.designsystem

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertTopPositionInRootIsEqualTo
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import kotlin.test.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.levarac.beid.ui.theme.BeidAppTheme
import org.levarac.beid.ui.theme.BeidOnboarding
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Robolectric-backed Compose test (android/README.md "Testing"). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h800dp")
class BeidOnboardingPageTest {
    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun contentStartsAtTheEyebrowAnchorAndTheFooterStaysPinnedWhileTheBodyScrolls() {
        composeTestRule.setContent {
            BeidAppTheme {
                BeidOnboardingPage(footer = { Text("Footer", Modifier.testTag("footer")) }) {
                    Text("Eyebrow", Modifier.testTag("eyebrow"))
                    Spacer(Modifier.height(2_000.dp))
                    Text("Below the fold", Modifier.testTag("tail"))
                }
            }
        }

        // No window insets under Robolectric, so the anchor is the full 72dp.
        composeTestRule.onNodeWithTag("eyebrow").assertTopPositionInRootIsEqualTo(BeidOnboarding.eyebrowY)
        composeTestRule.onNodeWithTag("footer").assertIsDisplayed()
        composeTestRule.onNodeWithTag("tail").assertIsNotDisplayed()
        composeTestRule.onNodeWithTag("tail").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("footer").assertIsDisplayed()
    }

    // BeidScreen is being changed separately to apply window insets. A host
    // that applies (and so consumes) the same insets before this page must not
    // get them twice: windowInsetsPadding skips what an ancestor consumed.
    @Test
    fun insetsAHostAlreadyAppliedAreNotAppliedTwice() {
        val insets = WindowInsets(top = 30.dp, bottom = 40.dp)
        composeTestRule.setContent {
            BeidAppTheme {
                Box(Modifier.windowInsetsPadding(insets)) {
                    BeidOnboardingPage(
                        footer = { Text("Footer", Modifier.testTag("footer")) },
                        windowInsets = insets,
                    ) {
                        Text("Eyebrow", Modifier.testTag("eyebrow"))
                    }
                }
            }
        }

        val root = composeTestRule.onRoot().getBoundsInRoot()
        val footer = composeTestRule.onNodeWithTag("footer").getBoundsInRoot()
        composeTestRule.onNodeWithTag("eyebrow").assertTopPositionInRootIsEqualTo(BeidOnboarding.eyebrowY)
        assertEquals((40.dp + BeidOnboarding.footerBottom).value, (root.bottom - footer.bottom).value, 0.5f)
    }
}
