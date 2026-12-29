package org.levarac.beid.navigation

import android.content.Intent
import android.content.ActivityNotFoundException
import android.widget.Toast
import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import java.util.UUID
import org.levarac.beid.onboarding.OnboardingPreferences
import org.levarac.beid.persistence.ProofRecordStore
import org.levarac.beid.persistence.SessionAggregateSnapshotStore
import org.levarac.beid.persistence.SigilPresenceStore
import org.levarac.beid.sensing.BluetoothPermissionState
import org.levarac.beid.sensing.BluetoothRadioMonitor
import org.levarac.beid.sensing.BluetoothRouteScreen
import org.levarac.beid.sensing.BluetoothRouteTarget
import org.levarac.beid.sensing.BluetoothStateMonitor
import org.levarac.beid.sensing.ClockPreflightController
import org.levarac.beid.sensing.HomeBluetoothStatus
import org.levarac.beid.sensing.LocalHomeBluetoothStatus
import org.levarac.beid.sensing.bluetoothRouteFor
import org.levarac.beid.sensing.EventJoinSession
import org.levarac.beid.sensing.EventJoinUiState
import org.levarac.beid.shared.event.SuggestedEvents
import org.levarac.beid.ui.screens.AboutSensingRoute
import org.levarac.beid.ui.screens.AccountRoute
import org.levarac.beid.ui.screens.BluetoothDeniedScreen
import org.levarac.beid.ui.screens.BluetoothOffScreen
import org.levarac.beid.ui.screens.BluetoothPermissionScreen
import org.levarac.beid.ui.screens.EventJoinViewModel
import org.levarac.beid.ui.screens.HomeRoute
import org.levarac.beid.ui.screens.ManualEventCodeRoute
import org.levarac.beid.ui.screens.RecordDetailRoute
import org.levarac.beid.ui.screens.RecordsByEventRoute
import org.levarac.beid.ui.screens.RecordsRoute
import org.levarac.beid.ui.screens.SendObservationsDialog
import org.levarac.beid.ui.screens.SensingDetailsRoute
import org.levarac.beid.ui.screens.TodaySummaryRoute
import org.levarac.beid.ui.screens.WelcomeScreen
import org.levarac.beid.ui.screens.openPrivacyPolicy
import org.levarac.beid.ui.screens.rememberOperatorClockPreflight
import org.levarac.beid.venue.VenueActivity
import org.levarac.beid.R
import org.levarac.beid.support.SupportDiagnostics
import org.levarac.beid.support.supportShareIntent

/**
 * Root navigation scaffold — the Compose-Navigation equivalent of iOS's
 * `RootView` + `AppCoordinator`. Onboarding (Welcome → BluetoothPermission →
 * Home/BluetoothOff/BluetoothDenied) mirrors `AppCoordinator`'s guestFirst path
 * (`beginOnboarding()` → `requestBluetoothPermission()` →
 * `evaluateBluetoothState()`). [Screen.Home] is the Now / Records tab shell of
 * iOS #795; nearby discovery runs only while its Now tab is visible and active.
 * A session's live scan flow is [Screen.SensingDetails], pushed over it.
 *
 * Start-destination resolution mirrors iOS's #194 restore fix
 * (`AppCoordinator.restoreAfterOnboarding()`): a user who already completed
 * onboarding but whose radio is now off must land on [Screen.BluetoothOff],
 * not be dropped on Home with a dead radio.
 */
@Composable
fun AppNavHost(
    session: EventJoinSession,
    proofRecordStore: ProofRecordStore,
    sessionAggregateSnapshotStore: SessionAggregateSnapshotStore? = null,
    sigilPresenceStore: SigilPresenceStore? = null,
    /** Only the real app supplies a network reader. Tests can supply a fixture or omit it. */
    loadSuggestedEvents: (suspend () -> SuggestedEvents)? = null,
    /** The clock check of Home and Sensing details. Tests pass one that needs no network. */
    clockPreflight: @Composable () -> ClockPreflightController = { rememberOperatorClockPreflight() },
) {
    val context = LocalContext.current
    val navController = rememberNavController()
    val onboardingPreferences = remember { OnboardingPreferences(context) }
    val radioMonitor = remember { BluetoothRadioMonitor(context) }
    // One controller for Home's EventJoinViewModel, whichever page creates it:
    // a restored back stack can compose Sensing details before Home.
    val homeClockPreflight = clockPreflight()
    val supportDiagnostics: SupportDiagnostics = viewModel()
    LaunchedEffect(session) {
        session.state.collect { supportDiagnostics.accept(it) }
    }

    val startDestination = remember {
        when {
            !onboardingPreferences.hasCompletedOnboarding -> Screen.Welcome.route
            session.bluetoothPermissionState == BluetoothPermissionState.Denied -> Screen.BluetoothDenied.route
            !radioMonitor.isOn -> Screen.BluetoothOff.route
            else -> Screen.Home.route
        }
    }

    val handleBluetoothPermissionResult: (BluetoothPermissionState) -> Unit = { permissionState ->
        when (permissionState) {
            BluetoothPermissionState.Denied -> {
                onboardingPreferences.hasCompletedOnboarding = true
                navigateClearingOnboarding(navController, Screen.BluetoothDenied.route)
            }
            BluetoothPermissionState.NotDetermined -> Unit
            BluetoothPermissionState.Granted -> {
                onboardingPreferences.hasCompletedOnboarding = true
                val next = if (radioMonitor.isOn) Screen.Home.route else Screen.BluetoothOff.route
                navigateClearingOnboarding(navController, next)
            }
        }
    }

    val currentPermissionResultHandler by rememberUpdatedState(handleBluetoothPermissionResult)
    DisposableEffect(session) {
        session.bindBluetoothPermissionResult { currentPermissionResultHandler(it) }
        onDispose { session.bindBluetoothPermissionResult(null) }
    }

    // Live Bluetooth state after onboarding. The decision is
    // `bluetoothRouteFor`; this only feeds it and performs the route.
    val currentSession by rememberUpdatedState(session)
    val bluetoothState = remember { BluetoothStateMonitor(context) { currentSession.refreshBluetoothPermissionState() } }
    DisposableEffect(bluetoothState) {
        bluetoothState.start()
        onDispose { bluetoothState.stop() }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { bluetoothState.refresh() }
    val currentRoute = navController.currentBackStackEntryAsState().value?.destination?.route
    val availability by bluetoothState.availability.collectAsState()
    LaunchedEffect(currentRoute, availability) {
        val screen = bluetoothRouteScreenOf(currentRoute) ?: return@LaunchedEffect
        // A restored back stack or a route change may predate the last read.
        bluetoothState.refresh()
        val target = bluetoothRouteFor(screen, bluetoothState.availability.value) ?: return@LaunchedEffect
        navigateClearingOnboarding(navController, target.route)
    }
    val radioOn = bluetoothState.state.collectAsState().value.radioOn
    // Account's Bluetooth row follows the radio while shown (iOS AccountBluetoothRow).
    val radioOff by bluetoothState.isRadioOff.collectAsState()
    LaunchedEffect(session, radioOn) { session.onBluetoothRadioChanged(radioOn) }

    val openBluetoothSettings: () -> Unit = {
        context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
    }
    val homeBluetoothStatus = remember(bluetoothState) {
        HomeBluetoothStatus(
            isRadioOff = bluetoothState.isRadioOff,
            // iOS sets `coordinator.screen = .bluetoothOff`, a root switch,
            // so Home is not kept underneath; "Check again" returns
            // to a fresh Home the same way onboarding reaches it.
            onFix = { navigateClearingOnboarding(navController, Screen.BluetoothOff.route) },
            onOpenSettings = openBluetoothSettings,
        )
    }

    val openAboutSensing: () -> Unit = { navController.navigate(Screen.AboutSensing.route) }

    val appLifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val waitingQuestion: @Composable () -> Unit = {
        if (appLifecycleState == Lifecycle.State.RESUMED && mayAskAboutWaitingReports(currentRoute)) {
            WaitingReportsQuestion(session)
        }
    }

    val openSensingDetails: () -> Unit = {
        navController.navigate(Screen.SensingDetails.route) {
            popUpTo(Screen.Home.route)
            launchSingleTop = true
        }
    }
    // iOS `startSensingAfterSuccessfulJoin`: from either code entry, Now is what Back returns to.
    val openSensingDetailsFromCodeEntry: () -> Unit = {
        navController.getBackStackEntry(Screen.Home.route).savedStateHandle[HOME_TAB_KEY] = HomeTab.Now
        openSensingDetails()
    }

    CompositionLocalProvider(
        LocalHomeBluetoothStatus provides homeBluetoothStatus,
        LocalOpenAboutSensing provides openAboutSensing,
    ) {
        NavHost(navController = navController, startDestination = startDestination) {
            composable(Screen.Welcome.route) {
                WelcomeScreen(
                    onGetStarted = { navController.navigate(Screen.BluetoothPermission.route) },
                    onHowItWorks = openAboutSensing,
                )
            }

            composable(Screen.BluetoothPermission.route) {
                BluetoothPermissionScreen(
                    onContinue = {
                        session.requestBluetoothPermission(handleBluetoothPermissionResult)
                    },
                )
            }

            composable(Screen.BluetoothDenied.route) {
                // Granting in Settings returns on the next resume through the
                // route check above (DECISIONS 2026-11-19); there is no re-check button.
                BluetoothDeniedScreen(onOpenSettings = { session.openAppSettings() })
            }

            composable(Screen.BluetoothOff.route) {
                BluetoothOffScreen(
                    onOpenSettings = openBluetoothSettings,
                    onCheckAgain = {
                        if (radioMonitor.isOn) {
                            navigateClearingOnboarding(navController, Screen.Home.route)
                        }
                        // Still off: no-op, stay on this screen — matches iOS, which
                        // doesn't message failure either.
                    },
                )
            }

            composable(Screen.EventJoin.route) {
                LaunchedEffect(Unit) {
                    navController.navigate(Screen.Home.route) {
                        popUpTo(Screen.EventJoin.route) { inclusive = true }
                        launchSingleTop = true
                    }
                }
            }

            composable(Screen.Home.route) { entry ->
                val selectedTab by entry.savedStateHandle.getStateFlow(HOME_TAB_KEY, HomeTab.Now).collectAsState()
                HomeRoute(
                    session,
                    proofRecordStore,
                    selectedTab = selectedTab,
                    onSelectTab = { entry.savedStateHandle[HOME_TAB_KEY] = it },
                    onOpenSensingDetails = openSensingDetails,
                    onOpenAccount = { navController.navigate(Screen.Account.route) },
                    onOpenEventCodeEntry = { navController.navigate(Screen.HomeEventCode.route) },
                    onOpenRecord = { navController.navigate(Screen.RecordDetail.route(it)) },
                    onOpenToday = { navController.navigate(Screen.TodaySummary.route) },
                    onOpenByEvent = { navController.navigate(Screen.RecordsByEvent.route) },
                    clockPreflight = homeClockPreflight,
                    sigilPresenceStore = sigilPresenceStore,
                    // Home stays composed while it fades out, and then the next screen asks.
                    waitingQuestion = { if (currentRoute == Screen.Home.route) waitingQuestion() },
                )
            }

            composable(Screen.SensingDetails.route) { entry ->
                // Held rather than looked up again: a root switch destroys Home's
                // entry while this page is still animating out.
                val viewModel = remember(entry) {
                    ViewModelProvider(
                        navController.getBackStackEntry(Screen.Home.route),
                        EventJoinViewModel.Factory(session, homeClockPreflight),
                    )[EventJoinViewModel::class.java]
                }
                SensingDetailsRoute(
                    viewModel = viewModel,
                    session = session,
                    // Named, so a second call after the page has gone pops nothing else.
                    onClose = { navController.popBackStack(Screen.SensingDetails.route, inclusive = true) },
                    onOpenEventCodeEntry = { navController.navigate(Screen.HomeEventCode.route) },
                    onOpenBluetoothSettings = openBluetoothSettings,
                )
            }

            composable(Screen.Account.route) {
                val supportShareTitle = stringResource(R.string.account_support_share)
                AccountRoute(
                    onOpenAboutSensing = openAboutSensing,
                    isBluetoothOn = !radioOff,
                    onOpenBluetoothSettings = openBluetoothSettings,
                    onOpenVenue = { context.startActivity(VenueActivity.createIntent(context)) },
                    onShareSupport = {
                        try {
                            context.startActivity(supportShareIntent(
                                supportDiagnostics.exportJson(),
                                supportShareTitle,
                            ))
                        } catch (_: ActivityNotFoundException) {
                            Toast.makeText(context, R.string.account_support_unavailable, Toast.LENGTH_LONG).show()
                        }
                    },
                    reportSending = session.reportSending,
                )
            }

            // Content only, like the other pushed screens: no top bar, system Back.
            composable(Screen.AboutSensing.route) {
                AboutSensingRoute(session.reportSending)
            }

            composable(Screen.ManualEventCode.route) {
                ManualEventCodeRoute(
                    session,
                    onBack = { navController.popBackStack() },
                    onJoined = openSensingDetailsFromCodeEntry,
                    loadSuggestedEvents = loadSuggestedEvents,
                    onOpenBluetoothSettings = openBluetoothSettings,
                )
            }

            composable(Screen.HomeEventCode.route) {
                ManualEventCodeRoute(
                    session,
                    onBack = { navController.popBackStack() },
                    onJoined = openSensingDetailsFromCodeEntry,
                    loadSuggestedEvents = loadSuggestedEvents,
                    onOpenBluetoothSettings = openBluetoothSettings,
                )
            }

            // Content only, like the other pushed record screens: no top bar, system Back.
            composable(Screen.RecordsByEvent.route) {
                RecordsByEventRoute(
                    proofRecordStore,
                    onOpenEventRecords = { navController.navigate(Screen.EventRecords.route(it)) },
                    sigilPresenceStore = sigilPresenceStore,
                )
            }

            composable(Screen.Records.route) {
                RecordsRoute(
                    proofRecordStore,
                    onOpenToday = { navController.navigate(Screen.TodaySummary.route) },
                    onOpenDetail = { recordId -> navController.navigate(Screen.RecordDetail.route(recordId)) },
                )
            }

            composable(Screen.TodaySummary.route) {
                TodaySummaryRoute(proofRecordStore, session.reportSending)
            }

            composable(
                route = Screen.EventRecords.route,
                arguments = listOf(navArgument(Screen.EventRecords.ANCHOR_ID_ARG) { type = NavType.StringType }),
            ) { entry ->
                val anchorId = UUID.fromString(requireNotNull(entry.arguments?.getString(Screen.EventRecords.ANCHOR_ID_ARG)))
                RecordsRoute(
                    proofRecordStore,
                    onOpenToday = { navController.navigate(Screen.TodaySummary.route) },
                    onOpenDetail = { navController.navigate(Screen.RecordDetail.route(it)) },
                    eventGroupAnchorId = anchorId,
                    sigilPresenceStore = sigilPresenceStore,
                )
            }

            composable(
                route = Screen.RecordDetail.route,
                arguments = listOf(navArgument(Screen.RecordDetail.RECORD_ID_ARG) { type = NavType.StringType }),
            ) { backStackEntry ->
                val recordIdArg = requireNotNull(
                    backStackEntry.arguments?.getString(Screen.RecordDetail.RECORD_ID_ARG),
                )
                RecordDetailRoute(
                    proofRecordStore,
                    sessionAggregateSnapshotStore,
                    recordId = UUID.fromString(recordIdArg),
                    onRecordNotFound = { navController.popBackStack() },
                    sigilPresenceStore = sigilPresenceStore,
                )
            }
        }
    }
    // Home shows it itself, because only Home knows whether it asks before a join.
    if (currentRoute != Screen.Home.route) waitingQuestion()
}

/**
 * The screens on which beid may ask about reports that already wait to be sent.
 * iOS `FirstUploadNoticePresenter.canPresent` names the ones without it; a
 * screen that is new here asks nothing until it is added.
 */
private fun mayAskAboutWaitingReports(route: String?): Boolean = when (route) {
    Screen.Home.route,
    Screen.Records.route,
    Screen.RecordsByEvent.route,
    Screen.EventRecords.route,
    Screen.RecordDetail.route,
    Screen.TodaySummary.route,
    -> true

    else -> false
}

/**
 * "Send observations?" for reports that already wait (beid#951). It is hidden
 * while a join runs or a session senses. Hiding it answers nothing, so it
 * returns afterwards.
 *
 * A yes that cannot be stored leaves the question open. One presentation takes
 * only one answer, so each answer starts a new one.
 */
@Composable
private fun WaitingReportsQuestion(session: EventJoinSession) {
    val sending = session.reportSending ?: return
    val context = LocalContext.current
    val isAsking = sending.choice.collectAsState().value.isAsking
    val holdsEarlierObservations by sending.holdsEarlierObservations.collectAsState()
    var presentation by remember { mutableIntStateOf(0) }
    val isBusy = when (session.state.collectAsState().value) {
        EventJoinUiState.RequestingPermission,
        EventJoinUiState.VerifyingRegistry,
        is EventJoinUiState.Sensing,
        -> true

        else -> false
    }
    if (!isAsking || isBusy) return
    key(presentation) {
        SendObservationsDialog(
            joining = false,
            onAllow = {
                sending.answer(allows = true)
                presentation++
            },
            onNotNow = {
                sending.answer(allows = false)
                presentation++
            },
            onOpenPrivacyPolicy = { openPrivacyPolicy(context) },
            holdsEarlierObservations = holdsEarlierObservations,
        )
    }
}

/** Home's selected tab, in its entry's saved state so that a code join can select Now. */
private const val HOME_TAB_KEY = "home_tab"

private fun bluetoothRouteScreenOf(route: String?): BluetoothRouteScreen? = when (route) {
    // About sensing is an explainer reachable before onboarding ends (from
    // Welcome) as well as after it; it is never redirected, and Back returns
    // to the caller, which applies its own check.
    null, Screen.AboutSensing.route -> null
    Screen.Welcome.route, Screen.BluetoothPermission.route -> BluetoothRouteScreen.Onboarding
    Screen.BluetoothDenied.route -> BluetoothRouteScreen.BluetoothDenied
    Screen.BluetoothOff.route -> BluetoothRouteScreen.BluetoothOff
    else -> BluetoothRouteScreen.App
}

private val BluetoothRouteTarget.route: String
    get() = when (this) {
        BluetoothRouteTarget.Home -> Screen.Home.route
        BluetoothRouteTarget.BluetoothOff -> Screen.BluetoothOff.route
        BluetoothRouteTarget.BluetoothDenied -> Screen.BluetoothDenied.route
    }

/**
 * Clears the *entire* back stack on the way to a terminal onboarding screen
 * (Home or BluetoothOff) — matches iOS's root-switch, no-back-stack shape for
 * onboarding (`AppCoordinator.screen` is a single published root switch, not
 * a navigation push), so the system back button can never reopen any prior
 * onboarding screen.
 *
 * Pops the whole graph (`navController.graph.id`), not just up to
 * `Screen.Welcome.route`: this function fires on more than one hop (e.g.
 * BluetoothPermission → BluetoothOff → Home), and by the second hop
 * `Welcome` is no longer on the back stack at all, so a `popUpTo(Welcome)`
 * would silently no-op there and leave `BluetoothOff` stranded underneath
 * `Home`.
 */
private fun navigateClearingOnboarding(navController: NavHostController, route: String) {
    navController.navigate(route) {
        popUpTo(navController.graph.id) { inclusive = true }
    }
}
