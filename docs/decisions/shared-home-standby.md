# Shared Home standby and code entry

Migration ledger:

| family | class | current_ios | current_android | ruling_or_invariant | owner | shared_symbol | licensing_test | platform_callers | status |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| Home standby interval and code-entry timing | A / SWAP | `HomeStandbyState.swift` | `HomeStandbyState.kt` | preserve the shipped 30-second rule that both hosts already implemented alike | Home presentation | `org.levarac.beid.shared.event.homeStandbyIntervalAction`, `homeStandbyOffersCodeEntry` | `HomeStandbyOwnershipTests` (iOS), `HomeStandbyOwnershipTest` (Android) | iOS `HomeStandbyState`, Android `HomeStandbyState` | both wired |
| Code action prominence | C / INVENT | `HomeStandbyState.swift` | `HomeStandbyState.kt` | hidden without an interval, compact until 30 seconds, primary thereafter | Home presentation | `homeStandbyCodeEntryStyle` | `HomeStandbyCodeEntryTest`, `HomeStandbyOwnershipTests` | iOS Now, Android retains the Boolean adapter | iOS wired |

The original timing oracle was the native rule in both files at `61a25df5`. An interval starts when Home is enabled with nothing joinable,
continues through repeated updates, and is discarded when Home is disabled or a
joinable candidate appears. `homeStandbyOffersCodeEntry` becomes true at
exactly 30 seconds of that interval and remains false outside it.

iOS renders `homeStandbyCodeEntryStyle` as no action, a compact text
control or the primary button. Both presentations open
the same sheet. Android continues to use that result for the first appearance
of its code action. Neither host keeps a second timer.

Shared code receives elapsed seconds, never a clock reading. Each host keeps its
uptime clock, the stored start, and the subtraction clamped at zero. iOS counts
`Double` seconds. Android counts `Long` milliseconds and passes them divided by
1000, so 29,999 ms stays below the boundary and 30,000 ms reaches it.

`EventRescueEntry.kt` keeps a separate 20-second search outcome. As checked at
`61a25df5`, only Android computes it, no Android screen reads it, and iOS does
not call it. It does not control the code entry on Home.
