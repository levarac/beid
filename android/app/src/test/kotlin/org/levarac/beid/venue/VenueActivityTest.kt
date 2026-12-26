package org.levarac.beid.venue

import android.content.ComponentName
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class VenueActivityTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test
    fun launcherIntentIsExplicitAndCarriesNoAutomaticInput() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val intent = VenueActivity.createIntent(context)

        assertEquals(ComponentName(context, VenueActivity::class.java), intent.component)
        assertNull(intent.data)
        assertNull(intent.extras)
    }

    @Test
    fun aPackSavedByAnEarlierScreenIsOfferedUncheckedWhenTheScreenOpens() {
        val file = File(ApplicationProvider.getApplicationContext<android.content.Context>().filesDir, "venue-public-artifact.json")
        VenuePublicArtifactStore(file).store(savedVenueRecord())

        ActivityScenario.launch(VenueActivity::class.java).use {
            compose.waitUntil(10_000) {
                compose.onAllNodesWithText("Saved on this device. Check the pack to continue.").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("venue-check-saved").assertIsEnabled()
            compose.onNodeWithTag("venue-start").assertDoesNotExist()
        }
    }
}
