package app.freefall.mobile.ui.history

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.freefall.mobile.R
import app.freefall.mobile.data.ApiException
import app.freefall.mobile.data.ConversationSummary
import app.freefall.mobile.data.FreefallApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

data class HistoryState(
    val query: String = "",
    val loading: Boolean = true,
    val items: List<ConversationSummary> = emptyList(),
    val error: String? = null,
)

class HistoryViewModel(private val api: FreefallApi) : ViewModel() {
    private val _state = MutableStateFlow(HistoryState())
    val state: StateFlow<HistoryState> = _state
    private var searchJob: Job? = null

    fun refresh() = load(_state.value.query, debounce = false)

    fun onQuery(q: String) {
        _state.update { it.copy(query = q) }
        load(q, debounce = true)
    }

    @OptIn(FlowPreview::class)
    private fun load(q: String, debounce: Boolean) {
        searchJob?.cancel()
        searchJob = viewModelScope.launch {
            if (debounce) delay(300)
            _state.update { it.copy(loading = true, error = null) }
            try {
                val items = api.conversations(q).conversations
                _state.update { it.copy(loading = false, items = items) }
            } catch (e: ApiException) {
                _state.update { it.copy(loading = false, error = e.message) }
            }
        }
    }

    fun rename(id: String, title: String) = viewModelScope.launch {
        try {
            val updated = api.rename(id, title)
            _state.update { s -> s.copy(items = s.items.map { if (it.id == id) updated else it }) }
        } catch (e: ApiException) {
            _state.update { it.copy(error = e.message) }
        }
    }

    fun delete(id: String) = viewModelScope.launch {
        try {
            api.delete(id)
            _state.update { s -> s.copy(items = s.items.filterNot { it.id == id }) }
        } catch (e: ApiException) {
            _state.update { it.copy(error = e.message) }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun HistoryScreen(viewModel: HistoryViewModel, onBack: () -> Unit, onOpen: (String) -> Unit, onDeleted: (String) -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var renaming by remember { mutableStateOf<ConversationSummary?>(null) }
    var deleting by remember { mutableStateOf<ConversationSummary?>(null) }
    LaunchedEffect(Unit) { viewModel.refresh() }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Conversations") },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(painterResource(R.drawable.ic_back), contentDescription = "Back") }
                },
                actions = {
                    IconButton(onClick = viewModel::refresh) { Icon(painterResource(R.drawable.ic_refresh), contentDescription = "Refresh") }
                },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            OutlinedTextField(
                value = state.query,
                onValueChange = viewModel::onQuery,
                leadingIcon = { Icon(painterResource(R.drawable.ic_search), contentDescription = null) },
                placeholder = { Text("Search conversations") },
                singleLine = true,
                shape = RoundedCornerShape(24.dp),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            )
            state.error?.let {
                Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(horizontal = 16.dp))
            }
            Box(Modifier.fillMaxSize()) {
                if (state.loading && state.items.isEmpty()) {
                    CircularProgressIndicator(Modifier.align(Alignment.Center))
                } else if (state.items.isEmpty()) {
                    Text(
                        if (state.query.isBlank()) "No conversations yet." else "Nothing matches “${state.query}”.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.align(Alignment.Center),
                    )
                } else {
                    LazyColumn(Modifier.fillMaxSize()) {
                        items(state.items, key = { it.id }) { c ->
                            ListItem(
                                supportingContent = { Text(formatTime(c.updatedAt) + " · long-press to rename") },
                                trailingContent = {
                                    IconButton(onClick = { deleting = c }) {
                                        Icon(painterResource(R.drawable.ic_delete), contentDescription = "Delete ${c.title}")
                                    }
                                },
                                modifier = Modifier.combinedClickable(
                                    onClickLabel = "Open",
                                    onLongClickLabel = "Rename",
                                    onLongClick = { renaming = c },
                                    onClick = { onOpen(c.id) },
                                ),
                            ) {
                                Text(c.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            HorizontalDivider()
                        }
                    }
                }
            }
        }
    }

    deleting?.let { c ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete conversation?") },
            text = { Text("“${c.title}” and all its messages are removed from the server. This cannot be undone.") },
            confirmButton = {
                TextButton(onClick = { viewModel.delete(c.id); onDeleted(c.id); deleting = null }) {
                    Text("Delete", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } },
        )
    }
    renaming?.let { c ->
        var title by remember(c.id) { mutableStateOf(c.title) }
        AlertDialog(
            onDismissRequest = { renaming = null },
            title = { Text("Rename") },
            text = { OutlinedTextField(value = title, onValueChange = { title = it }, singleLine = true) },
            confirmButton = {
                TextButton(enabled = title.isNotBlank(), onClick = { viewModel.rename(c.id, title); renaming = null }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { renaming = null }) { Text("Cancel") } },
        )
    }
}

private fun formatTime(epochSeconds: Double): String =
    DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date((epochSeconds * 1000).toLong()))
