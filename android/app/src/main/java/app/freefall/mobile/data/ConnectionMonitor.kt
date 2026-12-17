package app.freefall.mobile.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

sealed interface Connection {
    data object Checking : Connection
    data class Online(val health: Health, val userId: String) : Connection
    data class Offline(val error: ApiException) : Connection
}

/**
 * Backend connection status: health (is a Freefall server there?) plus /v1/me
 * (does it accept our credentials?). Polls while someone is watching.
 */
class ConnectionMonitor(private val api: FreefallApi, private val scope: CoroutineScope) {
    private val _state = MutableStateFlow<Connection>(Connection.Checking)
    val state: StateFlow<Connection> = _state
    private var poller: Job? = null

    fun check(): Job = scope.launch {
        if (_state.value !is Connection.Online) _state.value = Connection.Checking
        _state.value = try {
            val health = api.health()
            if (health.apiVersion != SUPPORTED_API) {
                Connection.Offline(
                    ApiException("api_version", "This server speaks API v${health.apiVersion}; this app needs v$SUPPORTED_API.",
                        nextStep = "Update the app or the server."),
                )
            } else {
                Connection.Online(health, api.me().userId)
            }
        } catch (e: ApiException) {
            Connection.Offline(e)
        }
    }

    fun startPolling(intervalMs: Long = 30_000) {
        if (poller?.isActive == true) return
        poller = scope.launch {
            while (isActive) {
                check().join()
                delay(if (_state.value is Connection.Online) intervalMs else intervalMs / 3)
            }
        }
    }

    fun stopPolling() {
        poller?.cancel()
        poller = null
    }

    companion object {
        const val SUPPORTED_API = 1
    }
}
