# Issue #145 — the publication-scope decisions, and what copy may say

**Status:** current publication and disclosure rules for v1.1. These rules
apply to `#291`/`dispatch#17` and `#292`/`dispatch#20` copy, the public
verification contract in #144, and any future publishing pipeline.
[2026-09-03 maintainer ruling](https://github.com/levarac/beid/issues/145#issuecomment-5523509553) ·
[2026-11-26 v1.1 decision](https://github.com/levarac/beid/issues/145#issuecomment-7187219210)

The [privacy audit](issue-145-privacy-schema.md) records the risks and
original questions. The [UI scope analysis](issue-145-ui-scope-questions.md)
records the questions that blocked publication copy. This document records
the decisions on publication and disclosure.

> **Decision history.** The initial 2026-09-03 decision limited the public
> view to a participant count and coarse time buckets and left the minimum
> cohort undecided. It also inferred that raw signed Observations would be
> private and that verification would depend on an operator or facilitator
> attestation. The later 2026-09-03 ruling superseded that inference and
> confirmed public replay. The 2026-11-26 decision superseded the initial
> output list and settled the minimum cohort for v1.1.
> [Initial decision](https://github.com/levarac/beid/issues/145#issuecomment-5519455693)

## The decisions

| | Decision |
| --- | --- |
| **Q1 — verification target** | Third parties replay raw signed pairwise Observations to verify the aggregate. |
| **Q2 — v1.1 public DISPLAY outputs** | **Recomputed device count and observed pseudonymous relations, with no minimum cohort.** Q8 still governs displayed time. |
| **Q3 — graph boundary** | Within-event pseudonymous vertices and edges may be public. The public display omits participant-level rows. |
| **Q7 — `rpidClaim`** | The public profile requires `null`. |
| **Q8 — DISPLAY time disclosure** | **Event-relative coarse buckets for observation times.** The published event schedule may use absolute dates and times. |
| **Q10 — wallet/owner-key/self-proof** | Wallet material, owner keys, self-proofs, and their stable derivatives are excluded from publication. |

### Public API, public DISPLAY, and notice before the first upload

1. **Public verification API:** `GET /v1/events/:context/verification` returns
   the operator verification envelope containing the raw bytes of signed,
   pairwise Observations. The public profile retains `observer`, `subject`, and
   `observedRpids`; `rpidClaim` is required to be `null`. This is the input from
   which a third party can replay signature, sighting, mutual-edge,
   deduplication, and aggregate checks.
2. **Public DISPLAY:** the app and public verification page omit
   participant-level rows. The public verification page shows the recomputed
   device count and observed relations between pseudonymous devices for
   events of all sizes, with no minimum cohort.
   Q8 still governs the time labels rendered by the UI.
3. **Before the participant's first upload:** explain that the public
   verification API exposes raw signed Observations, that third parties
   can reconstruct the event's pseudonymous device graph, and that counts
   and relations also appear at small events. A record shows one device
   observing another over Bluetooth. A [mutual sighting](issue-144-attestation-contract.md#2-terms)
   requires two independently signed, valid reciprocal records for the same
   event and a compatible window. A record does not establish a person's
   presence.
   Explain retention, the limits of deletion, and how to request access or
   deletion. Public copies and records anchored to a public blockchain cannot
   be recalled.
   [2026-11-26 notice decision](https://github.com/levarac/beid/issues/468#issuecomment-7187223146)

For the publication portion of the first-upload notice, use wording such as:

> The signed Bluetooth observations the operator accepts from your upload
> become public. Anyone can download them and reconstruct which pseudonymous
> devices observed other devices during this event. The verification page
> shows the device count and these observed relations even at small events.
> Each observation records one device detecting another over Bluetooth.
> Establishing that a person attended would require separate evidence.

Names, email addresses, wallet/owner-key/self-proof material, and stable
cross-event identifiers or their stable derivatives are prohibited as inputs
to or outputs from this public contract. Rotating window RPIDs and
event-scoped signing keys are permitted pseudonyms for public replay. The
maintainer assigned per-occurrence event ID uniqueness to event registration.
Evidence on event-code reuse and the commitment profile is still needed for
any claim of cross-event unlinkability.
[2026-09-03 follow-up](https://github.com/levarac/beid/issues/145#issuecomment-5526194194)

### Why Q3 was a choice and not a setting

The fields that let a third party independently recompute a claim
(`observer`, `subject`, `observedRpids`) are the same fields that
reconstruct the event's contact graph. The audit classifies
`observedRpids` as **Critical** — "this is an adjacency list."

The usual escape — make the identifiers opaque — is already ruled out.
Audit §7 states that hashing and blinding are "not aggregation" and close
"neither roster nor graph reconstruction," because equal-value matching
recovers the edges. So this was never a privacy dial. It was a choice
about which property to give up.

**Residual privacy consequence accepted by the later ruling:** opaque values do
not conceal topology. A downloader can match `subject` and `observedRpids`
within a window and use the per-event `observer` key across windows. RPID
rotation and per-event key derivation limit intended linkage across windows or
events; they do not prevent reconstruction of pseudonymous edges within an
event. Once downloaded, those bytes and reconstructed edges cannot reliably be
recalled from third-party copies.

### Why Q8 is not a precision dial

An absolute timestamp is a **join key** against photos, calendars, badge
logs and other people's location history. Coarsening it raises an
attacker's cost; it does not remove the key. An event-relative bucket
removes the key itself. These are different kinds of answer, not two
points on one scale.

Q8 governs observation times in the public display. Any displayed activity
uses coarse buckets relative to the event. This applies to time labels for
devices, edges, and aggregates derived from their observations. The UI may show
absolute start and end times from the published event schedule because that
schedule is set independently of device activity. The raw verification response
still carries the timing material required by its public profile. Downloadable
evidence retains that timing even when the display uses coarse buckets.

### Q2 in v1.1

The 2026-09-03 document left suppression open. On 2026-11-26 the
maintainer chose to display device counts and observed pseudonymous
relations at every event size. The raw public evidence lets anyone recount
the event, so hiding small counts on the page would suggest protection
that the published data cannot provide. A later release may introduce a
threshold together with a change to what its raw data exposes.

### Q10 and the commitment profile

The initial 2026-09-03 decision ratified the exclusion observed in the
privacy audit (§5.1) as a publication rule. Audit §5.2 identifies an open
risk for the commitment profile (Q6). A commitment salt derived from wallet
material could allow linkage even if the wallet material itself is excluded.

## What copy may say

Copy may separately and accurately say:

1. **What the public DISPLAY shows** — recomputed device counts and
   observed pseudonymous relations even at small events. Apply Q8 to
   displayed time and omit participant-level rows.
2. **What the public verification API returns** — raw signed Observations,
   including event/window pseudonyms and pairwise sighting data needed for
   replay.
3. **That names, email addresses, stable cross-event identifiers, wallet
   addresses, owner keys, self-proofs and their stable
   derivatives are never published** (Q10).
4. **Before first upload** — explain the reconstruction and small-event
   disclosure, device observation rather than personal presence, and
   retention, deletion limits and access/deletion requests to hi@levarac.org.

## What copy must NOT say

| Forbidden claim | Reason |
| --- | --- |
| "You cannot be identified" | Q11 — cohort size, differencing across releases |
| "This cannot be linked to other events you attend" | Q5 — event-instance / EventCode reuse |
| "No contact graph can be reconstructed" | False for raw public Observations; only participant-level DISPLAY rows are suppressed |
| "Deleting it withdraws all copies" | Device deletion leaves sent records in place. Third-party copies and public-chain records cannot be withdrawn. |

Anything stronger repeats the failure this repository has already
corrected twice (#240, #291): showing a claim the system cannot back.

## What this file does not do

It does not define a new public schema, claim a deployed production endpoint,
or change `TransparencyView`'s per-record availability rows. It records the
controlling contract against which the shipping screen, public API, privacy
policy, store filing, and pre-upload notice must each be checked separately.
The threshold decision applies to v1.1. The operator's documented
retention and deletion wording belongs to #468, and the first-upload screen
belongs to dispatch#36. Their implementation and shipping-build evidence
remain separate.

## Remaining work under issue #145

The [schema audit](issue-145-privacy-schema.md#9-gate-for-a-future-public-blob-schema)
requires field-by-field publication justifications and evidence for each
privacy promise or a statement of residual risk. The 2026-09-03 follow-up
assigns the trust model (Q4), commitment profile (Q6), release composition
(Q11), and metadata rules (Q12) to v2.0. It assigns event-instance uniqueness
(Q5) to event registration. Issue #145 also calls for checking wallet
linkage and reconciling the public schema with the whitepaper and blinding
analysis (Q13).
[Issue #145](https://github.com/levarac/beid/issues/145) ·
[2026-09-03 follow-up](https://github.com/levarac/beid/issues/145#issuecomment-5526194194)

The correction to the #144 attestation contract's opening note is tracked
in [issue #392](https://github.com/levarac/beid/issues/392).
