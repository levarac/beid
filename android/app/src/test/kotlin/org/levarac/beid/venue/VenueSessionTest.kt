package org.levarac.beid.venue

import android.app.Application
import android.os.Looper
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.isActive
import org.junit.runner.RunWith
import org.levarac.parallax.registry.RegistryClient
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The session that production builds. The other tests give [VenueActivity] one of their own. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class VenueSessionTest {
    @Test
    fun productionSessionOutlivesTheActivityAndEndsWithTheScreen() {
        val host = Robolectric.buildActivity(VenueActivity::class.java).setup()
        val first = host.get()
        val session = first.session()
        val registryScope = session.registryScope()

        host.recreate()

        assertNotSame(first, host.get(), "precondition: Android creates the activity again")
        assertSame(session, host.get().session())
        assertTrue(session.viewModelScope.isActive)
        assertTrue(registryScope.isActive)

        host.get().finish()
        host.pause().stop().destroy()

        assertFalse(session.viewModelScope.isActive, "the work of the controller")
        assertFalse(registryScope.isActive, "the registry client")
    }

    /** The pack here is only in memory, so a session with a store of its own would not find it. */
    @Test
    fun productionSessionUsesTheOneStoreOfTheProcess() {
        val filesDir = ApplicationProvider.getApplicationContext<Application>().filesDir
        val store = VenuePublicArtifactStore.shared(File(filesDir, "venue-public-artifact.json"))
        assertTrue(filesDir.setWritable(false))
        try {
            store.store(
                VenuePublicArtifactRecord(byteArrayOf(7), "https://venue.example/#saved", "saved.example", 1_790_000_000_000),
            )
        } finally {
            filesDir.setWritable(true)
        }

        val controller = Robolectric.buildActivity(VenueActivity::class.java).setup().get().session().controller

        val deadline = System.nanoTime() + 10_000_000_000
        while (controller.state.value.savedPack == null && System.nanoTime() < deadline) {
            Thread.sleep(10)
            shadowOf(Looper.getMainLooper()).idle()
        }
        assertEquals(SavedPackState.NotSaved("saved.example"), controller.state.value.savedPack)
    }

    /** The activity has already created it, so this only finds it. */
    private fun VenueActivity.session() = ViewModelProvider(this)[VenueSession::class.java]

    /** The client does not say whether it is closed. Closing it ends this scope. */
    private fun VenueSession.registryScope(): CoroutineScope {
        val client = assertNotNull(privateField(this, "registryClient"), "the build names a registry") as RegistryClient
        return privateField(client, "scope") as CoroutineScope
    }

    private fun privateField(owner: Any, name: String): Any? =
        owner.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(owner)
}
