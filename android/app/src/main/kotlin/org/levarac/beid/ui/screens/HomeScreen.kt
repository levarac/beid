package org.levarac.beid.ui.screens

import android.os.SystemClock
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Sensors
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.withResumed
import androidx.lifecycle.viewmodel.compose.viewModel
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.levarac.beid.BuildConfig
import org.levarac.beid.R
import org.levarac.beid.shared.sensing.ArrivalStage
import org.levarac.beid.navigation.HomeStandbyViewModel
import org.levarac.beid.navigation.HomeTab
import org.levarac.beid.persistence.ProofRecordStore
import org.levarac.beid.persistence.SigilPresenceStore
import org.levarac.beid.sensing.ClockPreflightController
import org.levarac.beid.sensing.EventJoinSession
import org.levarac.beid.sensing.LocalHomeBluetoothStatus
import org.levarac.beid.sensing.OperatorDateHeaderSource
import org.levarac.beid.sensing.operatorOriginOrNull
import org.levarac.beid.ui.theme.BeidTheme

/** Compose test tags for the Home shell; not user-facing copy. */
object HomeScreenTestTags {
    /** The shell itself, present on both tabs. */
    const val ROOT = "collection_home"
    const val NOW_TAB = "home_tab_now"
    const val RECORDS_TAB = "home_tab_records"
}

/** The production clock check of beid#464: it asks the operator for its date over the network. */
@Composable
internal fun rememberOperatorClockPreflight(): ClockPreflightController = remember {
    ClockPreflightController(
        OperatorDateHeaderSource(operatorOriginOrNull(BuildConfig.EVENT_CODE_LOOKUP_URL_TEMPLATE)),
    )
}

/**
 * Home after iOS #795 (`CollectionHomeView`): two tabs, Now and Records, with
 * Account in the top bar on both.
 *
 * Owns the one [EventJoinViewModel] that Now and the Sensing details page
 * pushed over it share ([SensingDetailsRoute]), and the
 * [HomeStandbyViewModel] that decides when nearby discovery runs. Both are
 * scoped to the Home back-stack entry, whose lifecycle is RESUMED only while
 * Home is the top destination of a resumed Activity — that one signal is the
 * gate's "visible and active" input, so pushing Sensing details, Account,
 * event-code entry or a record over Home, or backgrounding the app, stops discovery and resets the
 * 30-second wait. After a Stop the gate stays closed until the session's stop
 * result is cleared.
 *
 * Bluetooth comes from [LocalHomeBluetoothStatus], which `AppNavHost`
 * provides from its live `BluetoothStateMonitor`. Its `isRadioOff` flow feeds
 * both the inline Bluetooth-off block and the standby gate, so the radio
 * changing while Home stays resumed reaches both; FIX and OPEN SETTINGS are
 * its actions. Without a provider (a test or preview composing Home outside
 * `AppNavHost`) the radio counts as not off: no block, and Bluetooth never
 * closes the gate — the same "show no block" rule the status type documents.
 */
@Composable
fun HomeRoute(
    session: EventJoinSession,
    proofRecordStore: ProofRecordStore,
    selectedTab: HomeTab,
    onSelectTab: (HomeTab) -> Unit,
    onOpenAccount: () -> Unit,
    onOpenSensingDetails: () -> Unit,
    onOpenEventCodeEntry: () -> Unit,
    onOpenRecord: (UUID) -> Unit,
    onOpenToday: () -> Unit,
    onOpenByEvent: () -> Unit,
    /** beid#464. Sensing details builds the same ViewModel, so the caller owns this. */
    clockPreflight: ClockPreflightController,
    standbyUptimeMillis: () -> Long = SystemClock::uptimeMillis,
    /** beid#722: stored Sigil rows for the Records tab; `null` draws every record's ring. */
    sigilPresenceStore: SigilPresenceStore? = null,
    /**
     * The question about reports that already wait, if the host has one to ask.
     * The question before a join takes its place, so that there is never more than one,
     * and it waits until a stop screen is done.
     */
    waitingQuestion: @Composable () -> Unit = {},
) {
    val viewModel: EventJoinViewModel = viewModel(factory = EventJoinViewModel.Factory(session, clockPreflight))
    val standbyViewModel: HomeStandbyViewModel =
        viewModel(factory = HomeStandbyViewModel.Factory(session, standbyUptimeMillis))
    val uiState by viewModel.uiState.collectAsState()
    val radarPeers by session.radarPeers.collectAsState()
    // Read live on Now's own tick: RSSI samples move it without a republish.
    val radarPeerLastHeardAtMillis: (String) -> Long? = remember(session) { session::radarPeerLastHeardAtMillis }
    val standby by standbyViewModel.presentation.collectAsState()

    val currentOnOpenSensingDetails by rememberUpdatedState(onOpenSensingDetails)
    LaunchedEffect(viewModel) { viewModel.joinStarted.collect { currentOnOpenSensingDetails() } }

    // A stop screen belongs to Sensing details. When that page was left before the
    // result came, Home opens it again. Home is also composed while another page
    // slides over it or away, but RESUMED only when it is on top, so it never
    // pushes a second page.
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(viewModel, lifecycleOwner, uiState.stopScreenPresented) {
        if (uiState.stopScreenPresented) lifecycleOwner.lifecycle.withResumed { currentOnOpenSensingDetails() }
    }

    val liveRecord by session.liveRecordStatus.collectAsState()
    val records by proofRecordStore.recordsFlow.collectAsState()
    val stopRecord = uiState.scanStopResult?.recordId?.let { id -> records.firstOrNull { it.id == id } }

    LaunchedEffect(selectedTab) { standbyViewModel.onTabSelected(selectedTab) }

    val bluetoothStatus = LocalHomeBluetoothStatus.current
    val isRadioOff: StateFlow<Boolean> = remember(bluetoothStatus) { bluetoothStatus?.isRadioOff ?: MutableStateFlow(false) }
    val bluetoothOff by isRadioOff.collectAsState()
    // Collected for the gate directly rather than through recomposition, so a
    // radio change closes or reopens it as soon as the flow emits.
    LaunchedEffect(standbyViewModel, isRadioOff) { isRadioOff.collect { standbyViewModel.onBluetoothOffChanged(it) } }

    DisposableEffect(lifecycleOwner, standbyViewModel) {
        val lifecycle = lifecycleOwner.lifecycle
        val observer = LifecycleEventObserver { _, _ ->
            standbyViewModel.onRootResumedChanged(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            standbyViewModel.onRootResumedChanged(false)
        }
    }

    HomeContent(
        selectedTab = selectedTab,
        onSelectTab = onSelectTab,
        onOpenAccount = onOpenAccount,
        nowContent = { contentModifier ->
            val arrival = session.opening?.state?.collectAsState()?.value
            if (lifecycleOwner.lifecycle.currentState == Lifecycle.State.RESUMED) {
                uiState.stopConfirmation?.let {
                    StopSensingQuestion(it, onStop = viewModel::confirmStopSensing, onCancel = viewModel::keepSensing)
                }
            }
            NowContent(
                recordFinished = arrival?.stage == ArrivalStage.FINISHED,
                onStop = viewModel::requestScanClose,
                picture = firstMomentsFor(session.opening, stopRecord?.id),
                state = uiState,
                standby = standby,
                bluetoothOff = bluetoothOff,
                onJoinNearbyEvent = viewModel::joinNearbyEvent,
                onOpenCodeEntry = onOpenEventCodeEntry,
                onOpenDetails = onOpenSensingDetails,
                onFixBluetooth = { bluetoothStatus?.onFix?.invoke() },
                onOpenBluetoothSettings = { bluetoothStatus?.onOpenSettings?.invoke() },
                onOpenSettings = viewModel::openAppSettings,
                onRetryClockPreflight = viewModel::retryClockPreflight,
                liveRecord = liveRecord,
                stopRecord = stopRecord,
                onViewRecord = onOpenRecord,
                onLookForEvents = viewModel::clearScanStopResult,
                radarPeers = radarPeers,
                radarPeerLastHeardAtMillis = radarPeerLastHeardAtMillis,
                modifier = contentModifier,
            )
        },
        recordsContent = { contentModifier ->
            RecordsHomeRoute(
                proofRecordStore = proofRecordStore,
                onOpenRecord = onOpenRecord,
                onOpenToday = onOpenToday,
                onOpenByEvent = onOpenByEvent,
                modifier = contentModifier,
                sigilPresenceStore = sigilPresenceStore,
            )
        },
    )
    if (uiState.asksToSendBeforeJoin) {
        SendBeforeJoinDialog(session, viewModel)
    } else if (!uiState.stopScreenPresented) {
        waitingQuestion()
    }
}

/**
 * The stateless shell: an OS-standard top bar holding Account, and the
 * Material 3 navigation bar standing in
 * for iOS's `TabView` (DESIGN.md, 1.1 screen specification: the Now / Records
 * tab bar is an OS-standard control with system symbols and titles). Colors
 * come from [BeidTheme] roles; the tab labels keep the system font.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeContent(
    selectedTab: HomeTab,
    onSelectTab: (HomeTab) -> Unit,
    onOpenAccount: () -> Unit,
    nowContent: @Composable (Modifier) -> Unit,
    recordsContent: @Composable (Modifier) -> Unit,
) {
    val colors = BeidTheme.colors
    Scaffold(
        modifier = Modifier.testTag(HomeScreenTestTags.ROOT),
        containerColor = colors.surfaceCanvas,
        topBar = {
            TopAppBar(
                title = {},
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = colors.surfaceCanvas,
                    actionIconContentColor = colors.textPrimary,
                ),
                actions = {
                    IconButton(
                        onClick = onOpenAccount,
                        modifier = Modifier.testTag(EventJoinScreenTestTags.ACCOUNT_ENTRY),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.AccountCircle,
                            contentDescription = stringResource(R.string.home_account_title),
                        )
                    }
                },
            )
        },
        bottomBar = {
            NavigationBar(containerColor = colors.surfaceCanvas, contentColor = colors.textPrimary) {
                HomeTabItem(
                    selected = selectedTab == HomeTab.Now,
                    onClick = { onSelectTab(HomeTab.Now) },
                    icon = Icons.Filled.Sensors,
                    label = stringResource(R.string.home_now_title),
                    testTag = HomeScreenTestTags.NOW_TAB,
                )
                HomeTabItem(
                    selected = selectedTab == HomeTab.Records,
                    onClick = { onSelectTab(HomeTab.Records) },
                    icon = Icons.Filled.GridView,
                    label = stringResource(R.string.records_title),
                    testTag = HomeScreenTestTags.RECORDS_TAB,
                )
            }
        },
    ) { innerPadding ->
        val contentModifier = Modifier.padding(innerPadding).consumeWindowInsets(innerPadding)
        when (selectedTab) {
            HomeTab.Now -> nowContent(contentModifier)
            HomeTab.Records -> recordsContent(contentModifier)
        }
    }
}

@Composable
private fun RowScope.HomeTabItem(
    selected: Boolean,
    onClick: () -> Unit,
    icon: ImageVector,
    label: String,
    testTag: String,
) {
    val colors = BeidTheme.colors
    NavigationBarItem(
        selected = selected,
        onClick = onClick,
        // The label names the tab; the symbol is decorative, as iOS `Label` reads its title.
        icon = { Icon(imageVector = icon, contentDescription = null) },
        label = {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Default),
            )
        },
        colors = NavigationBarItemDefaults.colors(
            selectedIconColor = colors.textPrimary,
            selectedTextColor = colors.textPrimary,
            indicatorColor = colors.surfaceTile,
            unselectedIconColor = colors.textSecondary,
            unselectedTextColor = colors.textSecondary,
        ),
        modifier = Modifier.testTag(testTag),
    )
}
