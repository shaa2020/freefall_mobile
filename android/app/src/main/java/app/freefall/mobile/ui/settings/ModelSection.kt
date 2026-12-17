package app.freefall.mobile.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.freefall.mobile.data.ApiException
import app.freefall.mobile.data.AppSettings
import app.freefall.mobile.data.FreefallApi
import app.freefall.mobile.data.ModelInfo
import app.freefall.mobile.data.SettingsRepository
import app.freefall.mobile.ui.theme.LocalFreefallExtras
import kotlinx.coroutines.launch

/** Readable reason a model cannot be picked, or a warning about one that can. */
fun ModelInfo.statusLine(): String? = when (status) {
    "ready", "unknown" -> null
    "degraded" -> statusMessage ?: "Failed a moment ago."
    else -> statusMessage ?: "Not available on this server."
}

/** Models grouped by provider, local servers last, in the server's order within a group. */
fun groupModels(models: List<ModelInfo>): List<Pair<String, List<ModelInfo>>> =
    models.groupBy { it.providerName ?: it.provider ?: "Other" }
        .toList()
        .sortedBy { (_, list) -> list.first().local }

@Composable
fun ModelSection(
    api: FreefallApi,
    settingsRepo: SettingsRepository,
    settings: AppSettings,
    online: Boolean,
) {
    val scope = rememberCoroutineScope()
    var models by remember { mutableStateOf<List<ModelInfo>>(emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }
    var checking by remember { mutableStateOf(false) }
    var showUnavailable by remember { mutableStateOf(false) }

    LaunchedEffect(online) {
        if (!online) return@LaunchedEffect
        try {
            models = api.models().models
            error = null
        } catch (e: ApiException) {
            error = e.message
        }
    }

    if (models.isEmpty()) {
        Text(
            error ?: "Connect to a server to choose a model.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        return
    }

    val selected = settings.model ?: models.firstOrNull { it.default }?.id
    if (settings.model != null && models.none { it.id == settings.model }) {
        Text(
            "Your chosen model (${settings.model}) is not offered by this server now. Pick another one.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.error,
        )
    }

    val (usable, unusable) = models.partition { it.available }
    Column(Modifier.selectableGroup()) {
        groupModels(usable).forEach { (provider, list) ->
            ProviderHeader(provider, local = list.first().local)
            list.forEach { m ->
                ModelChoice(m, selected == m.id) {
                    scope.launch { settingsRepo.setModel(if (m.default) null else m.id) }
                }
            }
        }
    }

    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(
            enabled = !checking,
            onClick = {
                scope.launch {
                    checking = true
                    try {
                        models = api.checkProviders().models
                        error = null
                    } catch (e: ApiException) {
                        error = e.message
                    } finally {
                        checking = false
                    }
                }
            },
        ) { Text("Check providers again") }
        if (checking) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
        if (unusable.isNotEmpty()) {
            TextButton(onClick = { showUnavailable = !showUnavailable }) {
                Text(if (showUnavailable) "Hide unavailable" else "Unavailable (${unusable.size})")
            }
        }
    }
    error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }

    if (showUnavailable) {
        groupModels(unusable).forEach { (provider, list) ->
            ProviderHeader(provider, local = list.first().local)
            list.forEach { m -> ModelChoice(m, selected = false, enabled = false) {} }
        }
    }

    Row(
        Modifier
            .fillMaxWidth()
            .toggleable(
                value = settings.allowFallback,
                role = Role.Switch,
                onValueChange = { v -> scope.launch { settingsRepo.setAllowFallback(v) } },
            )
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text("Use a backup model if the chosen one fails", style = MaterialTheme.typography.bodyLarge)
            Text(
                "Your conversation then goes to the backup model's provider, and the reply says which model " +
                    "answered. A model on your own server never hands over to a cloud provider.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(checked = settings.allowFallback, onCheckedChange = null, modifier = Modifier.padding(start = 12.dp))
    }
}

@Composable
private fun ProviderHeader(name: String, local: Boolean) {
    Text(
        if (local) "$name · on your server" else name,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 10.dp, bottom = 2.dp),
    )
}

@Composable
private fun ModelChoice(model: ModelInfo, selected: Boolean, enabled: Boolean = true, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null, enabled = enabled)
        Column(Modifier.padding(start = 12.dp)) {
            Text(
                model.displayName + if (model.default) "  · server default" else "",
                style = MaterialTheme.typography.bodyLarge,
                color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            model.statusLine()?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (model.status == "degraded") LocalFreefallExtras.current.warn else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
