package com.example.auraamikaxr.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerEndpointTest {
    @Test
    fun restoresOnlyValidSavedOriginsForTheCurrentBuild() {
        assertNull(ServerEndpoint.fromPreference(null, true))
        assertNull(ServerEndpoint.fromPreference(" ", true))
        assertNull(ServerEndpoint.fromPreference("not a URL", false))
        val lan = "http://10.0.0.10:8080"
        assertNull(ServerEndpoint.fromPreference(lan, false))
        assertEquals(lan, ServerEndpoint.fromPreference(lan, true)?.baseUrl)
        assertEquals("https://amika.example:8443", ServerEndpoint.fromPreference("https://AMIKA.example:8443/", false)?.baseUrl)
    }

    @Test
    fun normalizesHttpsAndBuildsBothEndpointUrls() {
        val endpoint = ServerEndpoint.parse(" HTTPS://OpenAmika.Example:8447/ ", allowLanHttp = false)
        assertEquals("https://openamika.example:8447", endpoint.baseUrl)
        assertEquals("https://openamika.example:8447/health", endpoint.healthUrl.toString())
        assertEquals("https://openamika.example:8447/use", endpoint.useUrl)
    }

    @Test
    fun restrictsSfxToOneSameOriginPathSegmentAndEncodesJapaneseNames() {
        val endpoint = ServerEndpoint.parse("https://amika.example:8443", allowLanHttp = false)
        val sound = endpoint.sfxUrl("ため息 SFX.wav")!!
        assertEquals("/static/sfx/ため息 SFX.wav", sound.path)
        assertTrue(endpoint.isSameOrigin(sound.toASCIIString()))
        assertTrue(sound.toASCIIString().endsWith("%E3%81%9F%E3%82%81%E6%81%AF%20SFX.wav"))
        assertEquals("/static/sfx/%252Fescape.wav", endpoint.sfxUrl("%2Fescape.wav")?.rawPath)
        for (invalid in listOf("../bad.wav", "folder\\bad.wav", "https://example.net/bad.wav", "bad.mp3")) {
            assertNull(endpoint.sfxUrl(invalid))
        }
    }

    @Test
    fun cleartextRequiresDebugPrivateIpv4AndPort8080() {
        for (url in listOf("http://10.0.0.10:8080", "http://172.31.0.1:8080", "http://192.168.1.2:8080")) {
            assertEquals(url, ServerEndpoint.parse(url, allowLanHttp = true).baseUrl)
            assertThrows(IllegalArgumentException::class.java) { ServerEndpoint.parse(url, allowLanHttp = false) }
        }
        for (url in listOf("http://172.32.0.1:8080", "http://192.168.1.2:80", "http://example.net:8080", "http://10.01.0.1:8080")) {
            assertThrows(IllegalArgumentException::class.java) { ServerEndpoint.parse(url, allowLanHttp = true) }
        }
    }

    @Test
    fun rejectsCredentialsAndNonOriginUrls() {
        val rejected = listOf(
            "openamika.example", "file:///use", "https://user:pass@openamika.example",
            "https://openamika.example/use", "https://openamika.example?x=1",
            "https://openamika.example/#a", "https://openamika.example:",
            "https://openamika.example:0", "https://openamika.example:65536",
        )
        rejected.forEach { url ->
            assertThrows(IllegalArgumentException::class.java) { ServerEndpoint.parse(url, allowLanHttp = true) }
        }
    }

    @Test
    fun sameOriginChecksSchemeHostEffectivePortAndUserInfo() {
        val endpoint = ServerEndpoint.parse("https://openamika.example", allowLanHttp = false)
        assertTrue(endpoint.isSameOrigin("https://OPENAMIKA.example:443/use"))
        assertTrue(endpoint.isSameOrigin("https://openamika.example/ui/script.js"))
        assertFalse(endpoint.isSameOrigin("https://openamika.example:8447/use"))
        assertFalse(endpoint.isSameOrigin("http://openamika.example:443/use"))
        assertFalse(endpoint.isSameOrigin("https://openamika.example.another.example/use"))
        assertFalse(endpoint.isSameOrigin("https://other@openamika.example/use"))
    }
}
