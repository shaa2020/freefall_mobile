package app.freefall.mobile.data

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import app.freefall.mobile.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

enum class ThemeMode { SYSTEM, LIGHT, DARK }

data class AppSettings(
    val onboardingDone: Boolean,
    val themeMode: ThemeMode,
    /** Dev builds only; null means the flavor's built-in address. */
    val baseUrlOverride: String?,
    /** null means the server's default model. */
    val model: String?,
    /**
     * Let the server answer with another model when the chosen one fails before writing
     * anything. The reply says which model answered. A local model never hands over to a
     * cloud provider (the server enforces that).
     */
    val allowFallback: Boolean = true,
)

private val Context.dataStore by preferencesDataStore(name = "freefall_settings")

class SettingsRepository(private val context: Context, private val secrets: SecretStore) : ServerConfig {
    private object Keys {
        val onboarding = booleanPreferencesKey("onboarding_done")
        val theme = stringPreferencesKey("theme_mode")
        val baseUrl = stringPreferencesKey("base_url_override")
        val model = stringPreferencesKey("model")
        val allowFallback = booleanPreferencesKey("allow_fallback")
    }

    private val _hasToken = MutableStateFlow(false)
    val hasToken: StateFlow<Boolean> = _hasToken

    val settings: Flow<AppSettings> = context.dataStore.data.map { it.toSettings() }

    private fun Preferences.toSettings() = AppSettings(
        onboardingDone = this[Keys.onboarding] ?: false,
        themeMode = this[Keys.theme]?.let { runCatching { ThemeMode.valueOf(it) }.getOrNull() } ?: ThemeMode.SYSTEM,
        baseUrlOverride = if (BuildConfig.ALLOW_BASE_URL_OVERRIDE) this[Keys.baseUrl] else null,
        model = this[Keys.model],
        allowFallback = this[Keys.allowFallback] ?: true,
    )

    suspend fun refreshTokenState() {
        _hasToken.value = accessToken() != null
    }

    override suspend fun baseUrl(): String = settings.first().baseUrlOverride ?: BuildConfig.API_BASE_URL

    override suspend fun accessToken(): String? =
        withContext(Dispatchers.IO) { secrets.get(SecretStore.ACCESS_TOKEN) }

    suspend fun setAccessToken(token: String?) {
        withContext(Dispatchers.IO) { secrets.put(SecretStore.ACCESS_TOKEN, token?.trim()) }
        refreshTokenState()
    }

    suspend fun setOnboardingDone(done: Boolean = true) = context.dataStore.edit { it[Keys.onboarding] = done }

    suspend fun setThemeMode(mode: ThemeMode) = context.dataStore.edit { it[Keys.theme] = mode.name }

    suspend fun setModel(model: String?) = context.dataStore.edit {
        if (model.isNullOrBlank()) it.remove(Keys.model) else it[Keys.model] = model
    }

    suspend fun setAllowFallback(allow: Boolean) = context.dataStore.edit { it[Keys.allowFallback] = allow }

    /** Returns an error message, or null when saved. Ignored outside dev builds. */
    suspend fun setBaseUrlOverride(url: String?): String? {
        if (!BuildConfig.ALLOW_BASE_URL_OVERRIDE) return "This build always uses its own server."
        val clean = url?.trim()?.trimEnd('/')
        if (!clean.isNullOrEmpty()) {
            validateBaseUrl(clean)?.let { return it }
        }
        context.dataStore.edit {
            if (clean.isNullOrEmpty() || clean == BuildConfig.API_BASE_URL) it.remove(Keys.baseUrl) else it[Keys.baseUrl] = clean
        }
        return null
    }

    companion object {
        /** http only to loopback / the emulator host (matching network_security_config), https elsewhere. */
        fun validateBaseUrl(url: String): String? {
            val parsed = url.toHttpUrlOrNull()
                ?: return "Enter a full address such as http://127.0.0.1:8000"
            if (parsed.scheme == "http" && parsed.host !in setOf("127.0.0.1", "localhost", "10.0.2.2")) {
                return "Plain http is only allowed to 127.0.0.1 (USB with adb reverse) or 10.0.2.2 (emulator). Use https."
            }
            if (parsed.encodedPath != "/") return "Enter only the server address, without a path."
            return null
        }
    }
}
