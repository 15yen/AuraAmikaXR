package com.example.auraamikaxr.audio

import com.example.auraamikaxr.network.DialogWire
import com.example.auraamikaxr.network.OpenAmikaHttp
import com.example.auraamikaxr.network.ServerEndpoint
import java.io.IOException
import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Request
import okhttp3.Response

internal fun interface TtsLoader {
    suspend fun load(endpoint: ServerEndpoint, payload: ClipPayload): WavPcm
}

internal class OpenAmikaTtsLoader : TtsLoader {
    private val client = OpenAmikaHttp.client.newBuilder().callTimeout(5, TimeUnit.SECONDS).build()

    override suspend fun load(endpoint: ServerEndpoint, payload: ClipPayload): WavPcm =
        withContext(Dispatchers.Default) {
            val bytes = when (payload) {
                is ClipPayload.Encoded -> {
                    if (payload.format != "wav") throw AudioFailure("unsupported_format")
                    try {
                        Base64.getDecoder().decode(payload.base64)
                    } catch (_: IllegalArgumentException) {
                        throw AudioFailure("invalid_base64")
                    }
                }
                is ClipPayload.Sfx -> loadSfx(endpoint, payload.filename)
            }
            if (bytes.size > DialogWire.MAX_WAV_BYTES) throw AudioFailure("wav_size")
            WavParser.parse(bytes)
        }

    private suspend fun loadSfx(endpoint: ServerEndpoint, filename: String): ByteArray =
        suspendCancellableCoroutine { continuation ->
            val url = endpoint.sfxUrl(filename)
            if (url == null) {
                continuation.resumeWithException(AudioFailure("sfx_path"))
                return@suspendCancellableCoroutine
            }
            val call = client.newCall(Request.Builder().url(url.toASCIIString()).build())
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    continuation.resumeWithException(AudioFailure("sfx_io"))
                }

                override fun onResponse(call: Call, response: Response) {
                    val result = try {
                        response.use {
                            if (!it.isSuccessful) throw AudioFailure(if (it.code == 404) "sfx_missing" else "sfx_http")
                            val source = it.body?.source() ?: throw AudioFailure("sfx_empty")
                            if (source.request(DialogWire.MAX_WAV_BYTES.toLong() + 1)) throw AudioFailure("wav_size")
                            source.readByteArray()
                        }
                    } catch (e: AudioFailure) {
                        continuation.resumeWithException(e)
                        return
                    } catch (_: IOException) {
                        continuation.resumeWithException(AudioFailure("sfx_io"))
                        return
                    }
                    continuation.resume(result)
                }
            })
        }
}
