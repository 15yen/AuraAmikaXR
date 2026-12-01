package com.example.auraamikaxr.network

import com.example.auraamikaxr.camera.JpegNormalizer
import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString.Companion.toByteString

internal data class VisionStatus(
    val enabled: Boolean,
    val feedConnected: Boolean?,
    val cameraClients: Int,
    val description: String,
    val descriptionAgeSeconds: Double?,
)

internal interface VisionTransport {
    suspend fun openCamera(endpoint: ServerEndpoint): VisionFeed
    suspend fun status(endpoint: ServerEndpoint): VisionStatus
}

internal interface VisionFeed {
    /** Returns false when a prior frame is still queued. No additional frame is enqueued. */
    fun offerFrame(jpeg: ByteArray): Boolean
    fun close()
}

internal class VisionNetworkException(val code: String, message: String) : Exception(message)

internal class OkHttpVisionTransport : VisionTransport {
    private val http = OpenAmikaHttp.client.newBuilder().callTimeout(3, TimeUnit.SECONDS).build()

    override suspend fun openCamera(endpoint: ServerEndpoint): VisionFeed {
        return suspendCancellableCoroutine { cont ->
            val request = Request.Builder().url(endpoint.cameraUrl.toASCIIString()).build()
            val failure = AtomicReference<VisionNetworkException?>(null)
            val socket = OpenAmikaHttp.client.newWebSocket(request, object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    val feed = object : VisionFeed {
                        override fun offerFrame(jpeg: ByteArray): Boolean {
                            require(jpeg.isNotEmpty() && jpeg.size < JpegNormalizer.LIMIT_BYTES)
                            failure.get()?.let { throw it }
                            if (webSocket.queueSize() > 0) return false
                            if (!webSocket.send(jpeg.toByteString())) throw cameraDisconnected()
                            return true
                        }

                        override fun close() = webSocket.cancel()
                    }
                    cont.resume(feed) { _, value, _ -> value.close() }
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    failure.set(cameraDisconnected())
                    webSocket.close(1000, null)
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    val error = networkError(t, response?.code)
                    failure.set(error)
                    if (cont.isActive) cont.resumeWithException(error)
                }
            })
            cont.invokeOnCancellation { socket.cancel() }
        }
    }

    override suspend fun status(endpoint: ServerEndpoint): VisionStatus = suspendCancellableCoroutine { cont ->
        val request = Request.Builder().url(endpoint.visionUrl.toASCIIString()).header("Cache-Control", "no-cache").build()
        val call = http.newCall(request)
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                cont.resumeWithException(networkError(e, null))
            }

            override fun onResponse(call: Call, response: Response) {
                val result = runCatching {
                    response.use {
                        if (!it.isSuccessful) {
                            throw VisionNetworkException("http_${it.code}", "視覚状態の取得に失敗しました（HTTP ${it.code}）。")
                        }
                        val source = it.body?.source() ?: throw invalidStatus()
                        if (source.request(32_769L)) throw invalidStatus()
                        parseVisionStatus(source.readUtf8())
                    }
                }
                val failure = result.exceptionOrNull()
                if (failure is IOException) cont.resumeWithException(networkError(failure, null))
                else cont.resumeWith(result)
            }
        })
    }

    private fun cameraDisconnected() = VisionNetworkException("camera_closed", "画像送信の接続が切れました。")

    private fun networkError(error: Throwable, httpStatus: Int?): VisionNetworkException {
        val failure = classifyDialogFailure(error, httpStatus)
        val detail = failure.httpStatus?.let { "HTTP $it" } ?: failure.kind.explanation
        return VisionNetworkException(failure.kind.name, "視覚通信: $detail")
    }
}

internal fun parseVisionStatus(text: String): VisionStatus = try {
    val obj = JsonParser.parseString(text).asJsonObject
    val service = obj.get("service")?.takeIf { it.isJsonObject }?.asJsonObject
    val feed = service?.get("feed_connected")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.asBoolean
    val enabled = obj.get("enabled")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.asBoolean
        ?: throw invalidStatus()
    val clients = obj.get("camera_clients")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asInt
        ?: throw invalidStatus()
    val description = obj.get("description")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString.orEmpty()
    val age = obj.get("description_age_s")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asDouble
    VisionStatus(enabled, feed, clients.coerceAtLeast(0), description, age?.takeIf { it.isFinite() && it >= 0 })
} catch (_: JsonParseException) {
    throw invalidStatus()
} catch (_: IllegalStateException) {
    throw invalidStatus()
} catch (_: NumberFormatException) {
    throw invalidStatus()
}

private fun invalidStatus() = VisionNetworkException("invalid_status", "視覚サービスの応答を読み取れませんでした。")
