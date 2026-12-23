# Shared submission retry policy

Migration ledger:

| family | class | current_ios | current_android | ruling_or_invariant | owner | shared_symbol | licensing_test | platform_callers | status |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| submission retry attempt, wait and failure disposition | A / SWAP for iOS | `ReportSubmissionRuntime.swift` | `WindowObservationSubmissionDrain.kt`: a fixed 30-second wait and `SubmissionResult.isRetryable` alone | preserve the shipped iOS rules; Android adoption changes behavior and is decided separately | report submission | `org.levarac.parallax.submission.nextSubmissionRetryAttempt`, `submissionRetryDelaySeconds`, `failedSubmissionDisposition` | `SubmissionRetryOwnershipTests` (iOS) | iOS `ReportSubmissionRetryController`, `ReportSubmissionRuntime.finishFailedSubmission` | iOS wired; Android not wired |

The oracle is `ios/Beid/Sensing/ReportSubmissionRuntime.swift` at base
`61a25df5`, with `ReportSubmissionStateQueryTests`, `ReportSubmissionWiringTests`
and `ReportSubmissionOperatorIntegrationTests`, which stay unchanged. The attempt
count stops at 9. The wait doubles from 2 seconds to a 300-second cap and is
multiplied by `0.5 + 0.5 * jitter`. The random factor is an input, and the order
of operations is kept so that the result has the same bits as the Swift formula.

A failed send is retried when the result is retryable, or when no response
arrived (`statusCode` 0 with `http_error`). This is wider than
`SubmissionResult.isRetryable`, which stays unchanged, because a request without
a response has not been refused by the operator.

The native controller never asks for a wait before its first attempt. Shared
code states that as a precondition and rejects an attempt below 1, a negative
previous attempt, and a random factor outside 0 through 1.

Scheduling, cancellation tokens, per-operator state, deadlines, random generation
and persistence stay native on iOS. Android keeps its current drain. Wiring it to
these rules would change when Android resends and which failures it keeps, so it
is left to a separate issue.
