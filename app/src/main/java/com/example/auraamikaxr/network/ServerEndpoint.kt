package com.example.auraamikaxr.network

import java.net.URI
import java.net.URISyntaxException
import java.util.Locale

class ServerEndpoint private constructor(private val origin: URI) {
    val baseUrl: String get() = origin.toASCIIString()
    val healthUrl: URI get() = origin.resolve("/health")
    val useUrl: String get() = origin.resolve("/use").toASCIIString()
    val dialogUrl: URI get() = websocketUrl("/ws/dialog")
    val cameraUrl: URI get() = websocketUrl("/ws/camera")
    val visionUrl: URI get() = origin.resolve("/api/vision")

    internal fun sfxUrl(filename: String): URI? {
        if (filename.length !in 5..200 || !filename.endsWith(".wav", ignoreCase = true) ||
            filename.any { it.isISOControl() || it == '/' || it == '\\' }
        ) return null
        return URI(origin.scheme, null, origin.host, origin.port, "/static/sfx/$filename", null, null)
    }

    private fun websocketUrl(path: String): URI = URI(
        if (origin.scheme == "https") "wss" else "ws",
        null, origin.host, origin.port, path, null, null,
    )

    fun isSameOrigin(url: String): Boolean {
        val uri = parseUri(url) ?: return false
        return uri.rawUserInfo == null &&
            origin.scheme.equals(uri.scheme, ignoreCase = true) &&
            origin.host.equals(uri.host, ignoreCase = true) &&
            effectivePort(origin) == effectivePort(uri)
    }

    companion object {
        fun fromPreference(value: String?, allowLanHttp: Boolean): ServerEndpoint? = try {
            value?.let { parse(it, allowLanHttp) }
        } catch (_: IllegalArgumentException) {
            null
        }

        fun parse(input: String, allowLanHttp: Boolean): ServerEndpoint {
            val uri = requireNotNull(parseUri(input.trim())) { "正しい Base URL を入力してください。" }
            val scheme = uri.scheme?.lowercase(Locale.ROOT)
            val host = uri.host?.lowercase(Locale.ROOT)
            require((scheme == "http" || scheme == "https") && !host.isNullOrEmpty()) {
                "HTTP または HTTPS のホストを指定してください。"
            }
            require(
                uri.rawUserInfo == null && uri.rawQuery == null && uri.rawFragment == null &&
                    (uri.rawPath.isEmpty() || uri.rawPath == "/") &&
                    (uri.port == -1 || uri.port in 1..65535) && !uri.rawAuthority.endsWith(":"),
            ) {
                "Base URL にはホストとポートを指定してください。"
            }
            require(scheme == "https" || (allowLanHttp && uri.port == 8080 && isPrivateIpv4(host))) {
                "HTTP は開発ビルドで LAN のプライベート IPv4 とポート 8080 に限り利用できます。"
            }
            return ServerEndpoint(URI(scheme, null, host, uri.port, null, null, null))
        }

        private fun parseUri(text: String): URI? = try {
            URI(text)
        } catch (_: URISyntaxException) {
            null
        }

        private fun effectivePort(uri: URI): Int {
            return if (uri.port >= 0) uri.port else if (uri.scheme.equals("https", true)) 443 else 80
        }

        private fun isPrivateIpv4(host: String): Boolean {
            val octets = host.split('.').mapNotNull { part ->
                part.toIntOrNull()?.takeIf { it in 0..255 && it.toString() == part }
            }
            if (octets.size != 4) return false
            val (first, second) = octets
            return first == 10 || (first == 172 && second in 16..31) || (first == 192 && second == 168)
        }
    }
}
