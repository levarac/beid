package org.levarac.beid.ui.designsystem

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import org.levarac.beid.ui.theme.BeidSpacing

/**
 * The same bounded ink treatment for a live session on Now and Sensing. Its
 * surrounding page and system bars keep their light appearance. Only Now
 * passes another state: signal loss fills the same panel with amber. Ports
 * iOS `BeidLiveSessionPanel` (`ios/Beid/DesignSystem/BeidAdaptiveContent.swift`).
 *
 * Unlike a plain [NowStateCardSurface], the panel pads its own content. For
 * accessibility it is a container (iOS `.accessibilityElement(children:
 * .contain)`): its children are read together, each as its own element, and
 * are not merged.
 */
@Composable
fun BeidLiveSessionPanel(
    modifier: Modifier = Modifier,
    state: NowStateCard = NowStateCard.Sensing,
    content: @Composable ColumnScope.() -> Unit,
) {
    NowStateCardSurface(
        state = state,
        modifier = modifier
            .fillMaxWidth()
            .semantics { isTraversalGroup = true },
    ) {
        Column(modifier = Modifier.padding(BeidSpacing.m), content = content)
    }
}
