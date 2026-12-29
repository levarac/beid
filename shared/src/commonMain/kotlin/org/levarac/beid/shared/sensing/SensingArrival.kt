package org.levarac.beid.shared.sensing

import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.sin

public enum class ArrivalStage { LOOKING, NOBODY_YET, CREATED, FINISHED }

private const val RING_MS = 10_000L
private const val STAY_MS = 2_000L
private const val SETTLE_MS = 3_000L
private const val LAST_RING = 4
private const val INNER_SPEED = 1.2

private fun ring(ms: Long) = (ms / RING_MS).coerceIn(0, LAST_RING.toLong()).toInt()
public fun arrivalRadius(index: Int): Double = 0.28 + index * 0.102

/** A drawing has no device identities. Links refer only to earlier dots in this frame. */
public data class ArrivalDot(
    val ring: Int,
    val hollow: Boolean,
    val previous: Int?,
    val angle: Double,
    val radius: Double,
    val appearance: Double = 1.0,
) {
    public val x: Double get() = radius * cos(angle)
    public val y: Double get() = radius * sin(angle)
}

public data class ArrivalFrame(
    val rings: List<Double>,
    val dots: List<ArrivalDot>,
    val drifters: List<ArrivalDot> = emptyList(),
    val motion: Double = 0.0,
    val waveSeconds: Double = 0.0,
)

/**
 * One admitted join. All inputs are elapsed milliseconds since that join.
 * The Record may exist before its first successful write. Only a stored one
 * can finish the opening. Nothing here ends the session.
 */
public class SensingArrival(private val rotation: Double) {
    public companion object {
        public const val DEVICE_LIMIT: Int = 24
    }

    private class Visit(val heard: Long, var stayed: Long? = null)
    private class Device(var since: Long, var last: Long) {
        val visits = mutableMapOf<Int, Visit>()
    }

    private val devices = mutableMapOf<Int, Device>()
    private var finish: Long? = null
    // A failed write leaves the drawing live. A later successful write must
    // keep everything shown through that instant, even during the usual fade.
    private var awaitingWrite = false
    private var recoveredAt: Long? = null
    public var stage: ArrivalStage = ArrivalStage.LOOKING
        private set
    public var acknowledged: Boolean = false
        private set

    public val nextChangeMillis: Long?
        get() = when (stage) {
            ArrivalStage.LOOKING -> if (finish == null) 60_000L else null
            ArrivalStage.CREATED -> finish
            else -> null
        }

    public fun createRecord(elapsed: Long) {
        if (finish == null) finish = maxOf(30_000L, elapsed + 8_000L)
    }

    public fun advance(elapsed: Long, stored: Boolean): ArrivalStage {
        if (stage == ArrivalStage.FINISHED) return stage
        val end = finish
        if (end != null) {
            if (awaitingWrite && stored) recoveredAt = elapsed
            awaitingWrite = !stored
        }
        stage = when {
            end != null && stored && elapsed >= end -> ArrivalStage.FINISHED
            end != null && stored -> ArrivalStage.CREATED
            end == null && elapsed >= 60_000 -> ArrivalStage.NOBODY_YET
            else -> ArrivalStage.LOOKING
        }
        return stage
    }

    public fun acknowledge() {
        if (stage == ArrivalStage.FINISHED) acknowledged = true
    }

    /** The host maps each normalized display ID to a session-local slot. */
    public fun hear(slot: Int, elapsed: Long) {
        if (slot !in 0 until DEVICE_LIMIT || stage == ArrivalStage.FINISHED) return
        val device = devices.getOrPut(slot) { Device(elapsed, elapsed) }
        if (elapsed < device.last) return
        if (elapsed - device.last > 15_000) device.since = elapsed
        device.last = elapsed
        val index = ring(elapsed)
        device.visits.getOrPut(index) { Visit(elapsed) }
        if (elapsed - device.since >= STAY_MS) {
            for ((i, visit) in device.visits) {
                if (i >= ring(device.since) && visit.stayed == null) visit.stayed = elapsed
            }
        }
    }

    /**
     * Sample directly, even after a long absence. Settling takes no new visits
     * and opens no future rings. An early Stop settles the picture so far.
     */
    public fun frame(elapsed: Long, still: Boolean, stopping: Boolean = false): ArrivalFrame {
        // A late wake is different from a late write. Only the latter moves
        // the cutoff. Stop can also be the first successful write.
        val scheduledCutoff = finish?.takeUnless { awaitingWrite }?.let { it - SETTLE_MS }
        val lastVisit = scheduledCutoff?.let { maxOf(it, recoveredAt ?: 0L) } ?: Long.MAX_VALUE
        val cutoff = if (stage == ArrivalStage.FINISHED) lastVisit else minOf(elapsed, lastVisit)
        val now = if (stopping || stage == ArrivalStage.FINISHED) cutoff + SETTLE_MS
            else minOf(elapsed, cutoff + SETTLE_MS)
        val settling = now > cutoff
        val progress = (now - cutoff).toDouble() / SETTLE_MS
        val motion = if (still) 0.0 else 1 - progress * progress * (3 - 2 * progress)
        // Integral of the easing curve, so even waves come to rest smoothly.
        fun waveTime(at: Long): Double {
            val t = (at - cutoff).coerceAtLeast(0).toDouble() / SETTLE_MS
            return at / 1000.0 - 3 * t * t * t * (1 - t / 2)
        }
        val seconds = waveTime(now)
        val dots = mutableListOf<ArrivalDot>()
        val last = mutableMapOf<Int, Int>()
        val flights = mutableListOf<Flight>()
        val rings = mutableListOf<Double>()
        var nextFilled = 0L
        var nextHollow = 0L
        // A dot already on its way must keep its departure time. Compress
        // only the queue still waiting when the last three seconds begin.
        fun departure(planned: Long) = if (settling && planned > cutoff) {
            cutoff + (planned - cutoff) / 10
        } else planned
        for (i in 0..ring(cutoff)) {
            val close = if (i == LAST_RING) Long.MAX_VALUE - STAY_MS else (i + 1) * RING_MS
            val decided = close + STAY_MS
            val radius = arrivalRadius(i)
            val orbit = Orbit(i, close, radius, cutoff)
            var filled = false
            val visits = devices.mapNotNull { (slot, device) ->
                device.visits[i]?.takeIf { it.heard <= cutoff }?.let { slot to it }
            }.sortedBy { it.second.stayed ?: Long.MAX_VALUE }
            val hollowInterval = minOf(700L, 4_000L / visits.size.coerceAtLeast(1))
            for ((slot, visit) in visits) {
                val stayed = visit.stayed?.takeIf { it <= cutoff }
                val hollow = stayed == null || stayed >= close
                // A visit confirmed just across the boundary goes only on the next ring.
                val planned = if (hollow) {
                    if (stayed != null && stayed <= decided) continue
                    if (!settling && now < decided) continue
                    maxOf(if (settling) minOf(decided, cutoff) else decided, if (still) 0 else nextHollow)
                } else {
                    maxOf(checkNotNull(stayed), if (still) 0 else nextFilled)
                }
                val born = departure(planned)
                if (born > now) continue
                if (hollow) nextHollow = planned + hollowInterval else {
                    nextFilled = planned + 4_000L / DEVICE_LIMIT
                    filled = true
                }
                val previous = last[slot]?.takeIf { !hollow && !dots[it].hollow && dots[it].ring == i - 1 }
                val age = (now - born) / 1000.0
                // Sample the previous flight at departure, not at the current
                // frame: the previous dot may still have been in transit.
                val birthTime = waveTime(born)
                val from = previous?.let { flights[it].position(born, birthTime, cutoff) }
                val seat = baseAngle(slot)
                val flight = Flight(
                    orbit, born, birthTime, seat,
                    from?.angle ?: (seat + birthTime * 0.15),
                    from?.radius ?: 0.78,
                )
                val point = if (still) Point(seat, radius) else flight.position(now, seconds, cutoff)
                last[slot] = dots.size
                flights += flight
                dots += ArrivalDot(i, hollow, previous, point.angle, point.radius,
                    if (still) 1.0 else (age / 4).coerceIn(0.0, 1.0))
            }
            val open = if (i == ring(cutoff) && !settling) 0.30 else 0.0
            rings += (if (filled) 0.35 else 0.12) + open
        }
        val drifters = if (progress == 1.0) emptyList() else devices.mapNotNull { (slot, device) ->
            if (slot in last || device.visits.values.first().heard > cutoff) null
            else ArrivalDot(0, true, null, baseAngle(slot) + if (still) 0.0 else seconds * 0.15, 0.78)
        }
        return ArrivalFrame(rings, dots, drifters, motion, seconds)
    }

    private class Point(val angle: Double, val radius: Double)

    private class Orbit(index: Int, close: Long, val radius: Double, private val cutoff: Long) {
        private val closedAt = close / 1000.0
        private val speed = INNER_SPEED * (0.28 / radius) * (0.28 / radius)
        // Count back from the same resting orientation, with a small twist
        // per ring. A closed ring never moves to follow an outer one.
        private val rest = INNER_SPEED * RING_MS / 1000.0 + index * 0.20
        private val reference = (index + 1) * RING_MS / 1000.0
        private fun offset(seconds: Double) = (minOf(seconds, closedAt) - reference) * speed

        // The easing clock advances by half the settling duration. A partial
        // ring may fall short, or the open-ended last ring may have turned
        // many times. Ease forward to the next equivalent angle as a group.
        private val endOffset = offset((cutoff + SETTLE_MS / 2) / 1000.0)
        private val correction = ceil(endOffset / (2 * PI)) * (2 * PI) - endOffset

        fun phase(at: Long, seconds: Double): Double {
            val t = (at - cutoff).coerceAtLeast(0).toDouble() / SETTLE_MS
            return rest + offset(seconds) + correction * t * t * (3 - 2 * t)
        }
    }

    private class Flight(
        private val orbit: Orbit,
        private val born: Long,
        birthTime: Double,
        seat: Double,
        private val startAngle: Double,
        private val startRadius: Double,
    ) {
        // Unwrap the destination once. Even if the seat is directly under the
        // departing dot, leave enough forward travel for a spiral.
        private val phaseAtBirth = orbit.phase(born, birthTime)
        private val gap = seat + phaseAtBirth - startAngle
        private val turn = gap + 2 * PI * ceil((2.0 - gap) / (2 * PI))

        fun position(at: Long, seconds: Double, cutoff: Long): Point {
            val start = maxOf(cutoff, born)
            val settling = (at - start).coerceAtLeast(0).toDouble() / (cutoff + SETTLE_MS - start)
            val travel = maxOf(settling, ((at - born) / 5_000.0).coerceIn(0.0, 1.0))
            val remaining = (1 - travel) * (1 - travel)
            return Point(
                startAngle + (orbit.phase(at, seconds) - phaseAtBirth) + (1 - remaining) * turn,
                orbit.radius + (startRadius - orbit.radius) * remaining,
            )
        }
    }

    // Coprime stride spreads the first few devices while keeping all 24 seats distinct.
    private fun baseAngle(slot: Int) = rotation + 2 * PI * ((slot * 7) % DEVICE_LIMIT) / DEVICE_LIMIT
}
