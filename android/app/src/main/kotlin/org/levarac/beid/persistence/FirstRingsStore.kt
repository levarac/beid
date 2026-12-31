package org.levarac.beid.persistence

import java.io.File
import java.nio.ByteBuffer
import java.util.UUID
import java.util.zip.CRC32
import org.levarac.beid.shared.sensing.ArrivalDot
import org.levarac.beid.shared.sensing.ArrivalFrame
import org.levarac.beid.shared.sensing.arrivalRadius

/** Optional local attachment. Never part of the Record file, checkpoint or upload. */
internal class FirstRingsStore(filesDir: File) {
    private val directory = File(filesDir, "first-rings-v1")

    // Version, Record UUID, two counts, ring opacities, dots, CRC32.
    // A dot stores only a ring, fill, link, angle and appearance.
    private val maximum = 19 + 5 * 8 + 120 * 19 + 4

    fun save(id: UUID, picture: ArrivalFrame): Boolean = try {
        val bytes = ByteBuffer.allocate(maximum).apply {
            put(1)
            putLong(id.mostSignificantBits)
            putLong(id.leastSignificantBits)
            put(picture.rings.size.toByte())
            put(picture.dots.size.toByte())
            for (opacity in picture.rings) putDouble(opacity)
            for (dot in picture.dots) {
                put(dot.ring.toByte())
                put(if (dot.hollow) 1 else 0)
                put((dot.previous ?: -1).toByte())
                putDouble(dot.angle)
                putDouble(dot.appearance)
            }
            putInt(checksum(array(), position()))
        }
        val data = bytes.array().copyOf(bytes.position())
        decode(id, data)
        directory.mkdirs()
        DurableFiles.replace(File(directory, id.toString()), data)
        true
    } catch (_: Exception) {
        false
    }

    fun load(id: UUID): ArrivalFrame? = try {
        val file = File(directory, id.toString())
        require(file.length() in 1L..maximum.toLong())
        val data = file.inputStream().use { stream ->
            val buffer = ByteArray(maximum + 1)
            var size = 0
            while (size < buffer.size) {
                val read = stream.read(buffer, size, buffer.size - size)
                if (read < 0) break
                size += read
            }
            require(size <= maximum)
            buffer.copyOf(size)
        }
        decode(id, data)
    } catch (_: Exception) {
        null
    }

    private fun checksum(bytes: ByteArray, length: Int) =
        CRC32().apply { update(bytes, 0, length) }.value.toInt()

    private fun decode(id: UUID, data: ByteArray): ArrivalFrame {
        val buffer = ByteBuffer.wrap(data)
        require(buffer.getInt(data.size - 4) == checksum(data, data.size - 4))
        require(buffer.get().toInt() == 1 && UUID(buffer.long, buffer.long) == id)
        val count = buffer.get().toInt()
        val marks = buffer.get().toInt()
        require(count in 1..5 && marks in 1..count * 24 && data.size == 23 + count * 8 + marks * 19)
        val rings = List(count) { buffer.double.also { require(it in 0.0..1.0) } }
        val dots = mutableListOf<ArrivalDot>()
        val perRing = IntArray(count)
        val linked = mutableSetOf<Int>()
        repeat(marks) {
            val ring = buffer.get().toInt()
            require(ring in rings.indices && ++perRing[ring] <= 24)
            val hollow = buffer.get().toInt().also { require(it in 0..1) } == 1
            val previous = buffer.get().toInt().takeUnless { it == -1 }
            if (previous != null) {
                require(!hollow && previous in dots.indices && linked.add(previous))
                require(!dots[previous].hollow && dots[previous].ring == ring - 1)
            }
            val angle = buffer.double
            val appearance = buffer.double
            require(angle.isFinite() && appearance in 0.0..1.0)
            dots += ArrivalDot(ring, hollow, previous, angle, arrivalRadius(ring), appearance)
        }
        return ArrivalFrame(rings, dots)
    }
}
