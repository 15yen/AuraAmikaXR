package com.example.auraamikaxr.network

import com.example.auraamikaxr.audio.Pcm16Framer
import java.net.ConnectException
import java.net.ProtocolException
import java.net.SocketTimeoutException
import java.net.URI
import java.net.UnknownHostException
import java.security.cert.CertificateException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString.Companion.toByteString

internal fun interface DialogTransport {
    fun open(url: URI, onEvent: (DialogTransportEvent) -> Unit): DialogSocket
}

internal interface DialogSocket {
    fun send(text: String): Boolean
    fun sendPcm(frame: ByteArray): Boolean
    fun cancel()
}

internal sealed interface DialogTransportEvent {
    data class Message(val event: DialogEvent) : DialogTransportEvent
    data class Closed(val code: Int) : DialogTransportEvent
    data class Failed(val kind: DialogFailure, val httpStatus: Int? = null) : DialogTransportEvent
}

internal enum class DialogFailure(val explanation: String) {
    Tls("TLS 証明書または接続先の名前を確認してください。"),
    Dns("サーバー名を解決できません。"),
    Timeout("サーバーからの応答がタイムアウトしました。"),
    Unreachable("サーバーに接続できません。LAN と接続先を確認してください。"),
    Http("WebSocket の HTTP 接続が拒否されました。"),
    Protocol("WebSocket の応答形式が正しくありません。"),
    Io("WebSocket の通信が中断されました。"),
}

internal class OkHttpDialogTransport : DialogTransport {
    override fun open(url: URI, onEvent: (DialogTransportEvent) -> Unit): DialogSocket {
        val request = Request.Builder().url(url.toASCIIString()).build()
        val websocket = OpenAmikaHttp.client.newWebSocket(request, object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                DialogWire.parse(text)?.let { onEvent(DialogTransportEvent.Message(it)) }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
                onEvent(DialogTransportEvent.Closed(code))
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                onEvent(classifyDialogFailure(t, response?.code))
            }
        })
        return object : DialogSocket {
            override fun send(text: String): Boolean = websocket.send(text)
            override fun sendPcm(frame: ByteArray): Boolean =
                frame.size == Pcm16Framer.FRAME_BYTES && websocket.queueSize() <= 64 * 1024 &&
                    websocket.send(frame.toByteString())
            override fun cancel() = websocket.cancel()
        }
    }

}

internal object OpenAmikaHttp {
    // Android's default trust manager and hostname verifier apply the app's Network Security Config.
    val client = OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .pingInterval(15, TimeUnit.SECONDS)
        .build()
}

internal fun classifyDialogFailure(error: Throwable, httpStatus: Int?): DialogTransportEvent.Failed {
    val kind = when {
        error is SSLException || error.cause is CertificateException -> DialogFailure.Tls
        httpStatus != null && httpStatus != 101 -> DialogFailure.Http
        error is UnknownHostException -> DialogFailure.Dns
        error is SocketTimeoutException -> DialogFailure.Timeout
        error is ConnectException -> DialogFailure.Unreachable
        error is ProtocolException -> DialogFailure.Protocol
        else -> DialogFailure.Io
    }
    return DialogTransportEvent.Failed(kind, httpStatus?.takeUnless { it == 101 })
}
