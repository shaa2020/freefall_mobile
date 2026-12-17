package app.freefall.mobile.ui.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import app.freefall.mobile.AppContainer
import app.freefall.mobile.data.AppSettings
import app.freefall.mobile.ui.chat.ChatScreen
import app.freefall.mobile.ui.chat.ChatViewModel
import app.freefall.mobile.ui.history.HistoryScreen
import app.freefall.mobile.ui.history.HistoryViewModel
import app.freefall.mobile.ui.onboarding.OnboardingScreen
import app.freefall.mobile.ui.settings.SettingsScreen
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

object Routes {
    const val ONBOARDING = "onboarding"
    const val CHAT = "chat"
    const val HISTORY = "history"
    const val SETTINGS = "settings"
}

@Composable
fun AppNav(container: AppContainer, settings: AppSettings) {
    val nav = rememberNavController()
    val scope = rememberCoroutineScope()
    // Decided once: changing a NavHost's start destination later would rebuild the graph.
    val start = remember { if (settings.onboardingDone) Routes.CHAT else Routes.ONBOARDING }

    NavHost(navController = nav, startDestination = start) {
        composable(Routes.ONBOARDING) {
            OnboardingScreen(onFinish = {
                scope.launch { container.settings.setOnboardingDone() }
                nav.navigate(Routes.CHAT) { popUpTo(Routes.ONBOARDING) { inclusive = true } }
            })
        }
        composable(Routes.CHAT) { entry ->
            val chat: ChatViewModel = viewModel(
                viewModelStoreOwner = entry,
                factory = viewModelFactory {
                    initializer {
                        ChatViewModel(
                            service = container.api,
                            selectedModel = { container.settings.settings.first().model },
                            allowFallback = { container.settings.settings.first().allowFallback },
                            onNetworkTrouble = { container.connection.check() },
                        )
                    }
                },
            )
            val connection by container.connection.state.collectAsStateWithLifecycle()
            DisposableEffect(Unit) {
                container.connection.startPolling()
                onDispose { container.connection.stopPolling() }
            }
            // A conversation picked (or deleted) in History comes back through the saved state.
            val picked by entry.savedStateHandle.getStateFlow<String?>(PICKED, null).collectAsStateWithLifecycle()
            val deleted by entry.savedStateHandle.getStateFlow<String?>(DELETED, null).collectAsStateWithLifecycle()
            LaunchedEffect(picked) {
                picked?.let { chat.load(it); entry.savedStateHandle[PICKED] = null }
            }
            LaunchedEffect(deleted) {
                deleted?.let {
                    if (chat.state.value.conversationId == it) chat.newConversation()
                    entry.savedStateHandle[DELETED] = null
                }
            }
            ChatScreen(
                viewModel = chat,
                connection = connection,
                onOpenHistory = { nav.navigate(Routes.HISTORY) },
                onOpenSettings = { nav.navigate(Routes.SETTINGS) },
                onRetryConnection = { container.connection.check() },
            )
        }
        composable(Routes.HISTORY) {
            val history: HistoryViewModel = viewModel(factory = viewModelFactory { initializer { HistoryViewModel(container.api) } })
            HistoryScreen(
                viewModel = history,
                onBack = { nav.popBackStack() },
                onOpen = { id ->
                    nav.previousBackStackEntry?.savedStateHandle?.set(PICKED, id)
                    nav.popBackStack()
                },
                onDeleted = { id -> nav.previousBackStackEntry?.savedStateHandle?.set(DELETED, id) },
            )
        }
        composable(Routes.SETTINGS) {
            SettingsScreen(
                settingsRepo = container.settings,
                api = container.api,
                monitor = container.connection,
                onBack = { nav.popBackStack() },
            )
        }
    }

    // "Show introduction again" in Settings clears the flag: go back to onboarding.
    LaunchedEffect(settings.onboardingDone) {
        if (!settings.onboardingDone && nav.currentDestination?.route != Routes.ONBOARDING) {
            nav.navigate(Routes.ONBOARDING) { popUpTo(0) }
        }
    }
}

private const val PICKED = "picked_conversation"
private const val DELETED = "deleted_conversation"
