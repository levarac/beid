# What a Stop leaves behind

| family | class | current_ios | current_android | ruling_or_invariant | owner | shared_symbol | licensing_test | platform_callers | status |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| Outcome of an explicit Stop | A / SWAP | `AppCoordinator.stopPresentation` | None before this change; Stop only returned to Idle | iOS is the reference: a record counts as saved only if the store holds the attempted record, it is sealed only by its own signature, and an alert that already explains the Stop comes first | Sensing | `org.levarac.beid.shared.sensing.StopOutcome`, `stopOutcome` | `StopOutcomeTest`, `SensingStopFlowTests` (iOS) | Android `EventJoinCoordinator` | Android wired; iOS caller pending |

iOS `.dismiss` is `STOPPED`. The host finishes the record, reads back what is
signed and stored, keeps the result in memory and decides how to show it.
Android has no alert that explains a Stop, so it passes `false`.
