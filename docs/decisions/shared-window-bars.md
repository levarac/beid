# The bars for the last six windows

| family | class | current_ios | current_android | ruling_or_invariant | owner | shared_symbol | licensing_test | platform_callers | status |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| Window bars of a session | A / SWAP | `SensingWindowBars` in `SensingView.swift` | None | iOS is the reference: six bars end at the current window, or at the last observed window of a saved Record; a window without a detection stays a thin bar | Sensing | `org.levarac.beid.shared.sensing.SessionWindowBars`, `sessionWindowBars` | `SessionWindowBarsTest`, `SensingWindowBarsTests` (iOS) | Android `SensingWindowBars` | Android wired; iOS caller pending |

Shared code gives each bar its device count, height and tone, the start of the
oldest window and the numbers for the screen reader. A window of the session
without a detection is spoken as 0, bars from before the session are left out,
and without a window there is nothing to speak.

The host passes the index of the current window and the length of a window.
Shared code reads no clock. The host keeps the colors, the texts and the format of
times and numbers. The demo on iOS counts its windows from 0 and places them on
the clock itself (`SensingWindowTimeline`).
