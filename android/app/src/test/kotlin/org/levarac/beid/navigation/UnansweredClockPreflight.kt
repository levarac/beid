package org.levarac.beid.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import kotlinx.coroutines.awaitCancellation
import org.levarac.beid.sensing.ClockPreflightController
import org.levarac.beid.sensing.TrustedDateSource

/**
 * A clock check for tests of the whole app that never gets its answer, so Now
 * shows no notice about the clock. The production check asks the operator over
 * the network. Its answer can come between a scroll and a click, and the notice
 * it puts above the list then moves the target away from under the click.
 */
@Composable
internal fun rememberUnansweredClockPreflight(): ClockPreflightController = remember {
    ClockPreflightController(
        object : TrustedDateSource {
            override suspend fun fetchDateHeader(): String? = awaitCancellation()
        },
    )
}
