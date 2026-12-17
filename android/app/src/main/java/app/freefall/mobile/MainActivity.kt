package app.freefall.mobile

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.lifecycleScope
import app.freefall.mobile.data.AppSettings
import app.freefall.mobile.ui.navigation.AppNav
import app.freefall.mobile.ui.theme.FreefallTheme
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        val splash = installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val container = (application as FreefallApp).container

        var settings by mutableStateOf<AppSettings?>(null)
        // Hold the splash screen until we know whether to show onboarding.
        splash.setKeepOnScreenCondition { settings == null }
        lifecycleScope.launch {
            container.settings.refreshTokenState()
            container.settings.settings.collect { settings = it }
        }
        container.connection.check()

        setContent {
            val current = settings ?: return@setContent
            FreefallTheme(mode = current.themeMode) {
                AppNav(container, current)
            }
        }
    }
}
