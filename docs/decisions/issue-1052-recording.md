# One other device starts a local recording

Two phones in total are enough. When both join the same event, each starts
recording on its first qualifying detection of the other phone. A phone
that detects no peer keeps sensing. Only one phone may detect the other.

This replaces the original three-peer default in the
[scan design](../specs/scan-slice2-redesign.md). With that default, two
people testing together could detect each other but neither could record.
Tests can still request a higher threshold to exercise the intermediate
state. Repeated sightings of one peer across windows count as one device.

The first eligible window includes the detection that starts recording.
The rules for signing, finalizing and sending stay the same. A local Record
describes what one phone detected. A public mutual relation requires
accepted observations in both directions in the same event, definition
and time window.

See the [two-phone check](../sensing-test-guide.md) and
[App Review instructions](../app-store/review-notes.en-US.md).
