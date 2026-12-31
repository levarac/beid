package org.levarac.beid.persistence

import java.io.File
import java.nio.ByteBuffer
import java.util.UUID
import java.util.zip.CRC32
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import org.levarac.beid.shared.sensing.SensingArrival

class FirstRingsStoreTest {
    @get:Rule val folder = TemporaryFolder()
    private val id = UUID.randomUUID()
    private val picture = SensingArrival(0.3).apply {
        hear(0, 1_000)
        hear(0, 3_000)
        hear(0, 11_000)
        hear(1, 12_000)
    }.frame(14_000, false, stopping = true).copy(waveSeconds = 0.0)

    @Test fun onlyTheMatchingRecordRecoversTheExactDrawingAfterRestart() {
        val store = FirstRingsStore(folder.root)
        assertNull(store.load(id))
        assertTrue(store.save(id, picture))
        assertEquals(picture, FirstRingsStore(folder.root).load(id))
        val other = UUID.randomUUID()
        val file = File(folder.root, "first-rings-v1/$id")
        file.copyTo(File(file.parentFile, other.toString()))
        assertNull(store.load(other))
        val bytes = file.readBytes()
        for (bad in listOf(bytes.copyOf(3), bytes + 1.toByte(), ByteArray(4_096), bytes.copyOf().apply { this[25] = (this[25].toInt() xor 1).toByte() })) {
            file.writeBytes(bad)
            assertNull(store.load(id))
        }
        // A valid checksum does not make a forward link safe to follow.
        bytes[19 + 2 * 8 + 2] = 1
        val crc = CRC32().apply { update(bytes, 0, bytes.size - 4) }
        ByteBuffer.wrap(bytes).putInt(bytes.size - 4, crc.value.toInt())
        file.writeBytes(bytes)
        assertNull(store.load(id))
    }

    @Test fun aBlockedFolderIsAnOptionalWriteFailure() {
        File(folder.root, "first-rings-v1").writeText("occupied")
        val store = FirstRingsStore(folder.root)
        assertFalse(store.save(id, picture))
        assertNull(store.load(id))
    }
}
