package org.levarac.beid.venue

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.lifecycle.ViewModelProvider
import org.levarac.beid.ui.theme.BeidAppTheme

/** Dedicated, explicit-only venue host. Construction/import never starts the radio. */
internal class VenueActivity : ComponentActivity() {
    private lateinit var session: VenueSession

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        session = ViewModelProvider(this, VenueSession.Factory)[VenueSession::class.java]
        session.radio.setActivity(this)
        setContent { BeidAppTheme { VenueScreen(session.controller) } }
    }

    override fun onStart() {
        super.onStart()
        session.controller.shown()
    }

    // A permission dialog in front only pauses the activity, so it does not count as hiding the screen.
    // Neither does a change such as a rotation, after which Android starts the activity again at once.
    override fun onStop() {
        if (!isChangingConfigurations) session.controller.hidden()
        super.onStop()
    }

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        session.radio.forwardPermissionResult(requestCode, permissions, grantResults)
    }

    override fun onDestroy() {
        session.radio.setActivity(null)
        // Clears the session, unless Android creates the activity again.
        super.onDestroy()
    }

    companion object {
        /** Tested launcher contract; navigation integration intentionally remains a later PR. */
        fun createIntent(context: Context): Intent = Intent(context, VenueActivity::class.java)
    }
}
