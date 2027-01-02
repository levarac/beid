# The radar ring of a detected device

| family | class | current_ios | current_android | ruling_or_invariant | owner | shared_symbol | licensing_test | platform_callers | status |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| Radar ring by signal strength | A / SWAP | `SensingRadarProjection.radius` | A continuous distance between the core and the edge, so nodes sat between the rings | iOS is the reference: the strong, middle and weak third of -40 to -100 dBm give the inner, middle and outer ring, and a device without a usable measurement is on the outer ring | Sensing | `org.levarac.beid.shared.sensing.RadarRing`, `radarRing` | `RadarRingTest`, `SensingRadarViewTests` (iOS) | Android `SensingRadarProjection` | Android wired; iOS caller pending |
| Radar angle by display ID | A / SWAP | `SensingRadarProjection.angleDegrees` | `SensingRadarProjection.angleDegrees` | UTF-8 FNV-1a 64 modulo 360, clockwise from the top | Sigil | `sigilBaseAngleDegrees` | `SigilLayoutTest`, `SensingRadarViewTests`, `SensingRadarProjectionTest` | Both `SensingRadarProjection.project` | Both wired |

Null, 0, positive and non-finite values are unusable. The upper edge of each band
belongs to the band farther out: -60 dBm is on the middle ring and -80 dBm on the
outer one. Both anchors are provisional and not calibrated on hardware.

Each host keeps the ring diameters and the drawing. The
ring is for display only and never reaches a record or a submission.
