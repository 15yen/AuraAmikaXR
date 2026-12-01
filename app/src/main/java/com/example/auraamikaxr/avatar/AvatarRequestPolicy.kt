package com.example.auraamikaxr.avatar

import com.example.auraamikaxr.network.ServerEndpoint
import java.net.URI
import java.net.URISyntaxException

internal enum class AvatarRequest(val responseStatus: Int?) {
    StageDocument(200),
    WebViewDefault(null),
    Forbidden(403),
}

internal class AvatarRequestPolicy(private val endpoint: ServerEndpoint) {
    val stageUrl = endpoint.baseUrl + STAGE_PATH

    val contentSecurityPolicy: String = buildString {
        append("default-src 'none'; script-src 'unsafe-inline' 'unsafe-eval'")
        RENDERER_SCRIPTS.forEach { append(" ${endpoint.baseUrl}$it") }
        append("; style-src 'unsafe-inline'; img-src ${endpoint.baseUrl}$MODEL_ASSETS data: blob:;")
        append(" connect-src ${endpoint.baseUrl}$MODEL_REGISTRY ${endpoint.baseUrl}$MODEL_REGISTRY/ ${endpoint.baseUrl}$MODEL_ASSETS;")
        append(" base-uri 'none'; form-action 'none'")
    }

    fun intercept(method: String, url: String, mainFrame: Boolean): AvatarRequest {
        if (method != "GET") return AvatarRequest.Forbidden
        if (!mainFrame && url == "data:,") return AvatarRequest.WebViewDefault
        if (!endpoint.isSameOrigin(url)) return AvatarRequest.Forbidden
        val uri = try {
            URI(url)
        } catch (_: URISyntaxException) {
            return AvatarRequest.Forbidden
        }
        if (mainFrame) {
            return if (uri.rawPath == STAGE_PATH && uri.rawQuery == null && uri.rawFragment == null) {
                AvatarRequest.StageDocument
            } else AvatarRequest.Forbidden
        }
        val path = uri.path ?: return AvatarRequest.Forbidden
        if (uri.rawFragment != null || '\\' in path || path.split('/').any { it == "." || it == ".." }) {
            return AvatarRequest.Forbidden
        }
        return if (path == MODEL_REGISTRY || MODEL_METADATA.matches(path) ||
            (path.startsWith(MODEL_ASSETS) && path.length > MODEL_ASSETS.length) || path in RENDERER_SCRIPTS
        ) AvatarRequest.WebViewDefault else AvatarRequest.Forbidden
    }

    private companion object {
        const val STAGE_PATH = "/__aura_amika_xr__/stage"
        const val MODEL_REGISTRY = "/api/avatar/models"
        const val MODEL_ASSETS = "/avatar_models/"
        val MODEL_METADATA = Regex("$MODEL_REGISTRY/[^/]+/(motions|banks)")
        val RENDERER_SCRIPTS = setOf(
            "/ui/vendor/live2dcubismcore.min.js",
            "/ui/vendor/pixi-legacy.min.js",
            "/ui/vendor/cubism4.min.js",
            "/ui/live2d-engine.js",
        )
    }
}
