package org.levarac.beid.ui.designsystem

import android.content.Context
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import kotlin.math.cos
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.levarac.beid.shared.sigil.SigilGround
import org.levarac.beid.shared.sigil.addSigilPresence
import org.levarac.beid.shared.sigil.createSigilInput
import org.levarac.beid.shared.sigil.layoutSigil
import org.levarac.beid.ui.theme.BeidOpacity
import org.levarac.beid.ui.theme.BeidSize
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Port of iOS `SensingRadarViewTests` (release/1.1.0), plus the
 * Android-only cross-check of the mirrored FNV-1a angle against shared's
 * public `layoutSigil` output.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SensingRadarProjectionTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val size = 362.0

    @Test
    fun projectionPreservesSilentNodeDimming() {
        val peers = listOf(
            SensingRadarPeer("fresh", null),
            SensingRadarPeer("silent", null, isDimmed = true),
        )
        val projection = SensingRadarProjection.project(peers, 362.0)
        assertEquals(listOf(false, true), projection.nodes.map { it.isDimmed })
    }

    @Test
    fun silentNodeOpacityTokenMatchesIos() {
        assertEquals(0.45f, BeidOpacity.radarSilentNode, 0f)
    }

    @Test
    fun fieldTokensMatchTheMeasuredFigmaValues() {
        assertEquals(362.dp, BeidSize.radarField)
        assertEquals(240.dp, BeidSize.liveSessionRadarField)
        assertEquals(48.dp, BeidSize.radarCoreSeparation)
        assertEquals(38.dp, BeidSize.radarCore)
        assertEquals(8.dp, BeidSize.radarCenterDot)
        assertEquals(8.dp, BeidSize.radarDetectedNode)
        assertEquals(1.5.dp, BeidSize.radarDetectedNodeStroke)
        assertEquals(1.dp, BeidSize.hairline)
    }

    @Test
    fun hashMatchesFrozenSigilVectors() {
        assertEquals(0xb1df888881737297uL, SensingRadarProjection.stablePeerHash("peer-a"))
        assertEquals(0xaf63dc4c8601ec8cuL, SensingRadarProjection.stablePeerHash("a"))
        assertEquals(0xee9ee2b5c854ef87uL, SensingRadarProjection.stablePeerHash("日本語"))
        assertEquals(71, SensingRadarProjection.angleDegrees("peer-a"))
        assertEquals(162, SensingRadarProjection.angleDegrees("peer-b"))
        assertEquals(253, SensingRadarProjection.angleDegrees("peer-c"))
    }

    /**
     * The mirror must agree with shared's own (internal) `sigilPeerHash`, read
     * through its public output: a single-peer layout's base angle.
     */
    @Test
    fun angleAgreesWithSharedSigilBaseAngle() {
        val ids = listOf(
            "peer-a", "peer-b", "peer-c", "a", "日本語", "private-peer-identifier",
            "0123456789abcdef0123456789abcdef", "Ünïcödé-👋", "x".repeat(200),
        )
        for (id in ids) {
            val input = createSigilInput(1)
            assertTrue(id, addSigilPresence(input, id, 0, 1))
            val layout = layoutSigil(input, 200.0, SigilGround.NONE)
            assertTrue(id, layout.isSuccess)
            assertEquals(1, layout.peerCount)
            assertEquals(id, layout.peerAt(0)!!.baseAngleDegrees, SensingRadarProjection.angleDegrees(id))
        }
    }

    @Test
    fun ringPathsMatchMeasuredFigmaDiameters() {
        val diameters = SensingRadarProjection.ringDiameters(size)
        assertEquals(3, diameters.size)
        assertEquals(133.22, diameters[0], 0.001)
        assertEquals(233.12, diameters[1], 0.001)
        assertEquals(333.04, diameters[2], 0.001)

        val half = SensingRadarProjection.ringDiameters(size / 2)
        assertEquals(66.61, half[0], 0.001)
        assertEquals(116.56, half[1], 0.001)
        assertEquals(166.52, half[2], 0.001)
    }

    /** Half the ring diameters 133.22, 233.12 and 333.04; no signal lies between two rings. */
    @Test
    fun everySignalLandsExactlyOnOneOfTheThreeRings() {
        val radii = mapOf(
            -20.0 to 66.61, -40.0 to 66.61, -59.99 to 66.61,
            -60.0 to 116.56, -70.0 to 116.56, -79.99 to 116.56,
            -80.0 to 166.52, -100.0 to 166.52, -120.0 to 166.52, null to 166.52,
        )
        for ((signal, radius) in radii) {
            assertEquals("$signal dBm", radius, SensingRadarProjection.radius(signal, size), 0.001)
            assertEquals("$signal dBm, half field", radius / 2, SensingRadarProjection.radius(signal, size / 2), 0.001)
        }
    }

    @Test
    fun angleAndDirectionStayFixedAcrossSignalChanges() {
        val first = SensingRadarProjection.project(listOf(SensingRadarPeer("peer-a", null)), size).nodes.single()
        val later = SensingRadarProjection.project(listOf(SensingRadarPeer("peer-a", -50.0)), size).nodes.single()
        assertEquals(first.angleDegrees, later.angleDegrees)
        assertTrue(later.radius < first.radius)
        val center = size / 2
        assertEquals((first.x - center) / first.radius, (later.x - center) / later.radius, 1e-6)
        assertEquals((first.y - center) / first.radius, (later.y - center) / later.radius, 1e-6)
    }

    /** Angle 0 points up and runs clockwise, as on iOS (x = c + sin, y = c - cos). */
    @Test
    fun nodePointLiteralForPeerA() {
        val node = SensingRadarProjection.project(listOf(SensingRadarPeer("peer-a", null)), size).nodes.single()
        val radians = 71 * Math.PI / 180
        assertEquals("peer-a", node.peerId)
        assertEquals(166.52, node.radius, 0.001)
        assertEquals(181 + sin(radians) * 166.52, node.x, 0.001)
        assertEquals(181 - cos(radians) * 166.52, node.y, 0.001)
        assertEquals(338.45, node.x, 0.01)
        assertEquals(126.79, node.y, 0.01)
    }

    @Test
    fun unmeasuredAndNeverMeasuredSentinelStayOutermost() {
        val outer = SensingRadarProjection.radius(null, size)
        assertEquals(outer, SensingRadarProjection.radius(0.0, size), 0.0)
        assertEquals(outer, SensingRadarProjection.radius(Double.POSITIVE_INFINITY, size), 0.0)
        assertEquals(outer, SensingRadarProjection.radius(Double.NEGATIVE_INFINITY, size), 0.0)
        assertEquals(outer, SensingRadarProjection.radius(Double.NaN, size), 0.0)
        assertEquals(outer, SensingRadarProjection.radius(5.0, size), 0.0)
        assertEquals(outer, SensingRadarProjection.radius(-100.0, size), 0.0)
        assertTrue(SensingRadarProjection.radius(-70.0, size) < outer)
        assertTrue(SensingRadarProjection.radius(-40.0, size) < SensingRadarProjection.radius(-70.0, size))
    }

    @Test
    fun everyEdgeRunsFromMeToExactlyOnePeer() {
        val peers = listOf(
            SensingRadarPeer("peer-a", null),
            SensingRadarPeer("peer-b", -55.0),
            SensingRadarPeer("peer-c", -90.0),
        )
        val result = SensingRadarProjection.project(peers, size)
        assertEquals(peers.size, result.nodes.size)
        assertEquals(peers.size, result.edges.size)
        assertEquals(peers.map { it.id }.toSet(), result.edges.map { it.peerId }.toSet())
        for (edge in result.edges) {
            val node = result.nodes.single { it.peerId == edge.peerId }
            assertEquals(size / 2, edge.fromX, 0.0)
            assertEquals(size / 2, edge.fromY, 0.0)
            assertEquals(node.x, edge.toX, 0.0)
            assertEquals(node.y, edge.toY, 0.0)
            assertFalse(edge.toX == size / 2 && edge.toY == size / 2)
        }
    }

    @Test
    fun detectingOptionSuppressesEdgesButKeepsAllNodes() {
        val peers = listOf(SensingRadarPeer("peer-a", null), SensingRadarPeer("peer-b", -70.0))
        val detecting = SensingRadarProjection.project(peers, size, showsEdges = false)
        val sensing = SensingRadarProjection.project(peers, size, showsEdges = true)
        assertEquals(sensing.nodes, detecting.nodes)
        assertTrue(detecting.edges.isEmpty())
        assertEquals(peers.size, sensing.edges.size)
    }

    @Test
    fun noPeersProjectsNothing() {
        val empty = SensingRadarProjection.project(emptyList(), size)
        assertTrue(empty.nodes.isEmpty())
        assertTrue(empty.edges.isEmpty())
        assertEquals("0 devices heard in the last 5 minutes", SensingRadarProjection.accessibilitySummary(emptyList(), 0, 0, context))
    }

    /** iOS release/1.1.0: mutuality and windows are not spoken. */
    @Test
    fun accessibilitySummaryOmitsMutualCountsAndPrivateIdentifiers() {
        val privateId = "private-peer-identifier"
        val peers = listOf(SensingRadarPeer(privateId, null), SensingRadarPeer("other", -60.0))
        val zero = SensingRadarProjection.accessibilitySummary(peers, mutualDeviceCount = 0, observedWindowCount = 6, context)
        val mutual = SensingRadarProjection.accessibilitySummary(peers, mutualDeviceCount = 1, observedWindowCount = 6, context)
        assertEquals("2 devices heard in the last 5 minutes", zero)
        assertEquals("2 devices heard in the last 5 minutes", mutual)
        val one = SensingRadarProjection.accessibilitySummary(peers.take(1), mutualDeviceCount = 0, observedWindowCount = 6, context)
        assertEquals("1 device heard in the last 5 minutes", one)
        assertFalse(one.contains(privateId))
        assertFalse(zero.contains(privateId))
        assertFalse(mutual.contains(privateId))
        assertFalse(mutual.contains("other"))
        assertNotEquals("", zero)
    }
}
