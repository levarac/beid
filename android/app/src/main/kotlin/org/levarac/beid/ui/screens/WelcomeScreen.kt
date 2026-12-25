package org.levarac.beid.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import org.levarac.beid.R
import org.levarac.beid.ui.AppVersion
import org.levarac.beid.ui.designsystem.BeidOnboardingPage
import org.levarac.beid.ui.designsystem.BeidPrimaryButton
import org.levarac.beid.ui.designsystem.BeidTextControl
import org.levarac.beid.ui.designsystem.BeidTextControlGlyph
import org.levarac.beid.ui.theme.BeidAppTheme
import org.levarac.beid.ui.theme.BeidFont
import org.levarac.beid.ui.theme.BeidOnboarding
import org.levarac.beid.ui.theme.BeidSpacing
import org.levarac.beid.ui.theme.BeidTheme

object WelcomeScreenTestTags {
    /** The footer's primary action (labelled "Continue" since Flat 2b). */
    const val GET_STARTED_BUTTON = "welcome_get_started_button"
    const val VERSION = "welcome_version"
    const val HERO = "welcome_hero"
    const val HOW_IT_WORKS = "welcome_how_it_works"
}

/**
 * Screen 01: Welcome — mirrors iOS's `WelcomeView`
 * (`ios/Beid/Views/WelcomeView.swift`, release/1.1.0) on the shared
 * [BeidOnboardingPage] container: a `beid` / version header row, Figma's
 * fixed sample sigil (`welcome_figma_sample_sigil`, never a proof or
 * observation), the `Display/52` line, the "How it works →" text control
 * and the Continue footer.
 *
 * Deliberate difference from iOS: iOS shows a `Body/15` line under the
 * headline ("Nearby devices say hello…"). DESIGN.md §15 allows Android only
 * the exact line "Record you were there." (`welcome_subtitle`) beneath the
 * app name, so Android has no body line (PM decision C1).
 *
 * "How it works" opens screen 15 About sensing through [onHowItWorks]. iOS
 * presents it as a sheet; Android pushes it as a route (see
 * `AboutSensingScreen`).
 *
 * [versionName] is the app's short version; the label is hidden when it is
 * null, as iOS hides it when the bundle carries no short version.
 */
@Composable
fun WelcomeScreen(
    onGetStarted: () -> Unit,
    onHowItWorks: () -> Unit = {},
    versionName: String? = AppVersion.shortVersion(),
) {
    val mono = BeidFont.Library.labelMono11
    val display = BeidFont.Library.display52
    val howItWorks = stringResource(R.string.welcome_how_it_works)
    BeidOnboardingPage(
        footer = {
            BeidPrimaryButton(
                text = stringResource(R.string.welcome_continue),
                containerColor = BeidTheme.colors.actionPrimary,
                contentColor = BeidTheme.colors.labelOnActionPrimary,
                onClick = onGetStarted,
                icon = null,
                modifier = Modifier.testTag(WelcomeScreenTestTags.GET_STARTED_BUTTON),
            )
        },
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text(
                text = mono.cased(stringResource(R.string.welcome_brand)),
                style = mono.textStyle,
                color = BeidTheme.colors.textPrimary,
            )
            Spacer(Modifier.weight(1f))
            if (versionName != null) {
                Text(
                    text = mono.cased(stringResource(R.string.welcome_version, versionName)),
                    style = mono.textStyle,
                    color = BeidTheme.colors.textSecondary,
                    modifier = Modifier.testTag(WelcomeScreenTestTags.VERSION),
                )
            }
        }

        Image(
            painter = painterResource(R.drawable.welcome_figma_sample_sigil),
            contentDescription = null,
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .align(Alignment.CenterHorizontally)
                .padding(top = BeidOnboarding.welcomeHeroGap)
                .size(BeidOnboarding.welcomeHeroSize)
                .testTag(WelcomeScreenTestTags.HERO),
        )

        Text(
            text = stringResource(R.string.welcome_subtitle),
            style = display.textStyle,
            color = BeidTheme.colors.textPrimary,
            modifier = Modifier.padding(top = BeidOnboarding.welcomeTitleGap),
        )

        // iOS WelcomeView: `.padding(.top, DS.Space.m)` below the text above it.
        BeidTextControl(
            text = howItWorks,
            glyph = BeidTextControlGlyph.trailing("→", announcing = howItWorks),
            onClick = onHowItWorks,
            modifier = Modifier
                .padding(top = BeidSpacing.m)
                .testTag(WelcomeScreenTestTags.HOW_IT_WORKS),
        )
    }
}

@Preview(showBackground = true)
@Composable
private fun WelcomeScreenPreview() {
    BeidAppTheme {
        WelcomeScreen(onGetStarted = {}, versionName = "1.1.1")
    }
}
