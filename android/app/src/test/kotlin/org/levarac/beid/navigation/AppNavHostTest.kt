package org.levarac.beid.navigation

import android.bluetooth.BluetoothAdapter
import android.app.Application
import android.content.Context
import androidx.activity.ComponentActivity
import android.content.Intent
import android.os.Looper
import android.provider.Settings
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.levarac.beid.R
import org.levarac.beid.onboarding.OnboardingPreferences
import org.levarac.beid.persistence.ProofRecord
import org.levarac.beid.persistence.ProofRecordStore
import org.levarac.beid.sensing.EventJoinUiState
import org.levarac.beid.sensing.BluetoothPermissionState
import org.levarac.beid.sensing.ScanPhase
import org.levarac.beid.sensing.ScanEventSession
import org.levarac.beid.ui.screens.AboutSensingScreenTestTags
import org.levarac.beid.ui.screens.AccountScreenTestTags
import org.levarac.beid.ui.screens.BluetoothOffScreenTestTags
import org.levarac.beid.ui.screens.BluetoothDeniedScreenTestTags
import org.levarac.beid.ui.screens.BluetoothPermissionScreenTestTags
import org.levarac.beid.ui.screens.EventJoinScreenTestTags
import org.levarac.beid.ui.screens.FakeEventJoinSession
import org.levarac.beid.ui.screens.HomeScreenTestTags
import org.levarac.beid.ui.screens.NowScreenTestTags
import org.levarac.beid.ui.screens.RecordDetailScreenTestTags
import org.levarac.beid.ui.screens.RecordsHomeScreenTestTags
import org.levarac.beid.ui.screens.RecordsScreenTestTags
import org.levarac.beid.ui.screens.TodaySummaryScreenTestTags
import org.levarac.beid.ui.screens.WelcomeScreenTestTags
import org.levarac.beid.ui.theme.BeidAppTheme
import org.levarac.beid.venue.VenueActivity
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBluetoothAdapter
import org.robolectric.shadows.ShadowLooper

/**
 * End-to-end navigation test driving the whole onboarding sequence through
 * [AppNavHost] with a [FakeEventJoinSession] and a real
 * [ShadowBluetoothAdapter] standing in for radio power state — proves both
 * of Issue #123's acceptance criteria directly: the settled
 * Welcome → BluetoothPermission → Home/BluetoothOff flow, and the #194
 * restore-fix mirror for a since-powered-off radio.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AppNavHostTest {
    @get:Rule
    val composeTestRule = createAndroidComposeRule<ComponentActivity>()

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val shadowAdapter: ShadowBluetoothAdapter get() = shadowOf(BluetoothAdapter.getDefaultAdapter())
    private fun proofRecordStore() = ProofRecordStore(File(tempFolder.root, "proof-records-v1.json"))

    @Test
    fun deniedPermissionRoutesToDedicatedGuidanceWithoutEventCards() {
        OnboardingPreferences(context).hasCompletedOnboarding = false
        shadowAdapter.setEnabled(true)
        val session = FakeEventJoinSession(
            initialBluetoothPermissionState = BluetoothPermissionState.Denied,
        )

        composeTestRule.setContent {
            BeidAppTheme { AppNavHost(session, proofRecordStore()) }
        }

        composeTestRule.onNodeWithTag(WelcomeScreenTestTags.GET_STARTED_BUTTON).performClick()
        composeTestRule.onNodeWithTag(BluetoothPermissionScreenTestTags.CONTINUE_BUTTON).performClick()

        composeTestRule.onNodeWithTag(BluetoothDeniedScreenTestTags.OPEN_SETTINGS_BUTTON).assertIsDisplayed()
        composeTestRule.onNodeWithTag(EventJoinScreenTestTags.NEARBY_EVENT_LIST).assertDoesNotExist()
    }

    @Test
    fun undeterminedPermissionDoesNotAdvanceFromPermissionScreen() {
        OnboardingPreferences(context).hasCompletedOnboarding = false
        shadowAdapter.setEnabled(true)
        val session = FakeEventJoinSession(
            initialBluetoothPermissionState = BluetoothPermissionState.NotDetermined,
        )

        composeTestRule.setContent {
            BeidAppTheme { AppNavHost(session, proofRecordStore()) }
        }

        composeTestRule.onNodeWithTag(WelcomeScreenTestTags.GET_STARTED_BUTTON).performClick()
        composeTestRule.onNodeWithTag(BluetoothPermissionScreenTestTags.CONTINUE_BUTTON).performClick()

        composeTestRule.onNodeWithTag(BluetoothPermissionScreenTestTags.CONTINUE_BUTTON).assertIsDisplayed()
        composeTestRule.onNodeWithTag(EventJoinScreenTestTags.NEARBY_EVENT_LIST).assertDoesNotExist()
    }

    @Test
    fun grantedPermissionWithRadioOnRoutesToHome() {
        OnboardingPreferences(context).hasCompletedOnboarding = false
        shadowAdapter.setEnabled(true)
        val session = FakeEventJoinSession(
            initialBluetoothPermissionState = BluetoothPermissionState.Granted,
        )

        composeTestRule.setContent {
            BeidAppTheme { AppNavHost(session, proofRecordStore(), clockPreflight = { rememberUnansweredClockPreflight() }) }
        }

        composeTestRule.onNodeWithTag(WelcomeScreenTestTags.GET_STARTED_BUTTON).performClick()
        composeTestRule.onNodeWithTag(BluetoothPermissionScreenTestTags.CONTINUE_BUTTON).performClick()

        composeTestRule.onNodeWithTag(EventJoinScreenTestTags.NEARBY_EVENT_LIST).assertIsDisplayed()
    }

    @Test
    fun firstRunWalksWelcomeThroughBluetoothPermissionToBluetoothOffThenToHomeOnceRadioIsEnabled() {
        shadowAdapter.setEnabled(false)
        val session = FakeEventJoinSession()

        composeTestRule.setContent {
            BeidAppTheme { AppNavHost(session, proofRecordStore(), clockPreflight = { rememberUnansweredClockPreflight() }) }
        }

        // 1. Welcome -> tap Get Started -> BluetoothPermission screen shown.
        composeTestRule.onNodeWithTag(WelcomeScreenTestTags.GET_STARTED_BUTTON).performClick()
        composeTestRule.onNodeWithTag(BluetoothPermissionScreenTestTags.CONTINUE_BUTTON).assertIsDisplayed()

        // 2. Tap Continue (fake completes synchronously) with the shadow adapter
        // disabled -> lands on BluetoothOff, not Home.
        composeTestRule.onNodeWithTag(BluetoothPermissionScreenTestTags.CONTINUE_BUTTON).performClick()
        assertTrue(session.permissionRequested)
        composeTestRule.onNodeWithTag(BluetoothOffScreenTestTags.CHECK_AGAIN_BUTTON).assertIsDisplayed()

        // 3. On BluetoothOff, tap "Check again" while still disabled -> still on
        // BluetoothOff (no navigation).
        composeTestRule.onNodeWithTag(BluetoothOffScreenTestTags.CHECK_AGAIN_BUTTON).performClick()
        composeTestRule.onNodeWithTag(BluetoothOffScreenTestTags.CHECK_AGAIN_BUTTON).assertIsDisplayed()

        // 4. Enable the shadow adapter, tap "Check again" again -> lands on
        // the EventJoin/Home screen.
        shadowAdapter.setEnabled(true)
        composeTestRule.onNodeWithTag(BluetoothOffScreenTestTags.CHECK_AGAIN_BUTTON).performClick()
        composeTestRule.onNodeWithTag(EventJoinScreenTestTags.NEARBY_EVENT_LIST).assertIsDisplayed()
    }

    @Test
    fun restoringAnOnboardedUserWithARadioThatIsNowOffStartsDirectlyOnBluetoothOff() {
        OnboardingPreferences(context).hasCompletedOnboarding = true
        shadowAdapter.setEnabled(false)
        val session = FakeEventJoinSession()

        composeTestRule.setContent {
            BeidAppTheme { AppNavHost(session, proofRecordStore()) }
        }

        composeTestRule.onNodeWithTag(BluetoothOffScreenTestTags.OPEN_SETTINGS_BUTTON).assertIsDisplayed()
        composeTestRule.onNodeWithTag(WelcomeScreenTestTags.GET_STARTED_BUTTON).assertDoesNotExist()
    }

    @Test
    fun restoringAnOnboardedUserWithRadioOnStartsNearbyDiscoveryFromEventJoinEntry() {
        OnboardingPreferences(context).hasCompletedOnboarding = true
        shadowAdapter.setEnabled(true)
        val session = FakeEventJoinSession()

        composeTestRule.setContent {
            BeidAppTheme { AppNavHost(session, proofRecordStore(), clockPreflight = { rememberUnansweredClockPreflight() }) }
        }

        composeTestRule.onNodeWithTag(EventJoinScreenTestTags.NEARBY_EVENT_LIST).assertIsDisplayed()
        assertEquals(1, session.nearbyEventDiscoveryStartCalls)
    }

    @Test
    fun activeAccountHasNoStopBypassAndConfirmedScanStopStillEndsTheCurrentSession() {
        OnboardingPreferences(context).hasCompletedOnboarding = true
        shadowAdapter.setEnabled(true)
        val proofId = UUID.randomUUID()
        val recording = EventJoinUiState.Sensing(
            ScanPhase.Recording(ScanEventSession("ABC123"), peersVerified = 3),
        )
        val session = FakeEventJoinSession(initial = recording, currentProofId = proofId)
        session.markRecordingCeremonyShown()

        composeTestRule.setContent {
            BeidAppTheme { AppNavHost(session, proofRecordStore(), clockPreflight = { rememberUnansweredClockPreflight() }) }
        }

        composeTestRule.onNodeWithTag(EventJoinScreenTestTags.BIND_WALLET_BUTTON).assertExists()
        composeTestRule.onNodeWithTag(EventJoinScreenTestTags.ACCOUNT_ENTRY).performClick()

        // Account is open: its first row, the Bluetooth row, is on screen.
        composeTestRule.onNodeWithTag(AccountScreenTestTags.BLUETOOTH_ROW).assertIsDisplayed()
        composeTestRule.onNodeWithText(context.getString(R.string.account_leave_event_button)).assertDoesNotExist()
        assertEquals(0, session.leaveEventCallCount)

        composeTestRule.runOnUiThread { composeTestRule.activity.onBackPressedDispatcher.onBackPressed() }
        val close = composeTestRule.onNodeWithText(context.getString(R.string.scan_close))
        val confirmation = composeTestRule.onNodeWithText(context.getString(R.string.scan_stop_heading))
        close.assertIsDisplayed().performClick()
        confirmation.performScrollTo().assertIsDisplayed()
        assertEquals(0, session.leaveEventCallCount)

        composeTestRule.onNodeWithText(context.getString(R.string.scan_stop_keep_sensing))
            .performScrollTo().performClick()
        confirmation.assertDoesNotExist()
        close.assertIsDisplayed()
        assertEquals(recording, session.state.value)
        assertEquals(0, session.leaveEventCallCount)

        close.performClick()
        confirmation.performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText(context.getString(R.string.scan_stop_confirm))
            .performScrollTo().performClick()

        assertEquals(1, session.leaveEventCallCount)
    }

    @Test
    fun recordingWalletActionReachesTheInjectedProductionCallerSeam() {
        OnboardingPreferences(context).hasCompletedOnboarding = true
        shadowAdapter.setEnabled(true)
        val session = FakeEventJoinSession(
            EventJoinUiState.Sensing(ScanPhase.Recording(ScanEventSession("ABC123"), peersVerified = 3)),
        )
        session.markRecordingCeremonyShown()
        var walletStartCalls = 0

        composeTestRule.setContent {
            BeidAppTheme {
                AppNavHost(
                    session = session,
                    proofRecordStore = proofRecordStore(),
                    onStartWalletBinding = { walletStartCalls += 1 },
                    clockPreflight = { rememberUnansweredClockPreflight() },
                )
            }
        }

        composeTestRule.onNodeWithTag(EventJoinScreenTestTags.BIND_WALLET_BUTTON).performScrollTo().performClick()
        assertEquals(1, walletStartCalls)
    }

    // Records are reached from Home's Records tab since Account dropped its
    // Records row (owner decision 2026-12-23, iOS d1ef71a9). With no records
    // that tab shows its empty state. The full Records list's own empty state
    // has no route left; RecordsScreenTest covers it at the composable.
    @Test
    fun openingRecordsFromHomeShowsTheEmptyRecordsState() {
        OnboardingPreferences(context).hasCompletedOnboarding = true
        shadowAdapter.setEnabled(true)
        val session = FakeEventJoinSession()

        composeTestRule.setContent {
            BeidAppTheme { AppNavHost(session, proofRecordStore(), clockPreflight = { rememberUnansweredClockPreflight() }) }
        }

        composeTestRule.onNodeWithTag(HomeScreenTestTags.RECORDS_TAB).performClick()

        composeTestRule.onNodeWithTag(RecordsHomeScreenTestTags.EMPTY_STATE).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun openingTodayFromRecordsShowsTheSeparateDailySummaryEmptyState() {
        OnboardingPreferences(context).hasCompletedOnboarding = true
        shadowAdapter.setEnabled(true)

        composeTestRule.setContent {
            BeidAppTheme { AppNavHost(FakeEventJoinSession(), proofRecordStore(), clockPreflight = { rememberUnansweredClockPreflight() }) }
        }

        composeTestRule.onNodeWithTag(HomeScreenTestTags.RECORDS_TAB).performClick()
        composeTestRule.onNodeWithTag(RecordsHomeScreenTestTags.TODAY_CONTROL).performScrollTo().performClick()

        composeTestRule.onNodeWithTag(TodaySummaryScreenTestTags.EMPTY_STATE).assertIsDisplayed()
    }

    /** Tap-to-detail (beid#122), end-to-end through the real nav graph, not just the pure composable. */
    @Test
    fun tappingARecordRowFromRecordsOpensItsOwnDetailScreen() {
        OnboardingPreferences(context).hasCompletedOnboarding = true
        shadowAdapter.setEnabled(true)
        val session = FakeEventJoinSession()
        val store = proofRecordStore()
        val record = ProofRecord(
            id = UUID.randomUUID(),
            eventCode = "ETHTOKYO2026",
            createdAt = Instant.parse("2026-01-01T00:00:00Z"),
            peersVerified = 5,
            hasSelfProof = true,
            hasBinding = false,
        )
        store.add(record)

        composeTestRule.setContent {
            BeidAppTheme { AppNavHost(session, store, clockPreflight = { rememberUnansweredClockPreflight() }) }
        }

        // Home's Records tab -> BY EVENT -> the record's event -> its row.
        composeTestRule.onNodeWithTag(HomeScreenTestTags.RECORDS_TAB).performClick()
        composeTestRule.onNodeWithTag(RecordsHomeScreenTestTags.BY_EVENT_CONTROL).performScrollTo().performClick()
        composeTestRule.onNodeWithTag(RecordsHomeScreenTestTags.byEventRow(record.id)).performScrollTo().performClick()
        composeTestRule.onNodeWithTag(RecordsScreenTestTags.recordRow(record.id)).performClick()

        // The detail's Sigil slot (beid#722) leads the screen; scroll to the rows.
        composeTestRule.onNodeWithTag(RecordDetailScreenTestTags.SELF_PROOF_VALUE).performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag(RecordDetailScreenTestTags.BINDING_VALUE).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun compactAndPrimaryCodeEntryOnNowBothOpenManualEventCode() {
        OnboardingPreferences(context).hasCompletedOnboarding = true
        shadowAdapter.setEnabled(true)
        val session = FakeEventJoinSession()
        composeTestRule.setContent { BeidAppTheme { AppNavHost(session, proofRecordStore(), clockPreflight = { rememberUnansweredClockPreflight() }) } }

        composeTestRule.onNodeWithTag(EventJoinScreenTestTags.SUBMIT_BUTTON).assertDoesNotExist()
        // About sensing accompanies compact entry and disappears when entry becomes primary.
        composeTestRule.onNodeWithTag(NowScreenTestTags.HOW_SENSING_WORKS).assertExists()
        composeTestRule.onNodeWithTag(NowScreenTestTags.ENTER_CODE).performScrollTo().performClick()
        composeTestRule.onNodeWithTag(EventJoinScreenTestTags.SUBMIT_BUTTON).assertIsDisplayed()
        pressBack()

        composeTestRule.onNodeWithTag(EventJoinScreenTestTags.SUBMIT_BUTTON).assertDoesNotExist()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(31))
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag(NowScreenTestTags.HOW_SENSING_WORKS).assertDoesNotExist()
        composeTestRule.onNodeWithTag(NowScreenTestTags.ENTER_CODE).performScrollTo().performClick()

        composeTestRule.onNodeWithTag(EventJoinScreenTestTags.SUBMIT_BUTTON).assertIsDisplayed()
    }

    @Test
    fun venueBroadcastEntryStartsTheExplicitVenueActivity() {
        OnboardingPreferences(context).hasCompletedOnboarding = true
        shadowAdapter.setEnabled(true)

        composeTestRule.setContent {
            BeidAppTheme { AppNavHost(FakeEventJoinSession(), proofRecordStore(), clockPreflight = { rememberUnansweredClockPreflight() }) }
        }

        composeTestRule.onNodeWithTag(EventJoinScreenTestTags.ACCOUNT_ENTRY).performClick()
        composeTestRule
            .onNodeWithTag(AccountScreenTestTags.VENUE_BROADCAST_BUTTON)
            .performScrollTo()
            .performClick()

        assertEquals(
            VenueActivity::class.java.name,
            shadowOf(ApplicationProvider.getApplicationContext<Application>()).nextStartedActivity.component?.className,
        )
    }

    private fun pressBack() {
        composeTestRule.runOnUiThread { composeTestRule.activity.onBackPressedDispatcher.onBackPressed() }
        composeTestRule.waitForIdle()
    }

    // iOS presents About sensing as a sheet over Welcome; Android pushes the
    // route, and Back returns to Welcome with onboarding where it was.
    @Test
    fun welcomeHowItWorksOpensAboutSensingAndBackReturnsToWelcome() {
        OnboardingPreferences(context).hasCompletedOnboarding = false
        shadowAdapter.setEnabled(true)
        composeTestRule.setContent {
            BeidAppTheme {
                AppNavHost(
                    FakeEventJoinSession(initialBluetoothPermissionState = BluetoothPermissionState.NotDetermined),
                    proofRecordStore(),
                )
            }
        }

        composeTestRule.onNodeWithTag(WelcomeScreenTestTags.HOW_IT_WORKS).performScrollTo().performClick()
        composeTestRule.onNodeWithTag(AboutSensingScreenTestTags.TITLE).assertIsDisplayed()
        composeTestRule.onNodeWithTag(WelcomeScreenTestTags.GET_STARTED_BUTTON).assertDoesNotExist()

        pressBack()

        composeTestRule.onNodeWithTag(WelcomeScreenTestTags.GET_STARTED_BUTTON).assertIsDisplayed()
        composeTestRule.onNodeWithTag(AboutSensingScreenTestTags.TITLE).assertDoesNotExist()
    }

    // The route feeds the sending line from session.reportSending. The fake
    // session, like a coordinator without a sender, has none, so the line is
    // the one today's main shows (#1230). Reached from Welcome, not Home.
    @Test
    fun aboutSensingWithoutASenderReadsSendingIsOffInThisVersion() {
        OnboardingPreferences(context).hasCompletedOnboarding = false
        shadowAdapter.setEnabled(true)
        val session = FakeEventJoinSession(initialBluetoothPermissionState = BluetoothPermissionState.NotDetermined)
        assertEquals(null, session.reportSending)
        composeTestRule.setContent { BeidAppTheme { AppNavHost(session, proofRecordStore()) } }

        composeTestRule.onNodeWithTag(WelcomeScreenTestTags.HOW_IT_WORKS).performScrollTo().performClick()

        composeTestRule.onNodeWithTag(AboutSensingScreenTestTags.SENDING_STATUS)
            .performScrollTo()
            .assertTextEquals("SENDING", "Sending is off in this version.", "Sending details are not available here.")
    }

    // About sensing is never redirected by the Bluetooth route check, so a
    // denied permission does not pull a reader off it before onboarding ends.
    @Test
    fun aboutSensingFromWelcomeStaysOpenWithADeniedPermission() {
        OnboardingPreferences(context).hasCompletedOnboarding = false
        shadowAdapter.setEnabled(true)
        composeTestRule.setContent {
            BeidAppTheme {
                AppNavHost(
                    FakeEventJoinSession(initialBluetoothPermissionState = BluetoothPermissionState.Denied),
                    proofRecordStore(),
                )
            }
        }

        composeTestRule.onNodeWithTag(WelcomeScreenTestTags.HOW_IT_WORKS).performScrollTo().performClick()

        composeTestRule.onNodeWithTag(AboutSensingScreenTestTags.TITLE).assertIsDisplayed()
        composeTestRule.onNodeWithTag(BluetoothDeniedScreenTestTags.OPEN_SETTINGS_BUTTON).assertDoesNotExist()
    }

    @Test
    fun accountAboutSensingOpensAboutSensingAndBackReturnsToAccount() {
        OnboardingPreferences(context).hasCompletedOnboarding = true
        shadowAdapter.setEnabled(true)
        composeTestRule.setContent {
            BeidAppTheme { AppNavHost(FakeEventJoinSession(), proofRecordStore(), clockPreflight = { rememberUnansweredClockPreflight() }) }
        }

        composeTestRule.onNodeWithTag(EventJoinScreenTestTags.ACCOUNT_ENTRY).performClick()
        composeTestRule.onNodeWithTag(AccountScreenTestTags.ABOUT_SENSING_BUTTON).performScrollTo().performClick()
        composeTestRule.onNodeWithTag(AboutSensingScreenTestTags.TITLE).assertIsDisplayed()

        pressBack()

        composeTestRule.onNodeWithTag(AccountScreenTestTags.ABOUT_SENSING_BUTTON).assertExists()
        composeTestRule.onNodeWithTag(AboutSensingScreenTestTags.TITLE).assertDoesNotExist()
    }

    // iOS AccountBluetoothRow observes the radio: turning Bluetooth off while
    // Account is open turns the row into "Off · Fix", which opens Settings.
    @Test
    fun accountBluetoothRowFollowsTheRadioAndOpensBluetoothSettings() {
        OnboardingPreferences(context).hasCompletedOnboarding = true
        shadowAdapter.setEnabled(true)
        composeTestRule.setContent {
            BeidAppTheme { AppNavHost(FakeEventJoinSession(), proofRecordStore(), clockPreflight = { rememberUnansweredClockPreflight() }) }
        }
        composeTestRule.onNodeWithTag(EventJoinScreenTestTags.ACCOUNT_ENTRY).performClick()
        composeTestRule.onNodeWithTag(AccountScreenTestTags.BLUETOOTH_STATUS_TEXT).assertTextEquals("Active")

        shadowAdapter.setEnabled(false)
        context.sendBroadcast(
            Intent(BluetoothAdapter.ACTION_STATE_CHANGED).putExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.STATE_OFF),
        )
        ShadowLooper.idleMainLooper()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag(AccountScreenTestTags.BLUETOOTH_ROW)
            .assertContentDescriptionEquals("Open Bluetooth Settings")
            .performClick()
        val started = shadowOf(ApplicationProvider.getApplicationContext<Application>()).nextStartedActivity
            ?: shadowOf(composeTestRule.activity).nextStartedActivity
        assertEquals(Settings.ACTION_BLUETOOTH_SETTINGS, started?.action)
    }
}
