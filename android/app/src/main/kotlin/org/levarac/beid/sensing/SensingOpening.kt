package org.levarac.beid.sensing

import java.util.UUID
import kotlin.math.PI
import kotlin.random.Random
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.levarac.beid.persistence.FirstRingsStore
import org.levarac.beid.shared.sensing.ArrivalFrame
import org.levarac.beid.shared.sensing.ArrivalStage
import org.levarac.beid.shared.sensing.SensingArrival

/** Retained with the session. Only the mounted drawing asks for animation frames. */
class SensingOpening internal constructor(
    private val scope: CoroutineScope,
    private val clock: () -> Long,
    private val store: FirstRingsStore?,
    private val isStill: () -> Boolean,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    data class State(val stage: ArrivalStage, val acknowledged: Boolean)
    private val current = MutableStateFlow<State?>(null)
    val state = current.asStateFlow()
    private val latest = MutableStateFlow<Pair<UUID, ArrivalFrame>?>(null)
    internal val picture = latest.asStateFlow()
    private val slots = mutableMapOf<String, Int>()
    private var arrival: SensingArrival? = null
    private var joinedAt = 0L
    private var recordId: UUID? = null
    private var stored = false
    private var wake: Job? = null
    private var scheduled: Long? = null
    private var frozen: ArrivalFrame? = null
    private var write: Job? = null
    private var saved = false

    internal fun join(admittedAt: Long) {
        joinedAt = admittedAt
        arrival = SensingArrival(Random.nextDouble(2 * PI))
        refresh()
    }

    private fun elapsed() = (clock() - joinedAt).coerceAtLeast(0)

    internal fun hear(id: String, timestamp: Long) {
        val model = arrival ?: return
        if (model.stage == ArrivalStage.FINISHED) return
        val slot = slots[id] ?: slots.size.takeIf { it < SensingArrival.DEVICE_LIMIT }?.also { slots[id] = it } ?: return
        model.hear(slot, (timestamp - joinedAt).coerceAtLeast(0))
    }

    internal fun record(id: UUID, isStored: Boolean) {
        recordId = id
        stored = isStored
        arrival?.createRecord(elapsed())
        refresh()
    }

    internal fun refresh() = refreshAt(elapsed())

    private fun refreshAt(now: Long) {
        val model = arrival ?: return
        val stage = model.advance(now, stored)
        if (stage == ArrivalStage.FINISHED && frozen == null) {
            freeze(stopping = false, now = now)
            slots.clear()
        }
        current.value = State(stage, model.acknowledged)
        val next = model.nextChangeMillis
        if (next == scheduled) return
        wake?.cancel()
        scheduled = next
        wake = next?.let { due ->
            scope.launch {
                delay((due - now).coerceAtLeast(0))
                if (arrival === model) refreshAt(maxOf(due, elapsed()))
            }
        }
    }

    internal fun acknowledge() {
        arrival?.acknowledge()
        refresh()
    }

    internal fun frame(): ArrivalFrame? = frozen ?: arrival?.frame(elapsed(), isStill())

    internal suspend fun load(id: UUID): ArrivalFrame? = withContext(io) { store?.load(id) }

    /** Stop runs after Record finalization, including a possible recovery of a failed write. */
    internal fun stop(id: UUID) {
        if (recordId == id) freeze(stopping = true)
    }

    private fun freeze(stopping: Boolean, now: Long = elapsed()) {
        val id = recordId ?: return
        val model = arrival ?: return
        val frame = frozen ?: model.frame(now, isStill(), stopping).copy(waveSeconds = 0.0)
        frozen = frame
        if (frame.dots.isEmpty()) return
        latest.value = id to frame
        val destination = store ?: return
        if (saved || write?.isActive == true) return
        write = scope.launch {
            val success = withContext(io) { destination.save(id, frame) }
            if (arrival === model) saved = success
        }
    }

    internal fun reset() {
        wake?.cancel()
        wake = null
        scheduled = null
        slots.clear()
        arrival = null
        current.value = null
        recordId = null
        stored = false
        frozen = null
        write = null
        saved = false
    }
}
