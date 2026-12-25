package org.levarac.beid.ui.screens

import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.levarac.beid.BuildConfig
import org.levarac.beid.ui.AppVersion
import org.levarac.beid.ui.theme.BeidAppTheme
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WelcomeScreenTest {
    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun rendersFlat2bCopyAndInvokesCallbackOnContinue() {
        var continueTapped = false

        composeTestRule.setContent {
            BeidAppTheme {
                WelcomeScreen(onGetStarted = { continueTapped = true }, versionName = "1.2.3")
            }
        }

        // Label/Mono 11 renders uppercase; the source strings keep their case.
        composeTestRule.onNodeWithText("BEID").assertIsDisplayed()
        composeTestRule.onNodeWithTag(WelcomeScreenTestTags.HERO).assertIsDisplayed()
        // Robolectric's default 320x470dp screen puts the copy below the hero's fold.
        composeTestRule.onNodeWithText("Record you were there.").performScrollTo().assertIsDisplayed()
        // DESIGN.md §15: Android shows only "Record you were there." beneath the
        // app name — neither iOS's body line nor the spec's "Your phones…" one.
        composeTestRule.onNodeWithText("say hello to each other", substring = true).assertDoesNotExist()
        composeTestRule.onNodeWithTag(WelcomeScreenTestTags.GET_STARTED_BUTTON)
            .assertTextEquals("Continue")
            .performClick()
        assertTrue(continueTapped)
    }

    @Test
    fun howItWorksIsAnnouncedInSourceCaseAndInvokesItsCallback() {
        var howItWorksTapped = 0
        var continueTapped = false
        composeTestRule.setContent {
            BeidAppTheme {
                WelcomeScreen(
                    onGetStarted = { continueTapped = true },
                    onHowItWorks = { howItWorksTapped++ },
                    versionName = "1.2.3",
                )
            }
        }

        composeTestRule.onNodeWithTag(WelcomeScreenTestTags.HOW_IT_WORKS)
            .performScrollTo()
            .assertIsDisplayed()
            .assertContentDescriptionEquals("How it works")
            .performClick()
        assertEquals(1, howItWorksTapped)
        assertFalse(continueTapped)
    }

    @Test
    fun howItWorksSitsBelowTheHeadlineAtItsLeadingEdge() {
        composeTestRule.setContent {
            BeidAppTheme { WelcomeScreen(onGetStarted = {}, versionName = "1.2.3") }
        }

        val headline = composeTestRule.onNodeWithText("Record you were there.").getUnclippedBoundsInRoot()
        val control = composeTestRule.onNodeWithTag(WelcomeScreenTestTags.HOW_IT_WORKS).getUnclippedBoundsInRoot()
        // iOS: `.padding(.top, DS.Space.m)` in the leading-aligned column.
        assertEquals(headline.bottom + 16.dp, control.top)
        assertEquals(headline.left, control.left)
    }

    @Test
    fun headerShowsTheShortVersion() {
        composeTestRule.setContent {
            BeidAppTheme { WelcomeScreen(onGetStarted = {}, versionName = "1.2.3") }
        }

        composeTestRule.onNodeWithTag(WelcomeScreenTestTags.VERSION).assertTextEquals("V 1.2.3")
    }

    @Test
    fun headerHidesTheVersionWhenUnavailable() {
        composeTestRule.setContent {
            BeidAppTheme { WelcomeScreen(onGetStarted = {}, versionName = null) }
        }

        composeTestRule.onNodeWithText("BEID").assertIsDisplayed()
        composeTestRule.onNodeWithTag(WelcomeScreenTestTags.VERSION).assertDoesNotExist()
    }

    @Test
    fun defaultVersionIsTheBuildsVersionName() {
        composeTestRule.setContent {
            BeidAppTheme { WelcomeScreen(onGetStarted = {}) }
        }

        composeTestRule.onNodeWithTag(WelcomeScreenTestTags.VERSION)
            .assertTextEquals("V ${BuildConfig.VERSION_NAME}".uppercase())
    }

    @Test
    fun shortVersionIsNullOnlyWhenMissingOrEmptyAsOnIos() {
        assertEquals("1.1.1", AppVersion.shortVersion("1.1.1"))
        // iOS AppVersion.string(_:_:) neither trims nor rejects whitespace.
        assertEquals(" 1.1.1 ", AppVersion.shortVersion(" 1.1.1 "))
        assertEquals("  ", AppVersion.shortVersion("  "))
        assertNull(AppVersion.shortVersion(""))
        assertNull(AppVersion.shortVersion(null))
    }
}
