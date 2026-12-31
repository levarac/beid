# When a Stop asks, and whether its answer still applies

| family | class | current_ios | current_android | ruling_or_invariant | owner | shared_symbol | licensing_test | platform_callers | status |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| Question before a Stop | B / CONVERGE | `AppCoordinator.requestScanClose`, `SensingStopConfirmCopy` | `EventJoinViewModel` asked only if a Record was stored | iOS is the reference: a Stop before the first detection ends the session at once; after it the app asks, and the text says whether a Record exists | Sensing | `org.levarac.beid.shared.sensing.StopRequest`, `stopRequest` | `StopRequestTest`, `SensingStopFlowTests` (iOS) | Android `EventJoinViewModel` | Android wired; iOS caller pending |
| Whether the answer still applies | B / CONVERGE | `AppCoordinator.finalizeStop` | `EventJoinViewModel` compared the Record and the whole event for equality | iOS is the reference: the event must be the same; a Record that existed when the question was asked must still be the same Record; one that was created meanwhile is fine | Sensing | `org.levarac.beid.shared.sensing.stopStillApplies` | `StopRequestTest`, `SensingStopFlowTests` (iOS) | Android `EventJoinViewModel` | Android wired; iOS caller pending |

"Has a Record" means that the session has a Record ID, on both apps. It does not
mean that the Record is stored: a save can fail and be tried again, and
`stopOutcome` tells afterwards what was saved.

The host passes what identifies the event and never its name, which can arrive
after the question was asked. Android passes the event code of the joined event.
iOS identifies the session itself (`EventSession.sessionID`), so there a later
session at the same event also counts as another one. On Android such a session
begins only after the state was at rest, which takes an open question away.

The host shows the question, keeps what it was asked about, asks shared code
again before it stops anything, and also while the question is open, so that the
question goes away when its session does. Its text is chosen when it is asked.
