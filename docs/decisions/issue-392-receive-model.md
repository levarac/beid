# Issue #392 — B005 receive states and participant relay

**Status:** Accepted. The 2026-09-08 ruling supersedes the 2026-09-07
nearby-join fallback.

**Scope:** B005 discovery, nearby join, and participant relay on iOS and Android.

## 1. Receive states and ownership

[Barnard spec 122's receiver policy](https://github.com/levarac/barnard/blob/v0.9.2/specs/122-b005-v2-signed-envelope/spec.md#receiver-policy--the-display-and-relay-gate)
defines what each state establishes. beid keeps the state per event-code hash
in shared discovery. It tracks registry status separately from the envelope's
verification state.

| State | What is established | beid behavior |
| --- | --- | --- |
| `UNVERIFIED` | Radio verification has not established an envelope's identity. A v1 hint alone stays at this tier. | A v1 hint may appear as a disabled candidate. A v2 envelope that fails Barnard verification has no usable identity and is counted as a drop without creating a candidate. |
| `RADIO_SELF_VERIFIED` | Barnard verified the v2 signature and the Event ID's consistency with the envelope's key set. Registration remains unconfirmed. | The candidate may be displayed without a verified or registered label. It grants no nearby join, per-event key use, observation recording, or relay. |
| `REGISTRY_VERIFIED` | This beid host authenticated the anchored event definition at a pinned registry block and Barnard's `registryAgreement` confirmed that it agrees with the envelope. | The shared discovery reducer assigns this tier. Nearby join and relay each check the evidence required for their own operation. |

The Barnard receipt can express `UNVERIFIED` and `RADIO_SELF_VERIFIED`. The
host can read the definition by Event ID from a radio-verified envelope, or
use the operator's hash lookup to route a legacy hint. The shared reducer
requires an authenticated OPEN definition whose signed and independently
derived event-code hashes match the candidate's hash. It can promote on
agreement whichever input arrives first.

On expiry or disagreement, the tier drops only if no supporting envelope
remains. With only v1 hints it drops to UNVERIFIED. With only envelopes
that disagreed with the registry it drops to RADIO_SELF_VERIFIED. An
envelope that has yet to be compared can sustain an existing verified
tier but cannot earn it. Discovery expiry or reset clears the tier.

The signed container is held in memory for discovery and relay. While the
tier is REGISTRY_VERIFIED, only an envelope that agrees with the registry
can replace the retained container. [PR #387](https://github.com/levarac/beid/pull/387)
introduced this receive path.

## 2. Nearby join and the retired fallback

- **2026-09-07:** The temporary v1 gate used operator-lookup registration for
  v1-only hints. The maintainer ruling in [PR #387](https://github.com/levarac/beid/pull/387)
  kept that same gate for an operator-registered candidate when an observed v2
  envelope disagreed with the registry. Such a candidate remained
  `RADIO_SELF_VERIFIED`. The exception preserved availability while v1 hints
  were still in use.
- **2026-09-08:** The [maintainer ruling in issue #391](https://github.com/levarac/beid/issues/391#issuecomment-5578677919)
  retired that fallback. Spec 122 step 7 binds the event-code hash to the
  Event ID for OPEN events only. A self-consistent GATED envelope can therefore
  carry another event's hash without establishing its registration. Accepting
  that radio tier for nearby join would let it borrow operator-lookup trust.

Nearby join requires `REGISTRY_VERIFIED`, current registration evidence and a
definition valid at the time of join. Both `UNVERIFIED` and
`RADIO_SELF_VERIFIED` are ineligible regardless of registry status, including
`REGISTERED_VIA_OPERATOR_LOOKUP`. Shared eligibility controls card activation,
and an explicit tap checks the current candidate before join. For v1.0, the
supported venue sources are an organizer's signed B005 v2 envelope and a
participant relay carrying the same signed bytes. A candidate with only v1
hints stays disabled. Code or QR entry uses a separate operator-lookup route
with its own registry checks and supplies no envelope evidence.

## 3. Participant relay consumer

[PR #388](https://github.com/levarac/beid/pull/388) wired both hosts to
[Barnard spec 134](https://github.com/levarac/barnard/blob/v0.9.2/specs/134-b005-participant-relay/spec.md).
beid uses the joined-only host policy that spec 134 permits. Both hosts require
all of the following before giving Barnard consent to relay an envelope.

1. The canonical Event ID from the authenticated join, the envelope's Event ID,
   and the registry-resolved Event ID in the discovery candidate agree.
2. The candidate is `REGISTRY_VERIFIED` and the offered signed bytes exactly
   match the retained envelope after excluding its unsigned delivery header.
3. Barnard verifies the offered envelope and confirms its agreement with the
   cached authenticated definition. The host passes through the signed
   relay expiry. See the [relay ENIN boundary](../participant-relay-validity.md).

The verifier uses discovery evidence already held by the host. A code or QR join
cannot authorize relay on its own. Barnard owns the relay lease, expiry,
density control, hop limit, and priority for the device's own B005 value. The
host clears its verifier when the session ends or its permissions are denied.
A receiver checks a relayed envelope through the same discovery path as a
direct envelope. See the [Event Discovery relay section](../specs/event-discovery.md#54-participant-relay-consumer).
