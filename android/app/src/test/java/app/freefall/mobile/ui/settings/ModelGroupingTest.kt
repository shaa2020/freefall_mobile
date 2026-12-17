package app.freefall.mobile.ui.settings

import app.freefall.mobile.data.ModelInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ModelGroupingTest {
    private fun m(id: String, provider: String, local: Boolean = false, status: String = "ready", msg: String? = null) =
        ModelInfo(id, providerName = provider, local = local, status = status, statusMessage = msg)

    @Test fun groupsByProviderWithLocalServersLast() {
        val groups = groupModels(listOf(
            m("ollama:a", "Ollama", local = true),
            m("anthropic:x", "Anthropic"),
            m("openai:y", "OpenAI"),
            m("anthropic:z", "Anthropic"),
        ))
        assertEquals(listOf("Anthropic", "OpenAI", "Ollama"), groups.map { it.first })
        assertEquals(listOf("anthropic:x", "anthropic:z"), groups[0].second.map { it.id }) // server order kept
    }

    @Test fun statusLinesExplainWhatIsWrong() {
        assertNull(m("a:b", "A").statusLine())
        assertNull(m("a:b", "A", status = "unknown").statusLine())
        assertEquals("Failed a moment ago.", m("a:b", "A", status = "degraded").statusLine())
        assertEquals("The server has no API key for A.",
            m("a:b", "A", status = "not_configured", msg = "The server has no API key for A.").statusLine())
        assertEquals("Not available on this server.", m("a:b", "A", status = "not_found").statusLine())
    }
}
