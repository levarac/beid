package org.levarac.beid.navigation

import java.util.UUID

/**
 * Navigation destinations — the Compose-Navigation equivalent of iOS's
 * `AppScreen` enum (`ios/Beid/Navigation/AppScreen.swift`). Home is the
 * Now / Records tab shell of iOS #795; its tabs are not routes (see
 * `HomeRoute`), the screens pushed over it are.
 */
sealed class Screen(val route: String) {
    data object Welcome : Screen("welcome")
    data object BluetoothPermission : Screen("bluetooth_permission")
    data object BluetoothDenied : Screen("bluetooth_denied")
    data object BluetoothOff : Screen("bluetooth_off")
    data object Home : Screen("home")
    /** Compatibility route for restored navigation state targeting the former home. */
    data object EventJoin : Screen("event_join")

    /** The live scan flow, pushed over Home (iOS `ScanFlowView`). Uses Home's `EventJoinViewModel`. */
    data object SensingDetails : Screen("sensing_details")
    data object Account : Screen("account")

    /**
     * Screen 15 About sensing, pushed from Welcome, Account and Now. iOS
     * presents it as a sheet from Welcome; this graph has no sheets, so it is
     * a route from every entry point and system Back returns to the caller.
     */
    data object AboutSensing : Screen("about_sensing")
    /** Account's event-code entry. */
    data object ManualEventCode : Screen("manual_event_code")

    /**
     * Now's event-code entry, offered after 30 s of empty discovery (iOS #795
     * `HomeEventCodeEntrySheet`). Like [ManualEventCode], it leaves for
     * [SensingDetails] once the code starts sensing.
     */
    data object HomeEventCode : Screen("home_event_code")

    /**
     * Flat, reverse-chronological list of collected proofs (beid#121) — see
     * `RecordsScreen.kt`'s kdoc for the full placement reasoning. Reached
     * the way iOS's secondary `PastEventsView` is reached (from Account).
     */
    data object Records : Screen("records")
    /** An anchor record identifies a group without encoding or inventing event identity. */
    data object EventRecords : Screen("event_records/{anchorId}") {
        const val ANCHOR_ID_ARG: String = "anchorId"
        fun route(anchorId: UUID): String = "event_records/$anchorId"
    }
    data object TodaySummary : Screen("today_summary")

    /** The Records tab's BY EVENT page (iOS #795 `eventList`). */
    data object RecordsByEvent : Screen("records_by_event")

    /**
     * Detail screen for one collected proof (beid#122), reached by tapping a
     * [Records] row. Carries the record's id as a path segment — the first
     * parameterized route in this file — rather than passing the whole
     * [org.levarac.beid.persistence.ProofRecord] through the nav graph, so
     * the destination always re-reads current store state instead of a
     * stale snapshot captured at navigation time.
     */
    data object RecordDetail : Screen("records/{recordId}") {
        const val RECORD_ID_ARG: String = "recordId"

        fun route(recordId: UUID): String = "records/$recordId"
    }
}
