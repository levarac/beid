package org.levarac.beid.lab

import android.content.Intent
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [34],
    shadows = [ShadowLabBroker::class],
    instrumentedPackages = ["org.levarac.beid.lab.OkHttpLabWebSocketClient"],
)
class LabMainActivityTest {
    private fun launchIntent() = Intent(RuntimeEnvironment.getApplication(), LabMainActivity::class.java)
        .putExtra("run_id", "run-1")
        .putExtra("role", "participant")
        .putExtra("device_id", "device-1")
        .putExtra("generation", 1)
        .putExtra("token", "test-token")
        .putExtra("protocol_version", 1)
        .putExtra("broker_url", "ws://broker.invalid")

    @Test
    fun missingIdentityDoesNotStartTheSession() {
        checkLaunch(launchIntent().apply { removeExtra("run_id") }, starts = false)
    }

    @Test
    fun missingBrokerDoesNotStartTheSession() {
        checkLaunch(launchIntent().apply { removeExtra("broker_url") }, starts = false)
    }

    @Test
    fun configuredLaunchStartsTheSession() {
        checkLaunch(launchIntent(), starts = true)
    }

    private fun checkLaunch(intent: Intent, starts: Boolean) {
        val controller = Robolectric.buildActivity(LabMainActivity::class.java, intent).create()
        try {
            val coordinator = controller.get().eventJoinCoordinator
            if (starts) assertNotNull(coordinator) else assertNull(coordinator)
        } finally {
            controller.destroy()
        }
    }
}

@Implements(OkHttpLabWebSocketClient::class, isInAndroidSdk = false)
class ShadowLabBroker {
    @Implementation
    fun connect(
        url: String,
        hello: LabHello,
        productionState: () -> String,
        nearbyCandidates: () -> List<String>,
        records: () -> List<LabRecordMetadata>,
        joinNearbyEvent: (String, (Boolean, String?) -> Unit) -> Unit,
        onSnapshot: (LabSnapshot) -> Unit,
    ) = Unit
}
