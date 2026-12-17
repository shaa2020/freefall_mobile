package app.freefall.mobile.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.freefall.mobile.data.Connection
import app.freefall.mobile.ui.theme.LocalFreefallExtras

@Composable
fun ConnectionBadge(connection: Connection, modifier: Modifier = Modifier) {
    val extras = LocalFreefallExtras.current
    val (color, label) = when (connection) {
        Connection.Checking -> extras.warn to "Connecting…"
        is Connection.Online -> extras.ok to "Connected"
        is Connection.Offline -> MaterialTheme.colorScheme.error to "Offline"
    }
    Row(
        modifier.semantics { contentDescription = "Server status: $label" },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(8.dp).background(color, CircleShape))
        Spacer(Modifier.width(6.dp))
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
