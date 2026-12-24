# Checkpoints — format, and the worked example that produced it

This directory holds one checkpoint record per feature, named for the feature
(`event-join-card.md`, and so on). A checkpoint is an optional review artifact
and changes no merge requirement.

This file is not itself a checkpoint. It holds the format and the worked example
the format was derived from, kept because the format's least obvious rule —
trace backward from the bound output, and ask where each input is *cleared* as
well as written — only makes sense alongside the case that produced it.

## Format

Write one field per product decision that the pull request changes.

**Decision route.** The unit is the output that the screen uses, not the shared
call. For each visible output that depends on the decision, name the field that
the UI binds to, for example `NearbyEventCard.eventIdHex`. Then record, for each
platform:

- the expression that assigns it, with file and line;
- every input of that expression that is **not** the return value of the shared
  call;
- for each such input, where it is written and where it is cleared. A difference
  of this kind sits between one narrow write path and several broader clear
  paths, so the place of the write alone does not show it.

`unmatched conditions: none` says that the expression has no input other than
the shared return value. Write `unknown` if you could not finish a trace. An
answer at the level of the shared entry point ("native path, shared call,
result") can be entirely true and still miss the difference.

If the platforms reach the same decision by different shared entry points, trace
both to their common source and list every condition that differs on the way. The
reviewer does not decide which platform is right: record an unmatched condition
as `owner ruling required`.

The pull request description states the scope under the Both-OS feature rule; the
checkpoint does not repeat it. Record the path of the checkpoint, its result and
the exact head SHA in the pull request, not in the file, because committing a SHA
changes the head. A later push voids the record.

---

## Worked example — event-join card: "can I join this event?"

**Status: retrospective read-only trial. Not a merge gate, not a dispatched
review.** The divergence recorded below was found on 2026-09-12 by reading both
platforms after a shared-level equivalence proof twice concluded there was none.
This record was written afterwards. It demonstrates that the field shape can
express the defect; it does **not** claim the procedure found it, and no PR was
gated on it.

A standing, author-independent pre-merge review would satisfy re-enable
condition 1 of [the suspended review gate](../review-gate-suspended.md). The
maintainer's decision on the independent-review gate is separate from approval
of the voluntary checkpoint trial.

Recorded by `subpm-beid515`. Repository state: `origin/main` `bb8b663`.

## Scope

Both platforms ship this path, so the Both-OS feature rule's exception branch
does not apply. That rule (`AGENTS.md`, "Both-OS feature rule") already governs
what a PR description must say about scope; this record does not restate it.

The decision below is a shared decision — `nearbyCandidateJoinEligibility`,
`shared/src/commonMain/kotlin/org/levarac/parallax/discovery/RegistryVerifiedJoinContext.kt:243`
— consumed by native presentation on both platforms, which the Ownership
boundary assigns to native ("UI and navigation").

## Decision route

### decision: may this event card be selected, and what does it show?

**observable**: whether the card is tappable, and the event identity and
validity window printed on it. If the platforms disagree, the same user beside
the same beacon sees an actionable card on one phone and a dead card on the
other.

**canonical shared source**: `nearbyCandidateJoinEligibility(candidates,
eventCodeHashHex, nowEpochSeconds)` —
`RegistryVerifiedJoinContext.kt:243-284`. `RegistryVerifiedJoinContext
.fromNearbyCandidate` (`:179-200`) is not a second decision: it delegates to
that predicate at `:187-190` and returns null unless the answer is `ELIGIBLE`.
Its three `?: return null` lines (`:192`, `:196`, `:197`) are Kotlin
type-system formalities for non-null constructor parameters and are unreachable
once the predicate passed, because the predicate rejects those same three nil
cases first at `:266-273`, ahead of `return ELIGIBLE` at `:283`.

Both tables cover the pre-join idle state (`.idle` on iOS, `Idle` on Android).

**inputs that determine the observable — iOS** (`ios/Beid/Views/SensingView.swift:67-82`)

| observable part | source |
| --- | --- |
| tappable | `isPreJoin && card.joinActionEventCodeHashHex != nil` (`SensingView.swift:125-127`, `:162-165`, `:249`), with the action hash present when `card.eventIdHex != nil` (`:42-44`) |
| `eventIdHex` | `verifiedJoin?.eventIdHex` — shared |
| `displayValidFromEpochSeconds` / `displayValidUntilEpochSeconds` | `candidate.definitionValidFromEpochSeconds` / `...ValidUntil...` when `verifiedJoin != nil`, otherwise `nil` (`SensingView.swift:78-83`) |

`SensingCoordinator.swift:2760-2763` passes the verified window to shared and
publishes the rebuilt snapshot at `:2476`. `SensingView.swift:169` passes that
snapshot to the card projection, which reads each candidate at `:67`.
`NearbyEventDiscovery.kt:752-753` sets both bounds on the registry record or
clears them if registration fails. The snapshot builds candidates from retained
sources (`:910-927`) and copies the bounds at `:938-939`. Losing the last source
to TTL or eviction drops the candidate (`:884-887`, `:619-624`); session reset
clears sources and bounds (`SensingCoordinator.swift:2669-2671`, `NearbyEventDiscovery.kt:829-830`).
The shared join result gates display and supplies the event ID. The candidate
snapshot supplies the displayed bounds.

**inputs that determine the observable — Android**
(`android/app/src/main/kotlin/org/levarac/beid/sensing/NearbyEventDiscoverySession.kt:385-397`,
`android/app/src/main/kotlin/org/levarac/beid/ui/screens/EventJoinScreen.kt:356`)

| observable part | source |
| --- | --- |
| `joinable` | `nearbyCandidateJoinEligibility(...) == ELIGIBLE` — shared |
| `eventIdHex` | `verifiedMetadataByHash[...]?.takeIf { joinable }?.eventIdHex` — **native map** |
| validity window | same native map entry |
| tappable | `enabled && card.eventIdHex != null` (`EventJoinScreen.kt:356`), where `enabled` is `sessionState is EventJoinUiState.Idle` (`:210`) |

`verifiedMetadataByHash` is a native mutable map declared at
`NearbyEventDiscoverySession.kt:124`, with its own independent lifecycle:
written `:442`, removed `:444`, cleared `:250`, expiry-pruned `:358`,
liveness-pruned `:363`.

**unmatched conditions**: **yes — one, on Android.** In the pre-join idle state,
the card's identity, window and enablement pass through `verifiedMetadataByHash`
in addition to the shared verdict. Android therefore requires shared-`ELIGIBLE`
**and** a present native map entry. iOS requires shared-`ELIGIBLE` alone.
Whenever the native map and the shared snapshot disagree — the map pruned at
`:358`/`:363` while the shared decision still answers `ELIGIBLE` — Android
shows a disabled card where iOS shows an enabled one.

**severity, stated precisely**: the *structural* divergence is confirmed by
construction, read on both platforms at `bb8b663`. A reachable path is **traced
through the code below but has not been reproduced on device.** Do not cite
this record as a reproduced defect.

**traced path to a live disagreement** (each step read at `bb8b663`):

1. `NearbyEventDiscovery.kt:619-624` — when `store.sources` is at
   `MAX_LIVE_SOURCE_COUNT` (256, `:8`), adding a new source evicts the oldest.
   The eviction removes from `store.sources` **only**.
2. `store.registry` and `store.receiverStates` are pruned to live hashes solely
   in `expireAt` (`:883-892`), which runs on TTL expiry. So an evicted hash
   keeps its registry record. Android drops its own map entry at
   `NearbyEventDiscoverySession.kt:363`.
3. On re-observation before the next TTL sweep, a fresh source is added
   without changing the registry (`:615-634`). The `LOOKUP_UNAVAILABLE` reset
   applies only to an existing source (`:635-638`). The rebuilt candidate carries
   the retained status, event id, digest, block hash and window, so
   `nearbyCandidateJoinEligibility` answers `ELIGIBLE` again.
4. `beginNearbyEventRegistryResolutionFromHex` returns null because
   `record.status != UNRESOLVED` (`:676`). `updateVerifiedCard` has exactly one
   caller — `NearbyEventDiscoverySession.kt:332`, inside that resolution
   callback — so the native map is never rebuilt. Android's card stays disabled
   while iOS's is enabled.

**precondition**: at least 256 live (hash, peripheral) sources. Not reached at
the #469 rehearsal scale of 20-30 devices; plausible at venue scale, where
Android MAC rotation inflates distinct peripheral identifiers. This precondition
is the reason the divergence has not been observed, not a reason it cannot occur.

**same shape, one line away**: `verifiedDefinitionByHash`
(`NearbyEventDiscoverySession.kt:140`, pruned `:365`, rebuilt only `:307`) has
the identical eviction gap for the relay verifier. The iOS side of that pair has
not been checked.

**secondary, lower severity (inferred)**: the two platforms obtain
`nowEpochSeconds` independently — iOS `floor(Date().timeIntervalSince1970)` at
`SensingView.swift:167-170`; Android injects `System::currentTimeMillis` at
`EventJoinCoordinator.kt:134,154` and divides at
`NearbyEventDiscoverySession.kt:355-357` — so the two can straddle a boundary
second at the edge of a validity window (`RegistryVerifiedJoinContext.kt:280-283`).

**result**: `owner ruling required`. Which platform is correct is a product
decision, not a reviewer's call. The two candidate rulings:

1. the shared verdict is the whole answer, and Android should derive identity and
   window from the shared snapshot as iOS does — `verifiedMetadataByHash`
   becomes a cache, never a gate;
2. the native map encodes a real additional requirement, in which case it
   belongs in the shared decision so both platforms enforce it.

Ruling 1 follows from the Ownership boundary. The three values are available
on the shared candidate (`NearbyEventDiscovery.kt:113`, `:938-939`). iOS reads
the event ID through `verifiedJoin` and the validity window from the candidate
(`SensingView.swift:77-83`). Recorded as a recommendation.

This is the same question `beid#454` asks, reached by a different route than
that issue describes.

**the durable artifact, and the reason this record is not the point.** The fix
should carry a parity test in `:app:testDebugUnitTest` — already run by
`.github/workflows/pr-ci.yml:38`, so no new CI surface — asserting that whenever
the shared predicate answers `ELIGIBLE` for a candidate, the projected card's
`eventIdHex` equals that candidate's `resolvedEventIdHex`. That test is a
machine artifact: unlike this file, it does not depend on anyone reading it.
A prose checkpoint can go unread exactly as a documented reviewer went
undispatched; a failing test cannot.

## What this record demonstrates for `beid#515`

The `Decision route` field is the one that catches this. A shared-test column
provably would not have: two independent shared-level equivalence proofs were
produced on 2026-09-12 — by an enumeration agent and by the sub-PM — and both
concluded "no divergence," because both traced *forward* from the shared call
and stopped when the shared functions proved equivalent. The divergence is
downstream of that, in native consumption.

`AGENTS.md` states the hazard under "Both-OS feature rule": passing tests in
`shared/` do not show that an app uses the shared answer. Two reviewers walked
into it anyway, within an hour, on the very issue about catching this class.
That is why this field traces **backward from the observable** and demands
*every* input, rather than forward from the shared entry point: forward-tracing
terminates as soon as the shared call is named, which is exactly the answer
that was true and missed everything.
