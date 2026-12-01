package com.example.auraamikaxr.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.net.http.SslError
import android.webkit.ConsoleMessage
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
import com.example.auraamikaxr.diagnostics.DiagnosticCategory.WEBVIEW
import com.example.auraamikaxr.diagnostics.DiagnosticLogger
import com.example.auraamikaxr.network.ServerEndpoint
import java.io.ByteArrayInputStream
import java.util.concurrent.atomic.AtomicBoolean

@SuppressLint("SetJavaScriptEnabled")
internal fun createUseWebViewProbe(
    context: Context,
    endpoint: ServerEndpoint,
    transparent: Boolean,
    logger: DiagnosticLogger,
    onResult: (String) -> Unit,
    onRendererGone: () -> Unit,
): WebView = WebView(context).apply {
    settings.javaScriptEnabled = true
    settings.domStorageEnabled = true
    settings.mediaPlaybackRequiresUserGesture = true
    settings.allowFileAccess = false
    settings.allowContentAccess = false
    settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
    webViewClient = ProbeClient(endpoint, logger, onResult, onRendererGone)
    webChromeClient = ProbeChromeClient(logger)
    setProbeTransparency(transparent)
    logger.info(WEBVIEW, "LOAD_REQUESTED", "/use")
    loadUrl(endpoint.useUrl)
}

internal fun WebView.setProbeTransparency(enabled: Boolean) =
    (webViewClient as ProbeClient).setTransparent(this, enabled)

private class ProbeClient(
    private val endpoint: ServerEndpoint,
    private val logger: DiagnosticLogger,
    private val onResult: (String) -> Unit,
    private val onRendererGone: () -> Unit,
) : WebViewClient() {
    private var pageFailed = false
    private var transparent = false
    private val reportedExternalHost = AtomicBoolean()

    fun setTransparent(view: WebView, enabled: Boolean) {
        transparent = enabled
        view.setBackgroundColor(if (enabled) Color.TRANSPARENT else 0xFF120C16.toInt())
        applyTransparency(view)
    }

    private fun applyTransparency(view: WebView) {
        if (endpoint.isSameOrigin(view.url.orEmpty())) {
            view.evaluateJavascript("document.documentElement?.classList.toggle('aura-xr-transparent', $transparent)", null)
        }
    }

    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
        val allowed = !request.isForMainFrame ||
            (endpoint.isSameOrigin(request.url.toString()) && request.url.path == "/use")
        if (!allowed) logger.warn(WEBVIEW, "NAVIGATION_BLOCKED", "検証画面は接続先の /use に限定しています。")
        return !allowed
    }

    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
        if (request.url.scheme in setOf("http", "https") && !endpoint.isSameOrigin(request.url.toString())) {
            if (reportedExternalHost.compareAndSet(false, true)) {
                logger.info(WEBVIEW, "EXTERNAL_RESOURCE_BLOCKED", "external_host")
            }
            return WebResourceResponse("text/plain", "UTF-8", 403, "Forbidden", emptyMap(), ByteArrayInputStream(byteArrayOf()))
        }
        return null
    }

    override fun onPageFinished(view: WebView, url: String) {
        if (pageFailed || !endpoint.isSameOrigin(url)) return
        logger.info(WEBVIEW, "PAGE_FINISHED", "/use · hardwareAccelerated=${view.isHardwareAccelerated}")
        onResult("/use を表示しました。Live2D の描画と音声テストを確認してください。")
        // All JavaScript is static and there is no native JavaScript bridge.
        view.evaluateJavascript(INSTALL_PROBE, null)
        applyTransparency(view)
    }

    override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
        val origin = if (endpoint.isSameOrigin(request.url.toString())) "server" else "external"
        val detail = "WebView エラー ${error.errorCode} · mainFrame=${request.isForMainFrame} · origin=$origin"
        logger.warn(WEBVIEW, "LOAD_ERROR", detail)
        if (request.isForMainFrame) {
            pageFailed = true
            onResult(detail)
        }
    }

    override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
        val detail = "HTTP ${response.statusCode} · mainFrame=${request.isForMainFrame}"
        logger.warn(WEBVIEW, "HTTP_ERROR", detail)
        if (request.isForMainFrame) {
            pageFailed = true
            onResult(detail)
        }
    }

    override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
        handler.cancel()
        val detail = "SSL エラー ${error.primaryError}。証明書と接続先を確認してください。"
        logger.warn(WEBVIEW, "SSL_ERROR", detail)
        if (error.url == view.url || error.url == endpoint.useUrl) {
            pageFailed = true
            onResult(detail)
        }
    }

    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
        logger.error(WEBVIEW, "RENDERER_GONE", "didCrash=${detail.didCrash()}")
        onRendererGone()
        return true
    }
}

private class ProbeChromeClient(private val logger: DiagnosticLogger) : WebChromeClient() {
    override fun onPermissionRequest(request: PermissionRequest) {
        request.deny()
        logger.info(WEBVIEW, "WEB_PERMISSION_DENIED", "Step 1 の WebView には録音・撮影を許可しません。")
    }

    override fun onConsoleMessage(message: ConsoleMessage): Boolean {
        val text = message.message()
        val diagnostic = text.takeIf { PROBE_MESSAGES.matches(it) || MOTION_MESSAGE.matches(it) } ?: "本文省略"
        val detail = "${message.messageLevel()} · line=${message.lineNumber()} · $diagnostic"
        when (message.messageLevel()) {
            ConsoleMessage.MessageLevel.ERROR, ConsoleMessage.MessageLevel.WARNING ->
                logger.warn(WEBVIEW, "CONSOLE", detail)
            else -> logger.debug(WEBVIEW, "CONSOLE", detail)
        }
        return true
    }
}

private val PROBE_MESSAGES = Regex(
    """\[AuraAmikaXR\] (WebGL: (WebGL [12]|unavailable)|WebGL context error|Web Audio (running|unavailable))""",
)
private val MOTION_MESSAGE = Regex("""\[Live2D\] injected [0-9]{1,5} external motion\(s\)""")

private val INSTALL_PROBE = """
    (() => {
      if (document.getElementById('aura-xr-audio-probe')) return;
      const canvas = document.createElement('canvas');
      try {
        const gl2 = canvas.getContext('webgl2');
        const gl = gl2 || canvas.getContext('webgl');
        console.info('[AuraAmikaXR] WebGL: ' + (gl2 ? 'WebGL 2' : gl ? 'WebGL 1' : 'unavailable'));
        gl?.getExtension('WEBGL_lose_context')?.loseContext();
      } catch (_) { console.warn('[AuraAmikaXR] WebGL context error'); }

      const style = document.createElement('style');
      style.textContent = `
        html.aura-xr-transparent, html.aura-xr-transparent body,
        html.aura-xr-transparent #stageArea { background: transparent !important; }
        html.aura-xr-transparent #stageArea .stage-bg { visibility: hidden !important; }
      `;
      document.head.append(style);
      const button = document.createElement('button');
      button.id = 'aura-xr-audio-probe';
      button.type = 'button';
      button.textContent = '音声解禁を確認';
      button.style.cssText = 'position:fixed;right:12px;bottom:12px;z-index:10000;padding:8px';
      button.addEventListener('click', async () => {
        let running = false;
        try { running = !!(await window.OpenAmikaAvatar?.ensureAudio()); } catch (_) {}
        button.textContent = running ? '音声解禁 OK' : '音声解禁失敗';
        if (running) console.info('[AuraAmikaXR] Web Audio running');
        else console.warn('[AuraAmikaXR] Web Audio unavailable');
      });
      document.body.append(button);
    })()
""".trimIndent()
