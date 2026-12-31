package org.levarac.beid.venue

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.levarac.beid.registry.RegistryDependencies
import org.levarac.parallax.registry.RegistryClient

/**
 * Owns the radio and the broadcast. Android creates [VenueActivity] again after a change such as a
 * rotation and keeps this. It is cleared when the operator leaves the venue screen.
 *
 * [scope] runs the work of [controller] and ends with this session.
 */
internal class VenueSession(
    scope: CoroutineScope,
    val radio: VenueRadio,
    val controller: VenueController,
    private val registryClient: RegistryClient?,
) : ViewModel(scope) {
    override fun onCleared() {
        controller.dispose()
        registryClient?.close()
    }

    companion object {
        val Factory = viewModelFactory {
            initializer {
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
                val application = checkNotNull(this[APPLICATION_KEY])
                val radio = BarnardVenueRadio(application)
                val registryClient = RegistryDependencies.createClient()
                val controller = VenueController(
                    SharedVenuePackImporter(registryClient), radio, scope,
                    openStore = {
                        VenuePublicArtifactStore.shared(VenuePublicArtifactStore.defaultFile(application.filesDir))
                    },
                )
                VenueSession(scope, radio, controller, registryClient)
            }
        }
    }
}
