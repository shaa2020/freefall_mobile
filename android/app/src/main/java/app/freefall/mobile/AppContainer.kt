package app.freefall.mobile

import android.content.Context
import app.freefall.mobile.data.ConnectionMonitor
import app.freefall.mobile.data.FreefallApi
import app.freefall.mobile.data.SecretStore
import app.freefall.mobile.data.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Dispatchers

/** Manual dependency container: one instance per process, owned by FreefallApp. */
class AppContainer(context: Context) {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val secrets = SecretStore(context)
    val settings = SettingsRepository(context, secrets)
    val api = FreefallApi(settings)
    val connection = ConnectionMonitor(api, appScope)
}
