package com.example.auraamikaxr.avatar

import com.example.auraamikaxr.network.ServerEndpoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AvatarRequestPolicyTest {
    private val origin = "http://10.0.0.10:8080"
    private val policy = AvatarRequestPolicy(ServerEndpoint.parse(origin, allowLanHttp = true))

    @Test
    fun servesOnlyTheExactLocalStageDocumentAsTheMainFrame() {
        assertEquals("$origin/__aura_amika_xr__/stage", policy.stageUrl)
        assertEquals(AvatarRequest.StageDocument, policy.intercept("GET", policy.stageUrl, mainFrame = true))
        assertEquals(200, policy.intercept("GET", policy.stageUrl, mainFrame = true).responseStatus)
        for (url in listOf(
            "${policy.stageUrl}?other=1",
            "$origin/__aura_amika_xr__/stage/extra",
            "$origin/api/avatar/models",
            "data:text/html;charset=utf-8;base64,PGh0bWw+",
        )) {
            assertEquals(url, 403, policy.intercept("GET", url, mainFrame = true).responseStatus)
        }
        assertEquals(403, policy.intercept("POST", policy.stageUrl, mainFrame = true).responseStatus)
        assertEquals(403, policy.intercept("GET", policy.stageUrl, mainFrame = false).responseStatus)
    }

    @Test
    fun permitsAllCurrentLive2dAssetsIncludingVersionedAndEncodedPaths() {
        val paths = listOf(
            "/api/avatar/models",
            "/api/avatar/models/Amika/motions",
            "/api/avatar/models/Amika/banks",
            "/avatar_models/Amika/AmikaV4.model3.json",
            "/avatar_models/Amika/AmikaV4.moc3?v=d398f37d",
            "/avatar_models/Amika/AmikaV4.8192/texture_00.png?v=3cab50e2",
            "/avatar_models/Amika/AmikaV4.physics3.json",
            "/avatar_models/Amika/motions/%E6%97%A5%E6%9C%AC%E8%AA%9E.motion3.json",
            "/avatar_models/Amika/expressions/smile.exp3.json",
            "/ui/vendor/live2dcubismcore.min.js",
            "/ui/vendor/pixi-legacy.min.js",
            "/ui/vendor/cubism4.min.js",
            "/ui/live2d-engine.js",
        )
        for (path in paths) {
            assertEquals(path, AvatarRequest.WebViewDefault, policy.intercept("GET", origin + path, mainFrame = false))
        }
        assertEquals(AvatarRequest.WebViewDefault, policy.intercept("GET", "data:,", mainFrame = false))
    }

    @Test
    fun rejectsExternalOriginsSocketsWriteMethodsAndUnrelatedRoutes() {
        val urls = listOf(
            "http://example.org:8080/ui/live2d-engine.js",
            "http://10.0.0.10:8443/ui/live2d-engine.js",
            "https://10.0.0.10:8080/ui/live2d-engine.js",
            "http://user@10.0.0.10:8080/api/avatar/models",
            "ws://10.0.0.10:8080/ws/dialog",
            "ws://10.0.0.10:8080/ws/camera",
            "$origin/ws/dialog",
            "$origin/ws/camera",
            "$origin/use",
            "$origin/ui/use.js",
            "$origin/api/avatar/models/Amika/other",
            "$origin/static/sfx/hello.wav",
            "$origin/avatar_models/Amika/%2e%2e/api/avatar/models",
            "not a URL",
        )
        for (url in urls) {
            assertEquals(url, 403, policy.intercept("GET", url, mainFrame = false).responseStatus)
        }
        assertEquals(403, policy.intercept("POST", "$origin/api/avatar/models/Amika/banks", mainFrame = false).responseStatus)
    }

    @Test
    fun keepsBrowserConnectionsOnTheConfiguredHttpsAssetPaths() {
        val https = "https://amika.example:8443"
        val secure = AvatarRequestPolicy(ServerEndpoint.parse(https, allowLanHttp = false))
        assertEquals(200, secure.intercept("GET", secure.stageUrl, mainFrame = true).responseStatus)
        assertEquals(AvatarRequest.WebViewDefault, secure.intercept("GET", "$https/api/avatar/models", mainFrame = false))
        assertEquals(403, secure.intercept("GET", "wss://amika.example:8443/ws/dialog", mainFrame = false).responseStatus)
        assertEquals(403, secure.intercept("GET", "wss://amika.example:8443/ws/camera", mainFrame = false).responseStatus)
        val connections = secure.contentSecurityPolicy.split(';').single { it.trimStart().startsWith("connect-src ") }
        assertTrue("$https/api/avatar/models" in connections)
        assertTrue("$https/avatar_models/" in connections)
        assertFalse("'self'" in connections || "ws:" in connections || "wss:" in connections || "/ws/" in connections)
    }
}
