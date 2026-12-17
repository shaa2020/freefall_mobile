package app.freefall.mobile.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.freefall.mobile.BuildConfig
import app.freefall.mobile.R
import app.freefall.mobile.data.ApiException
import app.freefall.mobile.data.AppSettings
import app.freefall.mobile.data.Connection
import app.freefall.mobile.data.ConnectionMonitor
import app.freefall.mobile.data.FreefallApi
import app.freefall.mobile.data.ModelInfo
import app.freefall.mobile.data.SettingsRepository
import app.freefall.mobile.data.ThemeMode
import app.freefall.mobile.ui.components.ConnectionBadge
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    settingsRepo: SettingsRepository,
    api: FreefallApi,
    monitor: ConnectionMonitor,
    onBack: () -> Unit,
) {
    val settings by settingsRepo.settings.collectAsStateWithLifecycle(
        initialValue = AppSettings(true, ThemeMode.SYSTEM, null, null),
    )
    val connection by monitor.state.collectAsStateWithLifecycle()
    val hasToken by settingsRepo.hasToken.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var models by remember { mutableStateOf<List<ModelInfo>>(emptyList()) }
    var modelsError by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(connection is Connection.Online) {
        settingsRepo.refreshTokenState()
        if (connection is Connection.Online) {
            try {
                models = api.models().models
                modelsError = null
            } catch (e: ApiException) {
                modelsError = e.message
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings") },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(painterResource(R.drawable.ic_back), contentDescription = "Back") }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Section("Server")
            ConnectionBadge(connection)
            when (val c = connection) {
                is Connection.Online -> Text(
                    "Freefall server ${c.health.version} (${c.health.env}) · signed in as ${c.userId}",
                    style = MaterialTheme.typography.bodyMedium,
                )
                is Connection.Offline -> Text(
                    listOfNotNull(c.error.message, c.error.nextStep).joinToString("\n"),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
                Connection.Checking -> Unit
            }

            var url by remember(settings.baseUrlOverride) { mutableStateOf(settings.baseUrlOverride ?: BuildConfig.API_BASE_URL) }
            var urlError by remember { mutableStateOf<String?>(null) }
            OutlinedTextField(
                value = url,
                onValueChange = { url = it; urlError = null },
                label = { Text("Server address") },
                enabled = BuildConfig.ALLOW_BASE_URL_OVERRIDE,
                singleLine = true,
                isError = urlError != null,
                supportingText = {
                    Text(
                        urlError ?: if (BuildConfig.ALLOW_BASE_URL_OVERRIDE) {
                            "USB: run `adb reverse tcp:8000 tcp:8000` and keep http://127.0.0.1:8000"
                        } else {
                            "Set by this build."
                        },
                    )
                },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                modifier = Modifier.fillMaxWidth(),
            )

            val token = rememberTextFieldState()
            OutlinedSecureTextField(
                state = token,
                label = { Text(if (hasToken) "Access token (saved; type to replace)" else "Access token (optional in development)") },
                supportingText = { Text("Stored encrypted with this phone's Keystore. Never your AI provider key.") },
                modifier = Modifier.fillMaxWidth(),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    scope.launch {
                        val err = if (BuildConfig.ALLOW_BASE_URL_OVERRIDE) settingsRepo.setBaseUrlOverride(url) else null
                        if (err != null) {
                            urlError = err
                            return@launch
                        }
                        val typed = token.text.toString()
                        if (typed.isNotBlank()) {
                            settingsRepo.setAccessToken(typed)
                            token.clearText()
                        }
                        monitor.check()
                    }
                }) { Text("Save and test") }
                if (hasToken) {
                    OutlinedButton(onClick = { scope.launch { settingsRepo.setAccessToken(null); monitor.check() } }) {
                        Text("Remove token")
                    }
                }
            }

            HorizontalDivider()
            Section("Model")
            if (models.isEmpty()) {
                Text(
                    modelsError ?: "Connect to a server to choose a model.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Column(Modifier.selectableGroup()) {
                    val selected = settings.model ?: models.firstOrNull { it.default }?.id
                    models.forEach { m ->
                        val label = m.id + (if (m.default) "  (server default)" else "") + (if (!m.available) "  (not configured on server)" else "")
                        Choice(label, selected == m.id, enabled = m.available) {
                            scope.launch { settingsRepo.setModel(if (m.default) null else m.id) }
                        }
                    }
                }
            }

            HorizontalDivider()
            Section("Appearance")
            Column(Modifier.selectableGroup()) {
                listOf(ThemeMode.SYSTEM to "Follow system", ThemeMode.LIGHT to "Light", ThemeMode.DARK to "Dark").forEach { (mode, label) ->
                    Choice(label, settings.themeMode == mode) { scope.launch { settingsRepo.setThemeMode(mode) } }
                }
            }

            HorizontalDivider()
            Section("About")
            Text(
                "Freefall Mobile ${BuildConfig.VERSION_NAME} (${BuildConfig.FLAVOR}, ${BuildConfig.BUILD_TYPE})\n" +
                    "Built on Freefall, MIT License, © 2026 Freefall contributors.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedButton(onClick = { scope.launch { settingsRepo.setOnboardingDone(false) } }) { Text("Show introduction again") }
        }
    }
}

@Composable
private fun Section(title: String) {
    Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
}

@Composable
private fun Choice(label: String, selected: Boolean, enabled: Boolean = true, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null, enabled = enabled)
        Text(label, modifier = Modifier.padding(start = 12.dp), style = MaterialTheme.typography.bodyLarge)
    }
}
