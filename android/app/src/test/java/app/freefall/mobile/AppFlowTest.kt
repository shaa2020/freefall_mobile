package app.freefall.mobile

import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.captureRoboImage
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.net.ServerSocket

/**
 * The real app on the JVM: MainActivity, splash, onboarding, navigation,
 * Compose UI and OkHttp. No mocks between the screen and the network.
 *
 * - offline tests run always (the server address points at a closed port);
 * - the end-to-end test runs with -Pe2e=http://127.0.0.1:8000 against a
 *   running backend (scripts/android-test.ps1 / the Linux equivalent start one).
 *
 * Screen size matches a Pixel 10 Pro XL (about 448 x 997 dp).
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w448dp-h997dp-xxhdpi")
class AppFlowTest {
    @get:Rule val compose = createEmptyComposeRule()
    private var scenario: ActivityScenario<MainActivity>? = null

    private val app get() = ApplicationProvider.getApplicationContext<FreefallApp>()

    @After fun close() {
        scenario?.close()
    }

    private fun launch(baseUrl: String, onboardingDone: Boolean) {
        runBlocking {
            check(app.container.settings.setBaseUrlOverride(baseUrl) == null)
            app.container.settings.setOnboardingDone(onboardingDone)
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
    }

    private fun ComposeTestRule.waitFor(matcher: SemanticsMatcher, timeoutMs: Long = 15_000) =
        waitUntil(timeoutMs) { onAllNodes(matcher, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }

    private fun ComposeTestRule.shot(name: String) =
        onRoot().captureRoboImage("build/outputs/roborazzi/$name.png")

    private fun closedPort(): Int = ServerSocket(0).use { it.localPort }

    @Test fun onboardingLeadsToChatAndOfflineErrorsAreShown() {
        launch("http://127.0.0.1:${closedPort()}", onboardingDone = false)
        compose.waitFor(hasText("Meet Freefall"))
        compose.shot("01_onboarding")
        compose.onNode(hasText("Next")).performClick()
        compose.waitFor(hasText("Your server, your keys"))
        compose.onNode(hasText("Next")).performClick()
        compose.waitFor(hasText("You stay in control"))
        compose.onNode(hasText("Get started")).performClick()

        compose.waitFor(hasText("What can I help with?"))
        compose.waitFor(hasText("Offline"))
        compose.waitFor(hasText("Can't reach the Freefall server."))
        compose.shot("02_chat_offline")

        compose.onNode(hasSetTextAction()).performTextInput("Hello")
        compose.onNode(hasContentDescription("Send")).performClick()
        compose.waitFor(hasText("Retry"))
        compose.onAllNodes(hasText("Hello"), useUnmergedTree = true).fetchSemanticsNodes().let { check(it.isNotEmpty()) }
        compose.shot("03_chat_send_failed")
    }

    @Test @Config(qualifiers = "+night") fun darkThemeRenders() {
        launch("http://127.0.0.1:${closedPort()}", onboardingDone = true)
        compose.waitFor(hasText("What can I help with?"))
        compose.shot("04_chat_dark")
        compose.onNode(hasContentDescription("Settings")).performClick()
        compose.waitFor(hasText("Appearance"))
        compose.shot("05_settings_dark")
    }

    @Test fun endToEndAgainstARunningBackend() {
        val url = System.getProperty("ffm.e2e").orEmpty()
        assumeTrue("set -Pe2e=http://127.0.0.1:8000 with the backend running", url.isNotBlank())
        launch(url, onboardingDone = true)
        compose.waitFor(hasText("Connected"))

        compose.onNode(hasSetTextAction()).performTextInput("Hello from the Pixel")
        compose.onNode(hasContentDescription("Send")).performClick()
        compose.waitFor(hasText("You said: Hello from the Pixel", substring = true))
        compose.onNode(hasSetTextAction()).performTextInput("And a second message")
        compose.onNode(hasContentDescription("Send")).performClick()
        compose.waitFor(hasText("message 2 in this conversation", substring = true))
        compose.shot("06_chat_conversation")

        compose.onNode(hasContentDescription("Conversations")).performClick()
        compose.waitFor(hasText("Hello from the Pixel"))
        compose.shot("07_history")
        compose.onNode(hasText("Hello from the Pixel")).performClick()
        compose.waitFor(hasText("And a second message"))

        compose.onNode(hasContentDescription("Settings")).performClick()
        compose.waitFor(hasText("signed in as", substring = true))
        compose.shot("08_settings")
    }
}
