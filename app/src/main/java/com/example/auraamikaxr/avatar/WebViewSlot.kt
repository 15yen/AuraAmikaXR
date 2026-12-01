package com.example.auraamikaxr.avatar

import android.content.Context
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.FrameLayout
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView

/** One WebView per Activity-owned logical stage, even while XR changes its Compose host. */
internal class WebViewSlot(private val onClosed: () -> Unit) {
    internal class Host(context: Context, val number: Long) : FrameLayout(context)

    private val resource = StageResource<Context, WebView>()
    private var sequence = 0L
    private var latestHost = 0L
    private var host: Host? = null
    val view: WebView? get() = resource.current

    fun open(factory: (Context) -> WebView) {
        resource.open(factory)
        mount()
    }

    fun newHost(context: Context): Host = Host(context, ++sequence)

    fun attach(next: Host) {
        if (next.number < latestHost) return
        latestHost = next.number
        host = next
        mount()
    }

    fun detach(old: Host) {
        if (host !== old) return
        if (view?.parent === old) old.removeAllViews()
        host = null
    }

    fun close() {
        val old = resource.close() ?: return
        (old.parent as? ViewGroup)?.removeView(old)
        old.onPause()
        old.stopLoading()
        old.destroy()
        onClosed()
    }

    private fun mount() {
        val container = host ?: return
        val web = resource.mount(container.context) ?: return
        if (web.parent !== container) {
            (web.parent as? ViewGroup)?.removeView(web)
            container.addView(web, FrameLayout.LayoutParams(-1, -1))
        }
    }
}

@Composable
internal fun WebViewHost(slot: WebViewSlot, modifier: Modifier = Modifier) {
    AndroidView(
        factory = slot::newHost,
        modifier = modifier,
        onReset = null,
        onRelease = slot::detach,
        update = slot::attach,
    )
}
