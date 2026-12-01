package com.example.auraamikaxr.avatar

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.net.http.SslError
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import com.example.auraamikaxr.diagnostics.DiagnosticCategory.AVATAR
import com.example.auraamikaxr.diagnostics.DiagnosticLogger
import com.example.auraamikaxr.network.ServerEndpoint
import com.google.gson.JsonParser

internal class AvatarWebStage(private val logger: DiagnosticLogger) {
    val slot = WebViewSlot { logger.info(AVATAR, "AVATAR_WEBVIEW_CLOSED", "stage=live2d") }
    private val handler = Handler(Looper.getMainLooper())
    private var currentFrame = AvatarFrame()
    private val framing = AvatarFramingBridge()
    private var currentRms = 0f
    private var ready = false
    private var lastPayload: String? = null
    private var lastFrameSent: AvatarFrame? = null
    private var lastEmotion: String? = null
    private var lastMouthUpdate = 0L

    fun open(endpoint: ServerEndpoint, onStatus: (String?) -> Unit) {
        slot.open { context -> create(context, endpoint, onStatus) }
    }

    fun close() {
        handler.removeCallbacksAndMessages(null)
        ready = false
        framing.detach()
        lastPayload = null
        lastFrameSent = null
        lastEmotion = null
        lastMouthUpdate = 0L
        slot.close()
    }

    fun render(frame: AvatarFrame, rms: Float) {
        val immediate = frame != currentFrame || (rms == 0f && currentRms != 0f)
        currentFrame = frame
        currentRms = rms
        if (immediate || SystemClock.elapsedRealtime() - lastMouthUpdate >= 33L) sendFrame()
    }

    fun setFraming(value: AvatarFraming) {
        if (framing.value == value) return
        slot.view?.let { applyBackground(it, value) }
        framing.update(value)
    }

    private fun applyBackground(web: WebView, value: AvatarFraming) {
        web.setBackgroundColor(if (value.transparent) Color.TRANSPARENT else 0xFF131B28.toInt())
    }

    private fun sendFrame() {
        val web = slot.view ?: return
        if (!ready) return
        val payload = currentFrame.bridgeJson(currentRms)
        if (payload == lastPayload) return
        val reportEmotion = lastFrameSent != currentFrame
        lastPayload = payload
        lastFrameSent = currentFrame
        lastMouthUpdate = SystemClock.elapsedRealtime()
        val script = "window.AuraStage?.applyFrame($payload)"
        if (reportEmotion) {
            web.evaluateJavascript(script) { result ->
                val key = readJsString(result)?.takeIf(EMOTION::matches)
                if (slot.view === web && key != null && lastEmotion != key) {
                    lastEmotion = key
                    logger.info(AVATAR, "AVATAR_EMOTION", "key=$key")
                }
            }
        } else {
            web.evaluateJavascript(script, null)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun create(context: Context, endpoint: ServerEndpoint, onStatus: (String?) -> Unit): WebView {
        val web = WebView(context).apply {
            applyBackground(this, framing.value)
            isHorizontalScrollBarEnabled = false
            isVerticalScrollBarEnabled = false
            importantForAccessibility = WebView.IMPORTANT_FOR_ACCESSIBILITY_NO
            settings.javaScriptEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.domStorageEnabled = false
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            settings.mediaPlaybackRequiresUserGesture = true
            settings.setSupportZoom(false)
            settings.builtInZoomControls = false
            settings.displayZoomControls = false
            settings.useWideViewPort = true
            settings.loadWithOverviewMode = false
            settings.textZoom = 100
        }
        val policy = AvatarRequestPolicy(endpoint)
        val page = context.assets.open("avatar/stage.html").bufferedReader().use { it.readText() }
        val script = context.assets.open("avatar/stage.js").bufferedReader().use { it.readText() }
        val document = page.replace("@@STAGE_JS@@", script.replace("/*__AURA_INITIAL_FRAMING__*/ null", framing.value.bridgeJson()))
            .toByteArray(Charsets.UTF_8)
        val documentHeaders = mapOf(
            "Content-Security-Policy" to policy.contentSecurityPolicy,
            "Cache-Control" to "no-store",
        )
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = true

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                return when (policy.intercept(request.method, request.url.toString(), request.isForMainFrame)) {
                    AvatarRequest.StageDocument -> {
                        logger.info(AVATAR, "AVATAR_STAGE_SERVED", "status=200")
                        WebResourceResponse("text/html", "UTF-8", 200, "OK", documentHeaders, document.inputStream())
                    }
                    AvatarRequest.WebViewDefault -> null
                    AvatarRequest.Forbidden -> WebResourceResponse(
                        "text/plain", "UTF-8", 403, "Forbidden", emptyMap(), byteArrayOf().inputStream(),
                    )
                }
            }

            override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
                handler.cancel()
                logger.warn(AVATAR, "AVATAR_SSL_ERROR", "code=${error.primaryError}")
                if (slot.view === web) onStatus("Live2D の証明書を確認してください。")
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                logger.warn(AVATAR, "AVATAR_LOAD_ERROR", "code=${error.errorCode}, resource=${resource(request)}")
                if (request.isForMainFrame && slot.view === web) onStatus("Live2D を読み込めません。")
            }

            override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                logger.warn(AVATAR, "AVATAR_HTTP_ERROR", "status=${response.statusCode}, resource=${resource(request)}")
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                if (slot.view === web) {
                    logger.error(AVATAR, "AVATAR_RENDERER_GONE", "didCrash=${detail.didCrash()}")
                    close()
                    onStatus("Live2D を再読み込みしてください。")
                }
                return true
            }
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onPermissionRequest(request: PermissionRequest) = request.deny()
        }
        logger.info(AVATAR, "AVATAR_WEBVIEW_CREATED", "stage=live2d")
        web.loadUrl(policy.stageUrl)
        handler.post { watchStage(web, SystemClock.elapsedRealtime(), onStatus) }
        return web
    }

    private fun watchStage(web: WebView, started: Long, onStatus: (String?) -> Unit) {
        if (slot.view !== web) return
        web.evaluateJavascript("window.AuraStage?.status()", evaluate@{ result ->
            if (slot.view !== web) return@evaluate
            val status = readJsString(result).orEmpty()
            val elapsed = SystemClock.elapsedRealtime() - started
            when {
                READY.matches(status) -> {
                    if (!ready) {
                        ready = true
                        logger.info(AVATAR, "AVATAR_MODEL_READY", status.substringAfter(", "))
                        onStatus(null)
                        framing.ready { preset, script ->
                            web.evaluateJavascript(script) { applied ->
                                if (slot.view === web) {
                                    AvatarFramingMeasurement.parse(applied)?.let {
                                        logger.info(AVATAR, "AVATAR_FRAMING_APPLIED", it.diagnosticDetails(preset))
                                    }
                                }
                            }
                        }
                        sendFrame()
                    }
                }
                ERROR.matches(status) || (!ready && elapsed > 45_000L) -> {
                    val reason = if (ERROR.matches(status)) status.removePrefix("error ") else "timeout"
                    ready = false
                    framing.detach()
                    logger.warn(AVATAR, "AVATAR_STAGE_ERROR", "reason=$reason")
                    onStatus("Live2D を読み込めません。")
                    return@evaluate
                }
            }
            handler.postDelayed({ watchStage(web, started, onStatus) }, if (ready) 2_000L else 120L)
        })
    }

    private fun readJsString(result: String?): String? {
        if (result.isNullOrEmpty() || result.length > 160 || !result.startsWith('"')) return null
        return runCatching {
            JsonParser.parseString(result).asJsonPrimitive.takeIf { it.isString }?.asString
        }.getOrNull()
    }

    private fun resource(request: WebResourceRequest): String = when {
        request.isForMainFrame -> "stage"
        request.url.path.orEmpty().startsWith("/api/avatar/") -> "registry"
        request.url.path.orEmpty().startsWith("/avatar_models/") -> "model"
        else -> "renderer"
    }

    private companion object {
        val READY = Regex("ready model=[A-Za-z0-9_-]{1,64}, motions=[0-9]{1,5}, emotions=[0-9]{1,3}")
        val EMOTION = Regex("[a-z_]{1,45}")
        val ERROR = Regex("error (registry|no-model|engine|webgl|context-lost|load)")
    }
}
