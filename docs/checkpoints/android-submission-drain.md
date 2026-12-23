# Checkpoint — Android submission drain (thegreeting/beid#525)

**Status: prospective, written before implementation, using the checkpoint
format this maker's brief pointed at. Not a merge gate.**

Correction (post-rebase): this status line originally cited
`docs/checkpoints/README.md` as the format's home, on `main`. That was wrong
about where the format lives, not about whether it exists — verified against
`origin/main` directly (`git log origin/main -- docs/checkpoints/README.md`
is empty; `AGENTS.md` there has zero mentions of "checkpoint"), the format
itself (an `AGENTS.md` section plus `docs/checkpoints/README.md`) is
**proposed in PR #522, still open, not yet in force pending the owner's
approval** — it was never on `main` to begin with. `docs/checkpoints/event-join-card.md`,
added by beid#454's merge, is a real filled-in example of the format, not the
format's definition. Neither correction changes this record's own content
below, which is about a different decision (submission configuration, not
event-card projection).

Recorded by the maker agent for #525. Repository state: `origin/main` at worktree
creation, `bb8b663`; rebased onto `origin/main` (`5b523fc`, beid#454's merge)
before the update below.

## Scope

Android-only. This PR adds a drain to Android's existing writer
(`WindowObservationAccumulator` → `UnsentWindowLedgerStore`); iOS's own drain
(`ReportSubmissionRuntime`) is untouched, per the issue and the Both-OS feature
rule's exception: the Android production flow this drain completes did not
exist on the other side to begin with (iOS uses a separate, non-shared store).

## Decision route

### decision: which operator configuration may a submission POST under?

**observable**: whether an artifact is POSTed at all, and if so, to which
endpoint with which receipt key. There is no Android UI reflecting this yet
(no counterpart to iOS's beid#292 Daily Summary rows exists on Android), so
this is not a bound UI output the decision-route table's original purpose
targets — recorded anyway because it is the one place this PR's own design
introduces a native decision that native state, not the shared reducer, makes.

**canonical shared source**: `createSubmissionOperatorConfigurationFromEventDefinition(context)`
(`SubmissionModels.kt:189`) — pure, deterministic given a verified
`EventDefinitionContext`. The shared reducer (`UnsentWindowLedger.kt`) has no
opinion on configuration; it only decides which windows are eligible to become
a submission.

**inputs that determine the observable — Android** (this PR):

| observable part | source |
| --- | --- |
| whether a config exists at all | `RegistryVerifiedJoinContext.definition` at join time, threaded through a new `WindowObservationContext.submissionConfiguration` field, persisted at window-open — **native**, not shared |
| endpoint / receipt key / operator id | same verified definition, converted once at join time |

**unmatched conditions, as first recorded**: **yes — one, confirmed by reading
the code, not inferred.** `RegistryVerifiedJoinContext.fromNearbyCandidate`
(used by `EventJoinCoordinator.joinNearbyEvent`, the nearby-card-tap join
path) deliberately returns `definition = null` — its own doc comment says the
promotion already performed the read and re-fetching would ask the network
again for an answer the device has. But the retained answer
(`NearbyEventDiscoverySession.verifiedDefinitionByHash`) is a
`BarnardEventDefinitionV1` (Barnard's spec-134 agreement shape), not an
`EventDefinitionContext`, and does not carry a submission endpoint or receipt
key. So windows opened while joined via a nearby-card tap had no resolvable
submission configuration at open time.

**severity, as first recorded**: real, not hypothetical — traced through the
code (`RegistryVerifiedJoinContext.kt`, `NearbyEventDiscoverySession.kt:307`,
`EventJoinCoordinator.kt:492-530`), not reproduced on device. Card-tap join is
the venue-scale path; manual event-code entry (which does carry a definition,
via `verifyDefinitionThenJoin`) is unaffected.

**result, as first recorded**: `owner ruling required`, with two candidate
fixes named, neither taken in the first pass — reported rather than decided,
since both looked bigger than #525's four parts.

## Update — closed in this same PR, option 1 taken

The lead and a reviewing agent independently verified option 1
(`ios/Beid/Sensing/ReportSubmissionRuntime.swift:38-58` never trusts join-time
context at all; it resolves fresh by event id at capture time, regardless of
how the event was joined) and found it was not, in fact, bigger than this
issue: `EventJoinCoordinator` already holds the exact seam needed
(`EventJoinRegistry.resolveEventDefinition`, `EventJoinRegistry.kt:55`), and
`WindowObservationSubmissionDrain` is constructed one hop away from it
(`WindowObservationRuntimeOwner.acquire`, whose only caller is
`EventJoinCoordinator`). No `shared/` change, no new external dependency.

**What changed**: `SubmissionRecord` now always carries the window's own
`eventIdHex` (from `WindowObservationContext`, not from a verified
definition), even when no configuration could be resolved at open time. When
`WindowObservationSubmissionDrain` finds a held record, it calls a new
`SubmissionConfigurationResolver` seam — shaped around the public
`SubmissionOperatorConfiguration`, not the shared module's
`internal`-constructor `EventDefinitionContext`/`EventDefinitionResolution`
(the same constraint that shaped iOS's own
`EventDefinitionContextProvider`/`VerifiedSubmissionDefinition` split) — to
resolve one fresh, by event id, before falling back to holding. A successful
resolution is persisted (`SubmissionRecordStore.recordResolvedConfiguration`)
so the lookup runs once per artifact, not on every drain trigger.

**Still true, unchanged by this update**: never submit under a guessed or
fallback configuration. If the lookup itself fails, times out, or produces no
usable definition, the artifact is held exactly as before, with the reason
surfaced.

**result, updated**: closed for the nearby-card-tap path specifically.
Nothing else in this decision route changed — the shared reducer still has no
opinion on configuration, and the "which configuration governs a submission"
decision is still entirely native.

## Update (beid#607): a held artifact no longer blocks the ones after it

Holding was implemented as `RETRYABLE_FAILED` with a retry deadline of
`Long.MAX_VALUE`, and the shared reducer treats any non-acknowledged report as
the head. One held artifact therefore stopped every later window from being
selected, so nothing after it was ever resolved or POSTed.

The shared ledger now has a `TERMINAL_FAILED` report status
(`markUnsentWindowSubmissionTerminal`). Acknowledged and stopped reports never
occupy the head; in-flight work and finite retries are still strictly
head-of-line. A deadline of `Long.MAX_VALUE` is refused as a retry, and the
rows older builds already wrote in that shape are read as stopped without
being rewritten. The drain chains the next `drain()` after a hold or terminal
failure, as it already did after an acceptance.

**Still true**: a held artifact is never sent. Only the windows behind it are.
iOS was already per-record (`ReportSubmissionRuntime.finishFailedSubmission`)
and does not use the shared ledger's submission path, so it is unchanged.

## Update (beid#1118): a waiting report holds back only its own operator

A report that waits for its retry used to hold back every later window. Now it
holds back only the later windows and reports of its own operator. At most one
report is in flight at any time, as before.

The shared ledger still decides which report is next. The operator of each
window is an argument of `prepareNextUnsentWindowSubmission` and is not written
to the snapshot, so the layout is unchanged. The decoder now accepts several
waiting reports, which a build from before this change refuses.

For one operator the order is the closing order of the windows, and only its
oldest waiting report can be the next retry. A new report goes before a retry
whose time has come. The stored retry time is therefore a "not before", also for
a report that waited behind an older one.

Android builds the operator key in `submissionOperatorInput`: the origin of the
submission endpoint, as on iOS. A window without an endpoint takes the one that
another window of the same event and definition has, also an accepted or stopped
one, or else its event ID. When the registry then names an operator for which an
older report waits, the drain puts the report back with
`putBackUnsentWindowSubmission` before anything is sent.

The process can end between saving the configuration and putting the report
back. The drain therefore makes the same check for a report it resumes after a
restart. That report may already have been posted, so it waits through
`markUnsentWindowSubmissionRetryable`, and the receipt lookup before the next
POST stays. One case remains: while the address for a definition was never
learned, a later report of another one can reach the same operator first.

The drain keeps one timer, for the earliest time at which a waiting report can
start. It plans the timer again whenever it finds nothing to start, which
includes the end of every submission. A ledger that is full
(`ledger_capacity_exceeded`) is handled like one that cannot be written: the
window or the result is kept, and the timer is still set.

## Update (beid#1150): a window is signed with the definition of its closing time

A window used to be signed with the definition of the join, also after the
period of that definition. Now the definition in force at the closing time
signs it. When the server could not be learned at the join, the period is still
known, so the window is signed at once and its record stays unresolved.

If no known definition covers the closing time, the window is stored unsigned
in `closed-unsigned-windows-v1/` with that time. Its ledger row stays open, so
it is neither sent nor counted. The registry is asked for the definition when a
window closes, when the app starts or comes to the foreground, and when a
report is sent again. The late signature carries the stored closing time.

The registry can answer that it has no definition for that time. In the first
hour after a window closed the app asks at most every ten minutes, after that
at most once an hour, after a restart at once. A question that fails counts
too, once the registry has given that answer for the window. A session left on
for eight hours after the end of its event therefore causes at most about 810
requests. A question for every waiting window at every occasion would be about
4,700.

`WindowObservationSubmissionDrain` asks for the operator of an unresolved
record with the time in the signed observation instead of the current time. It
accepts only the definition whose digest the observation names. Another digest
holds the artifact as described above.
