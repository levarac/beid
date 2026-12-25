# Recording periods and detection times

| family | class | current_ios | current_android | ruling_or_invariant | owner | shared_symbol | licensing_test | platform_callers | status |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| Recording lifetime | C / INVENT | Stop | Stop | Last second inclusive, continue only through known coverage of the next second | Sensing | RecordingPeriod | DefinitionSelectionTest, RecordingPeriodTest, EventJoinGateTests | iOS SensingCoordinator | Android caller pending |
| Record time display | C / INVENT | First detection to Stop | Native display | Use detection extremes, hours from 3600 seconds and dates across local days | Record display | DetectionSpan, elapsedShowsHours, recordingShowsDates | RecordingPeriodTest, SensingStopFlowTests, ElapsedTimeFormatTests | iOS Record saved and elapsed labels | Android caller pending |

Registry anchors extend the recording deadline only. They do not authorize a
join, change a signed observation or change which definition signs it. A
failed refresh leaves existing coverage intact. The host supplies the clock,
local day boundaries, registry reads, lifecycle callbacks and presentation.
