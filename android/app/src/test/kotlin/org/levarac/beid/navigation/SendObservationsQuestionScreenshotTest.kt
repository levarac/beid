package org.levarac.beid.navigation

import android.bluetooth.BluetoothAdapter
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import java.io.File
import org.junit.Assume.assumeTrue
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.levarac.beid.onboarding.OnboardingPreferences
import org.levarac.beid.persistence.ProofRecordStore
import org.levarac.beid.sensing.NearbyEventCard
import org.levarac.beid.sensing.NearbyEventCardVerification
import org.levarac.beid.sensing.ReportSending
import org.levarac.beid.ui.screens.EventJoinScreenTestTags
import org.levarac.beid.ui.screens.FakeEventJoinSession
import org.levarac.beid.ui.theme.BeidAppTheme
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

/** Opt-in review renders of both questions over the production graph, with the contract of [CollectionHomeScreenshotTest]. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rUS-w411dp-h891dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SendObservationsQuestionScreenshotTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @get:Rule val folder = TemporaryFolder()
    private lateinit var view: ComposeView

    companion object {
        @JvmStatic @BeforeClass fun requireOptIn() {
            assumeTrue("Review screenshots are opt-in", !System.getProperty("beid.screenshots.dir").isNullOrBlank())
        }
    }

    private fun launch(): ReportSending {
        OnboardingPreferences(compose.activity).hasCompletedOnboarding = true
        shadowOf(BluetoothAdapter.getDefaultAdapter()).setEnabled(true)
        val sending = ReportSending(folder.root.resolve("report-sending-allowed-v2"), enabled = true)
        val card = NearbyEventCard(
            "Community meetup",
            eventIdHex = "ab".repeat(16),
            eventCodeHashHex = "cd".repeat(8),
            verification = NearbyEventCardVerification.READY,
        )
        val session = FakeEventJoinSession(nearbyEventCards = listOf(card), reportSending = sending)
        compose.runOnUiThread {
            view = ComposeView(compose.activity)
            compose.activity.setContentView(view)
            view.setContent {
                BeidAppTheme {
                    AppNavHost(session, ProofRecordStore(folder.root.resolve("records.json")), clockPreflight = { rememberUnansweredClockPreflight() })
                }
            }
        }
        compose.waitForIdle()
        return sending
    }

    /** The screen, and over it the window of the dialog, if there is one. */
    private fun capture(name: String, dialog: Boolean) {
        compose.waitForIdle()
        val bitmap = compose.runOnIdle {
            Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { bitmap ->
                val canvas = Canvas(bitmap)
                view.draw(canvas)
                if (dialog) checkNotNull(ShadowDialog.getLatestDialog().window).decorView.draw(canvas)
            }
        }
        val directory = File(requireNotNull(System.getProperty("beid.screenshots.dir")))
        check(directory.isAbsolute) { "Screenshot directory must be absolute" }
        check(directory.isDirectory || directory.mkdirs())
        File(directory, "$name.png").outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    }

    @Test fun beforeAJoin() {
        launch()
        capture("now-before-join", dialog = false)
        compose.onNodeWithTag(EventJoinScreenTestTags.nearbyEventJoin("cd".repeat(8))).performClick()
        capture("question-before-join", dialog = true)
    }

    @Test fun forWaitingReports() {
        launch().reportWaits()
        capture("question-waiting-reports", dialog = true)
    }
}
