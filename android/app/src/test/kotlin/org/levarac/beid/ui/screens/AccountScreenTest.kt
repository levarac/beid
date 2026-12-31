package org.levarac.beid.ui.screens

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontListFontFamily
import androidx.compose.ui.text.font.ResourceFont
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ApplicationProvider
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.levarac.beid.R
import org.levarac.beid.ui.AppVersion
import org.levarac.beid.ui.theme.BeidAppTheme
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Robolectric-backed Compose test — same shape as [EventJoinScreenTest], see
 * android/README.md "Testing" for why this runs as a JVM
 * `:app:testDebugUnitTest` test instead of an instrumented `androidTest`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AccountScreenTest {
    @get:Rule
    val composeTestRule = createComposeRule()

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Test
    fun supportShareStartsOnlyAfterTheUserTaps() {
        var shareCount = 0
        composeTestRule.setContent {
            BeidAppTheme {
                AccountScreen(
                    isBluetoothOn = true,
                    onShareSupport = { shareCount++ },
                )
            }
        }
        assertEquals(0, shareCount)
        composeTestRule.onNodeWithTag("account_support_share").performScrollTo().performClick()
        assertEquals(1, shareCount)
    }

    @Test
    fun bluetoothOnRendersTheActiveStatusText() {

        composeTestRule.setContent {
            BeidAppTheme {
                AccountScreen(isBluetoothOn = true)
            }
        }

        composeTestRule.onNodeWithText(context.getString(R.string.account_bluetooth_status_on)).assertIsDisplayed()
    }

    // iOS AccountBluetoothRow: while off, the row reads "Off · Fix", is one
    // button announced "Open Bluetooth Settings", and the footer adds the
    // paused note above the relay note. Copy is literal so a wording change
    // in strings.xml turns this red.
    @Test
    fun bluetoothOffIsOneButtonThatOpensBluetoothSettingsAndAddsThePausedNote() {
        var opened = 0
        composeTestRule.setContent {
            BeidAppTheme {
                AccountScreen(isBluetoothOn = false, onOpenBluetoothSettings = { opened++ })
            }
        }

        assertEquals("Off · Fix", context.getString(R.string.account_bluetooth_status_off))
        composeTestRule.onNodeWithTag(AccountScreenTestTags.BLUETOOTH_ROW)
            .assertContentDescriptionEquals("Open Bluetooth Settings")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertEquals(1, opened)
        // The button's label replaces its parts, as iOS's accessibilityLabel does.
        composeTestRule.onNodeWithText("Off · Fix").assertDoesNotExist()
        composeTestRule.onNodeWithTag(AccountScreenTestTags.BLUETOOTH_PAUSED_NOTE)
            .assertTextEquals("Sensing is paused until Bluetooth is on. Tap to open Settings.")
        val paused = composeTestRule.onNodeWithTag(AccountScreenTestTags.BLUETOOTH_PAUSED_NOTE).getBoundsInRoot()
        val relay = composeTestRule.onNodeWithTag(AccountScreenTestTags.RELAY_NOTE).getBoundsInRoot()
        assertTrue(paused.bottom < relay.top, "the paused note sits above the relay note")
    }

    @Test
    fun bluetoothOnIsNotAButtonAndHasNoPausedNote() {
        var opened = 0
        composeTestRule.setContent {
            BeidAppTheme {
                AccountScreen(isBluetoothOn = true, onOpenBluetoothSettings = { opened++ })
            }
        }

        composeTestRule.onNodeWithTag(AccountScreenTestTags.BLUETOOTH_ROW).assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Role))
        composeTestRule.onNodeWithTag(AccountScreenTestTags.BLUETOOTH_ROW).performClick()
        assertEquals(0, opened)
        composeTestRule.onNodeWithTag(AccountScreenTestTags.BLUETOOTH_STATUS_TEXT).assertTextEquals("Active")
        composeTestRule.onNodeWithTag(AccountScreenTestTags.BLUETOOTH_PAUSED_NOTE).assertDoesNotExist()
    }

    // The status follows the radio while Account stays open, as iOS observes BluetoothMonitor.
    @Test
    fun bluetoothRowFollowsTheRadioWhileShown() {
        var radioOn by mutableStateOf(true)
        composeTestRule.setContent {
            BeidAppTheme {
                AccountScreen(isBluetoothOn = radioOn)
            }
        }
        composeTestRule.onNodeWithTag(AccountScreenTestTags.BLUETOOTH_STATUS_TEXT).assertTextEquals("Active")

        radioOn = false
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag(AccountScreenTestTags.BLUETOOTH_ROW)
            .assertContentDescriptionEquals("Open Bluetooth Settings")
        composeTestRule.onNodeWithTag(AccountScreenTestTags.BLUETOOTH_PAUSED_NOTE).assertExists()
    }

    @Test
    fun relayNoteUsesTheIosDeviceWording() {
        composeTestRule.setContent {
            BeidAppTheme {
                AccountScreen(isBluetoothOn = true)
            }
        }

        composeTestRule.onNodeWithTag(AccountScreenTestTags.RELAY_NOTE).assertTextEquals(
            "While this device is at an event, beid can pass the event's details on to devices nearby, " +
                "so people across the venue can still find it.",
        )
    }

    @Test
    fun aboutSensingRowInvokesItsCallback() {
        var opened = 0
        composeTestRule.setContent {
            BeidAppTheme {
                AccountScreen(isBluetoothOn = true, onOpenAboutSensing = { opened++ })
            }
        }

        composeTestRule.onNodeWithTag(AccountScreenTestTags.ABOUT_SENSING_BUTTON)
            .performScrollTo()
            .assertTextEquals("About sensing")
            .performClick()
        assertEquals(1, opened)
    }

    @Test
    fun accountDoesNotExposeSessionFinalization() {
        composeTestRule.setContent {
            BeidAppTheme {
                AccountScreen(isBluetoothOn = true)
            }
        }

        composeTestRule.onNodeWithText(context.getString(R.string.account_leave_event_button)).assertDoesNotExist()
    }

    @Test
    fun venueBroadcastEntryIsPresentedInAccount() {

        composeTestRule.setContent {
            BeidAppTheme {
                AccountScreen(isBluetoothOn = true)
            }
        }

        composeTestRule
            .onNodeWithTag("account_venue_broadcast_button")
            .performScrollTo()
            .assertIsDisplayed()
    }

    // Owner decision 2026-12-23 (A2, A3, A6; iOS AccountSheetView d1ef71a9,
    // "H1 removes all wallet rows in v1.1"): Account has no Records row, no
    // Enter event code row and no wallet reference. Tags and copy are literals
    // because their constants and strings were removed with the rows. Checked
    // in the unmerged tree with the list scrolled to its end, so nothing is
    // missed for being below the fold or merged into a parent.
    @Test
    fun accountHasNoRecordsNoEventCodeEntryAndNoWalletReference() {
        composeTestRule.setContent {
            BeidAppTheme {
                AccountScreen(isBluetoothOn = true)
            }
        }

        composeTestRule.onNodeWithTag("account_venue_broadcast_button").performScrollTo()
        listOf("account_records_button", "account_manual_event_code_button", "account_wallet_reference").forEach { tag ->
            composeTestRule.onAllNodesWithTag(tag, useUnmergedTree = true).assertCountEquals(0)
        }
        listOf("Records", "Enter event code", "wallet").forEach { text ->
            composeTestRule.onAllNodesWithText(text, substring = true, ignoreCase = true, useUnmergedTree = true)
                .assertCountEquals(0)
        }
    }

    // iOS (release/1.1.0 AccountSheetView): `Text(verbatim: "beid \(AppVersion.displayString())")`
    // in Library.labelMono9, whose isUppercase renders it through `.textCase(.uppercase)`.
    // The expected copy is a literal, not the string resource, so a wording
    // regression in strings.xml turns this red.
    @Test
    fun versionFooterReadsBeidAndTheDisplayStringUppercasedLikeIos() {
        composeTestRule.setContent {
            BeidAppTheme {
                AccountScreen(isBluetoothOn = true)
            }
        }

        composeTestRule.onNodeWithTag(AccountScreenTestTags.VERSION_TEXT)
            .assertTextEquals("BEID ${AppVersion.displayString().uppercase()}")
    }

    // iOS pins the footer with `.safeAreaInset(edge: .bottom)`: outside the
    // scrolling list, centered, `DS.Space.s` (8pt) above the bottom edge.
    @Test
    fun versionFooterIsPinnedCenteredBelowTheScrollingContent() {
        composeTestRule.setContent {
            BeidAppTheme {
                AccountScreen(isBluetoothOn = true)
            }
        }

        val footer = composeTestRule.onNodeWithTag(AccountScreenTestTags.VERSION_TEXT)
        footer.assertIsDisplayed()

        var ancestor: SemanticsNode? = footer.fetchSemanticsNode().parent
        while (ancestor != null) {
            assertTrue(
                SemanticsActions.ScrollBy !in ancestor.config,
                "the version footer must not sit inside a scroll container",
            )
            ancestor = ancestor.parent
        }

        val root = composeTestRule.onRoot().getBoundsInRoot()
        val text = footer.getBoundsInRoot()
        assertEquals(8.dp.value, (root.bottom - text.bottom).value, 0.5f, "gap below the footer text")
        val rootCenter = (root.left + root.right).value / 2
        val textCenter = (text.left + text.right).value / 2
        assertTrue(abs(rootCenter - textCenter) <= 0.5f, "footer text is centered: $textCenter vs $rootCenter")
    }

    // iOS: `.beidTextStyle(DS.Font.Library.labelMono9)` in `DS.Color.textSecondary`.
    // Library/Mono 9 is DM Mono Medium 9 at 6% tracking; textSecondary is
    // Sub (#6E6E78), the color the relay note and support description use.
    // Expected values are literals, not production style constants, so a
    // regressed style or color turns this red.
    @Test
    fun versionFooterIsLabelMono9InTheScreensSecondaryTextColor() {
        composeTestRule.setContent {
            BeidAppTheme {
                AccountScreen(isBluetoothOn = true)
            }
        }

        val results = mutableListOf<TextLayoutResult>()
        val action = composeTestRule.onNodeWithTag(AccountScreenTestTags.VERSION_TEXT)
            .fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action
        checkNotNull(action).invoke(results)
        val style = results.single().layoutInput.style
        assertEquals(Color(0xFF6E6E78), style.color)
        assertEquals(
            setOf(R.font.dm_mono_medium),
            (style.fontFamily as FontListFontFamily).fonts.map { (it as ResourceFont).resId }.toSet(),
        )
        assertEquals(9.sp, style.fontSize)
        assertEquals(0.06.em, style.letterSpacing)
    }

    // iOS: `Link("Privacy Policy", destination: URL(string: "https://levarac.org/privacy")!)`.
    // The label is a literal, not the string resource, so a wording
    // regression in strings.xml turns this red.
    @Test
    fun privacyPolicyButtonIsShownAndCallsItsCallbackOnlyWhenTapped() {
        var openCount = 0
        composeTestRule.setContent {
            BeidAppTheme {
                AccountScreen(
                    isBluetoothOn = true,
                    onOpenPrivacyPolicy = { openCount++ },
                )
            }
        }

        val button = composeTestRule.onNodeWithTag(AccountScreenTestTags.PRIVACY_POLICY_BUTTON)
        button.performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("Privacy Policy").assertIsDisplayed()
        assertEquals(0, openCount)
        button.performClick()
        assertEquals(1, openCount)
    }

    // The owner's order (decision of 2026-12-23: follow iOS AccountSheetView
    // at d1ef71a9): the Bluetooth row and its relay note, About sensing,
    // Privacy Policy, Share support information and its description, then
    // Venue broadcast alone and last (iOS's Organizer tools section), then the
    // pinned version footer. Tags and copy are literals so a renamed tag or a
    // moved row cannot keep this green.
    @Test
    fun accountRowsFollowTheIosD1ef71a9Order() {
        composeTestRule.setContent {
            BeidAppTheme {
                AccountScreen(isBluetoothOn = true)
            }
        }

        // The footer is pinned outside the list, so compare it only once the
        // last row is scrolled into view; scrolling keeps the rows' relative
        // order, and unclipped bounds place rows that scrolled off the top.
        composeTestRule.onNodeWithTag("account_venue_broadcast_button").performScrollTo()
        val order = listOf(
            "account_bluetooth_row" to composeTestRule.onNodeWithTag("account_bluetooth_row"),
            "account_relay_note" to composeTestRule.onNodeWithTag("account_relay_note"),
            "account_about_sensing_button" to composeTestRule.onNodeWithTag("account_about_sensing_button"),
            "account_privacy_policy_button" to composeTestRule.onNodeWithTag("account_privacy_policy_button"),
            "account_support_share" to composeTestRule.onNodeWithTag("account_support_share"),
            "support description" to composeTestRule.onNodeWithText(
                "Includes app version, recent states and failure reasons from this app session. " +
                    "Choose who to share it with.",
            ),
            "account_venue_broadcast_button" to composeTestRule.onNodeWithTag("account_venue_broadcast_button"),
            "account_version_text" to composeTestRule.onNodeWithTag("account_version_text"),
        )
        val tops = order.map { (_, node) -> node.getUnclippedBoundsInRoot().top.value }
        for (i in 1 until order.size) {
            assertTrue(
                tops[i - 1] < tops[i],
                "${order[i - 1].first} (top ${tops[i - 1]}) must sit above ${order[i].first} (top ${tops[i]})",
            )
        }
    }

    // The production route, not a test callback: tapping the button starts
    // an ACTION_VIEW for the same URL iOS's Link opens.
    @Test
    fun privacyPolicyFromTheRouteOpensTheLevaracPrivacyPage() {
        composeTestRule.setContent {
            BeidAppTheme {
                AccountRoute()
            }
        }

        composeTestRule.onNodeWithTag(AccountScreenTestTags.PRIVACY_POLICY_BUTTON).performScrollTo().performClick()

        val started = checkNotNull(
            shadowOf(ApplicationProvider.getApplicationContext<Application>()).nextStartedActivity,
        ) { "tapping Privacy Policy started no activity" }
        assertEquals(Intent.ACTION_VIEW, started.action)
        assertEquals(Uri.parse("https://levarac.org/privacy"), started.data)
    }

    @Test
    fun withoutABrowserThePrivacyPolicyButtonLeavesAccountOpen() {
        shadowOf(ApplicationProvider.getApplicationContext<Application>()).checkActivities(true)
        composeTestRule.setContent {
            BeidAppTheme {
                AccountRoute()
            }
        }

        composeTestRule.onNodeWithTag("account_privacy_policy_button").performScrollTo().performClick()

        composeTestRule.onNodeWithTag("account_privacy_policy_button").assertIsDisplayed()
    }

    // targetSdk 36 draws edge-to-edge on Android 15+. Robolectric reports no
    // insets by default, so a status bar and a gesture/navigation bar are
    // dispatched to the compose view: the title must start below the status
    // bar, the footer must clear the navigation bar by iOS's DS.Space.s, and
    // the scrolling list must end above the footer instead of under it.
    @Test
    fun versionFooterAndTopContentClearTheSystemBars() {
        lateinit var view: android.view.View
        lateinit var density: Density
        composeTestRule.setContent {
            view = LocalView.current
            density = LocalDensity.current
            BeidAppTheme {
                AccountScreen(isBluetoothOn = true)
            }
        }
        val statusBar = 24.dp
        val navigationBar = 48.dp
        composeTestRule.runOnUiThread {
            val insets = WindowInsetsCompat.Builder()
                .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, with(density) { statusBar.roundToPx() }, 0, 0))
                .setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, 0, with(density) { navigationBar.roundToPx() }))
                .build()
            ViewCompat.dispatchApplyWindowInsets(view, insets)
        }
        composeTestRule.waitForIdle()

        val root = composeTestRule.onRoot().getBoundsInRoot()
        val title = composeTestRule.onNodeWithText(context.getString(R.string.account_title)).getBoundsInRoot()
        val list = composeTestRule.onNode(hasScrollAction()).getBoundsInRoot()
        val footer = composeTestRule.onNodeWithTag(AccountScreenTestTags.VERSION_TEXT).getBoundsInRoot()

        assertEquals((statusBar + 24.dp).value, (title.top - root.top).value, 0.5f, "title below status bar + page margin")
        assertEquals((navigationBar + 8.dp).value, (root.bottom - footer.bottom).value, 0.5f, "footer text above the navigation bar")
        assertTrue(list.bottom.value <= footer.top.value - 8.dp.value + 0.5f, "list ends above the footer: ${list.bottom} vs ${footer.top}")
    }
}
