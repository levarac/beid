package org.levarac.beid.ui.screens

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import java.io.File
import org.junit.Assume.assumeTrue
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.levarac.beid.sensing.ReportSending
import org.levarac.beid.ui.theme.BeidAppTheme
import org.levarac.beid.ui.theme.BeidSpacing
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

/** Opt-in review renders, with the same contract as [RecordsHomeScreenshotTest]. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rUS-w360dp-h640dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SendObservationsScreenshotTest {
    @get:Rule(order = 0) val folder = TemporaryFolder()
    @get:Rule(order = 1) val compose = createAndroidComposeRule<ComponentActivity>()
    private lateinit var view: ComposeView

    companion object {
        @JvmStatic @BeforeClass fun requireOptIn() {
            assumeTrue("Review screenshots are opt-in", !System.getProperty("beid.screenshots.dir").isNullOrBlank())
        }
    }

    private fun show(fontScale: Float = 1f, content: @Composable () -> Unit) {
        compose.runOnUiThread {
            view = ComposeView(compose.activity)
            compose.activity.setContentView(view)
            view.setContent {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                    BeidAppTheme { content() }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun showNotice(joining: Boolean, fontScale: Float = 1f) =
        show(fontScale) { SendObservationsNotice(joining, onAllow = {}, onNotNow = {}, onOpenPrivacyPolicy = {}) }

    private fun showRow(allowed: Boolean) = show {
        Column(Modifier.padding(BeidSpacing.pageMargin)) {
            SendObservationsRow(allowed, onAllow = {}, onWithdraw = {}, onOpenPrivacyPolicy = {})
        }
    }

    /** Account with a real [ReportSending]. A folder in place of the permission file cannot be deleted. */
    private fun showAccount(
        allowed: Boolean,
        holdsEarlier: Boolean = false,
        withdrawalFails: Boolean = false,
        fontScale: Float = 1f,
    ) {
        val permission = ReportSending.defaultFile(folder.root)
        if (withdrawalFails) check(permission.resolve("entry").mkdirs()) else if (allowed) permission.createNewFile()
        val sending = ReportSending(permission, enabled = true)
        sending.earlierObservationsExist(holdsEarlier)
        show(fontScale) { AccountRoute(isBluetoothOn = true, reportSending = sending) }
    }

    /** The font scale is that of the device, because a dialog window does not take over the one of [show]. */
    private fun showFailedWithdrawal(fontScale: Float = 1f) {
        RuntimeEnvironment.setFontScale(fontScale)
        compose.activityRule.scenario.recreate()
        showAccount(allowed = true, withdrawalFails = true, fontScale = fontScale)
        compose.onNodeWithTag(SendObservationsTestTags.SWITCH).performScrollTo().performClick()
    }

    /** With [dialog], also the open dialog, in the middle of a dimmed screen as the system places it. */
    private fun capture(name: String, dialog: Boolean = false) {
        compose.waitForIdle()
        val bitmap = compose.runOnIdle {
            Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { bitmap ->
                val canvas = Canvas(bitmap)
                view.draw(canvas)
                if (dialog) {
                    val window = checkNotNull(ShadowDialog.getLatestDialog().window).decorView
                    canvas.drawColor(0x99000000.toInt())
                    canvas.translate((view.width - window.width) / 2f, (view.height - window.height) / 2f)
                    window.draw(canvas)
                }
            }
        }
        val directory = File(requireNotNull(System.getProperty("beid.screenshots.dir")))
        check(directory.isAbsolute) { "Screenshot directory must be absolute" }
        check(directory.isDirectory || directory.mkdirs())
        val file = File(directory, "$name.png")
        check(!file.exists()) { "Refusing to overwrite ${file.path}" }
        file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    }

    @Test fun noticeJoining() {
        showNotice(joining = true)
        capture("notice-joining")
    }

    @Test fun noticeWithEarlierObservations() {
        show {
            SendObservationsNotice(
                joining = true, onAllow = {}, onNotNow = {}, onOpenPrivacyPolicy = {},
                holdsEarlierObservations = true,
            )
        }
        capture("notice-with-earlier-observations")
    }

    @Test fun earlierRowBelowTheSwitch() {
        show {
            Column(Modifier.padding(BeidSpacing.pageMargin)) {
                SendObservationsRow(true, onAllow = {}, onWithdraw = {}, onOpenPrivacyPolicy = {})
                SendEarlierObservationsRow(sendingAllowed = true, holdsEarlierObservations = true, onAgree = {})
            }
        }
        capture("earlier-row-below-switch")
    }

    @Test fun earlierQuestion() {
        show { SendEarlierObservationsQuestion(onAgree = {}, onKeep = {}) }
        capture("earlier-question")
    }

    @Test fun earlierQuestionLargestFont() {
        show(fontScale = 2f) { SendEarlierObservationsQuestion(onAgree = {}, onKeep = {}) }
        capture("earlier-question-largest-font-top")
        compose.onNodeWithTag(SendObservationsTestTags.DECLINE).performScrollTo()
        capture("earlier-question-largest-font-buttons")
    }

    @Test fun noticeNotJoining() {
        showNotice(joining = false)
        capture("notice-not-joining")
    }

    @Test fun noticeLargestFont() {
        showNotice(joining = true, fontScale = 2f)
        capture("notice-largest-font-top")
        compose.onNodeWithTag(SendObservationsTestTags.LEARN_MORE).performScrollTo()
        capture("notice-largest-font-links")
        compose.onNodeWithTag(SendObservationsTestTags.DECLINE).performScrollTo()
        capture("notice-largest-font-buttons")
    }

    @Test fun details() {
        showNotice(joining = true)
        compose.onNodeWithTag(SendObservationsTestTags.LEARN_MORE).performScrollTo().performClick()
        capture("details")
    }

    @Test fun accountOn() {
        showAccount(allowed = true)
        compose.onNodeWithTag(SendObservationsTestTags.SWITCH).performScrollTo()
        capture("account-on")
    }

    @Test fun accountOff() {
        showAccount(allowed = false)
        compose.onNodeWithTag(SendObservationsTestTags.SWITCH).performScrollTo()
        capture("account-off")
    }

    @Test fun accountWithTheEarlierRow() {
        showAccount(allowed = true, holdsEarlier = true)
        compose.onNodeWithTag(SendObservationsTestTags.EARLIER_ROW).performScrollTo()
        capture("account-earlier-row")
    }

    @Test fun accountLargestFont() {
        showAccount(allowed = true, holdsEarlier = true, fontScale = 2f)
        compose.onNodeWithTag(SendObservationsTestTags.EARLIER_ROW).performScrollTo()
        capture("account-largest-font")
    }

    @Test fun failedWithdrawal() {
        showFailedWithdrawal()
        capture("account-failed-withdrawal", dialog = true)
    }

    @Test fun failedWithdrawalLargestFont() {
        showFailedWithdrawal(fontScale = 2f)
        capture("account-failed-withdrawal-largest-font", dialog = true)
    }

    @Test fun switchOn() {
        showRow(allowed = true)
        capture("switch-on")
    }

    @Test fun switchOff() {
        showRow(allowed = false)
        capture("switch-off")
    }
}
