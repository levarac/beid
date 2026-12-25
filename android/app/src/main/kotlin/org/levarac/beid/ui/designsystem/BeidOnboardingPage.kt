package org.levarac.beid.ui.designsystem

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import org.levarac.beid.ui.theme.BeidOnboarding
import org.levarac.beid.ui.theme.BeidSpacing
import org.levarac.beid.ui.theme.BeidTheme

/**
 * Shared layout for the Flat 2b onboarding frames — ports iOS's
 * `FlatOnboardingPage` (`ios/Beid/DesignSystem/FlatOnboardingLayout.swift`).
 *
 * The content starts [BeidOnboarding.eyebrowY] below the physical screen top,
 * or just below the top system bar / cutout when that is taller. It scrolls
 * when a large font scale needs more room, and the footer stays pinned at the
 * foot, [BeidOnboarding.footerBottom] above the bottom system bar.
 *
 * Insets are applied explicitly here, not by a Scaffold or `BeidScreen`.
 * [windowInsets] (default [WindowInsets.safeDrawing]: status bar, navigation
 * or gesture bar, display cutout and IME) pads all four sides of the page
 * while the canvas colour still fills the area behind the bars. Only the
 * scrolling column sits between the top and bottom padding, so scrolled
 * content never slides under the status bar. The eyebrow anchor is a second
 * inset, `WindowInsets(top = eyebrowY)`, inside the scroll: [windowInsetsPadding]
 * subtracts what ancestors already consumed, so the anchor adds only the part
 * of 72dp the top bar does not already cover (iOS's
 * `max(0, eyebrowY - safeTop)`).
 *
 * Every inset here goes through [windowInsetsPadding], which skips insets an
 * ancestor has already consumed. A host that applies the same insets with
 * `windowInsetsPadding`, or with Scaffold padding plus `consumeWindowInsets`,
 * therefore does not pad them twice. Only plain `Modifier.padding` of inset
 * values in a host would double them.
 *
 * iOS lets Bluetooth off push its footer 18pt into the home-indicator area
 * (`footerInsetReduction`). That is not ported: on Android it would put the
 * footer's controls into the navigation or gesture bar.
 */
@Composable
fun BeidOnboardingPage(
    footer: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    windowInsets: WindowInsets = WindowInsets.safeDrawing,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(BeidTheme.colors.surfaceCanvas)
            .windowInsetsPadding(windowInsets),
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .windowInsetsPadding(WindowInsets(top = BeidOnboarding.eyebrowY))
                .padding(
                    start = BeidSpacing.pageMargin,
                    end = BeidSpacing.pageMargin,
                    bottom = BeidSpacing.l,
                ),
            content = content,
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    start = BeidSpacing.pageMargin,
                    end = BeidSpacing.pageMargin,
                    bottom = BeidOnboarding.footerBottom,
                ),
        ) {
            footer()
        }
    }
}
