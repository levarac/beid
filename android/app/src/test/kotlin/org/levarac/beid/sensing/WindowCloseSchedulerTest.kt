package org.levarac.beid.sensing

import android.os.Looper
import java.nio.file.Files
import java.security.MessageDigest
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

/** beid#1121: the timer the app itself uses. What it does to a window is in [WindowCloseTimerTest]. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WindowCloseSchedulerTest {
    @Test
    fun theProcessWideOwnerClosesAWindowOnTheMainThread() {
        val directory = Files.createTempDirectory("window-close-wiring").toFile()
        val owner = Class.forName("org.levarac.beid.sensing.EventJoinCoordinatorKt")
            .getDeclaredField("ProcessWindowObservationRuntimeOwner").apply { isAccessible = true }
            .get(null) as WindowObservationRuntimeOwner
        forgetRuntime(owner)
        val signingLoopers = mutableListOf<Looper?>()
        val cryptography = object : FakeSensingCryptography(eventSigningPublicKeyResult = PUBLIC_KEY.hexToByteArray()) {
            override fun signWindowReport(eventCode: String, bytes: ByteArray): SensingRecoverableSignature {
                signingLoopers += Looper.myLooper()
                val (r, s) = TestSecp256k1.sign(MessageDigest.getInstance("SHA-256").digest(bytes), 1)
                return SensingRecoverableSignature(r, s, 0)
            }
        }
        // 60 seconds into the window of ENIN 6,000,000.
        var now = 1_800_000_060.0
        val runtime = owner.acquire(directory, cryptography, { now })
        try {
            runtime.updateContext(WindowObservationContext("event", "21".repeat(32), "22".repeat(32), 1_700_000_000L..1_900_000_000L, "ab".repeat(32)))
            runtime.accumulator.observe(6_000_000, PEER, REPORTER, recording = true)

            // The closing time has come, and the wait of 30 seconds has not ended.
            now += 270
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(29))
            assertEquals(emptyList(), signingLoopers)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))

            assertEquals(listOf<Looper?>(Looper.getMainLooper()), signingLoopers)
            assertEquals(1, directory.resolve("canonical-observations-v1").listFiles().orEmpty().size)
        } finally {
            runtime.submissionDrain.close()
            forgetRuntime(owner)
        }
    }

    @Test
    fun aCancelledTaskDoesNotRun() {
        val scheduler = MainThreadWindowCloseScheduler()
        val runs = mutableListOf<String>()
        val cancel = scheduler.schedule(1_000) { runs += "cancelled" }
        scheduler.schedule(1_000) { runs += "kept" }

        cancel()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))

        assertEquals(listOf("kept"), runs)
    }

    /** The owner lives as long as the process, which here runs many tests with a folder each. */
    private fun forgetRuntime(owner: WindowObservationRuntimeOwner) {
        ReflectionHelpers.setField(owner, "activeRuntime", null)
        ReflectionHelpers.setField(owner, "activeFilesPath", null)
    }

    private companion object {
        const val PUBLIC_KEY = "0279be667ef9dcbbac55a06295ce870b07029bfcdb2dce28d959f2815b16f81798"
        const val REPORTER = "0110101010101010101010101010101010"
        const val PEER = "0133333333333333333333333333333333"
    }
}
