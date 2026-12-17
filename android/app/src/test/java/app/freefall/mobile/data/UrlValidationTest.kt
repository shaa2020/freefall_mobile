package app.freefall.mobile.data

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class UrlValidationTest {
    @Test fun loopbackHttpAndAnyHttpsAreAccepted() {
        assertNull(SettingsRepository.validateBaseUrl("http://127.0.0.1:8000"))
        assertNull(SettingsRepository.validateBaseUrl("http://10.0.2.2:8000"))
        assertNull(SettingsRepository.validateBaseUrl("https://api.example.com"))
    }

    @Test fun cleartextToTheNetworkIsRefused() {
        assertNotNull(SettingsRepository.validateBaseUrl("http://192.168.1.20:8000"))
        assertNotNull(SettingsRepository.validateBaseUrl("http://example.com"))
    }

    @Test fun garbageAndPathsAreRefused() {
        assertNotNull(SettingsRepository.validateBaseUrl("not a url"))
        assertNotNull(SettingsRepository.validateBaseUrl("https://api.example.com/v1"))
    }
}
