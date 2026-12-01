package com.example.auraamikaxr.network

import com.example.auraamikaxr.diagnostics.DiagnosticCategory
import com.example.auraamikaxr.diagnostics.DiagnosticLogger
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import javax.net.ssl.SSLException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject

class OpenAmikaHealth(private val logger: DiagnosticLogger) {
    suspend fun check(endpoint: ServerEndpoint): String = withContext(Dispatchers.IO) {
        val connection = endpoint.healthUrl.toURL().openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "GET"
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.connectTimeout = 5_000
            connection.readTimeout = 5_000
            val status = connection.responseCode
            if (status != HttpURLConnection.HTTP_OK) {
                failure("HTTP $status")
            } else {
                val data = connection.inputStream.use { it.readNBytes(MAX_RESPONSE_BYTES + 1) }
                if (data.size > MAX_RESPONSE_BYTES) {
                    failure("応答サイズが上限を超えています。")
                } else {
                    val body = JSONObject(data.toString(Charsets.UTF_8))
                    if (body.optString("app") != "OpenAmika" || body.optString("status") != "ok") {
                        failure("HTTP 200 · OpenAmika の正常応答を確認できません。")
                    } else {
                        logger.info(DiagnosticCategory.NETWORK, "HEALTH_OK", "GET /health HTTP 200")
                        "接続 OK · HTTP 200 · OpenAmika"
                    }
                }
            }
        } catch (_: SSLException) {
            failure("TLS エラー。接続先の名前と証明書の信頼設定を確認してください。")
        } catch (_: SocketTimeoutException) {
            failure("接続がタイムアウトしました。")
        } catch (_: JSONException) {
            failure("HTTP 200 · 応答を JSON として読み取れません。")
        } catch (error: IOException) {
            failure("接続できません（${error.javaClass.simpleName}）。")
        } finally {
            connection.disconnect()
        }
    }

    private fun failure(reason: String): String {
        logger.warn(DiagnosticCategory.NETWORK, "HEALTH_FAILED", reason)
        return reason
    }

    private companion object {
        const val MAX_RESPONSE_BYTES = 4096
    }
}
