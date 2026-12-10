package app.pmosinbox

import android.net.Uri
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout

/**
 * The inbox, unchanged from 1.0: the laptop's page (cards, labelled options, a confirm screen before every send,
 * free-text reply) in a WebView with no script that may only load the paired inbox origin. The one change: note,
 * compare and artifact links on a card open in the app's viewer or the phone browser (LinkRouter).
 */
class InboxTab(private val host: MainActivity) : Tab {

    private val frame = FrameLayout(host)
    private var web: WebView? = null
    override val view: View get() = frame

    override fun shown() {
        if (web == null) host.prefs.base?.let { load("$it/") }
    }

    override fun hidden() {}

    fun reload() {
        val w = web
        if (w != null) w.reload() else host.prefs.base?.let { load("$it/") }
    }

    fun back(): Boolean {
        val w = web ?: return false
        if (w.canGoBack()) { w.goBack(); return true }
        return false
    }

    fun destroy() {
        web?.destroy()
        web = null
        frame.removeAllViews()
    }

    private fun inInbox(uri: Uri): Boolean = LinkRouter.sameOrigin(uri.toString(), host.prefs.host, host.prefs.port)

    fun load(url: String) {
        frame.removeAllViews()
        web?.destroy()
        val cookies = CookieManager.getInstance()
        cookies.setAcceptCookie(true)
        val w = WebView(host)
        cookies.setAcceptThirdPartyCookies(w, false)
        w.settings.apply {
            javaScriptEnabled = false            // the inbox page has no script, and none may run here
            domStorageEnabled = false
            allowFileAccess = false
            allowContentAccess = false
            setGeolocationEnabled(false)
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            cacheMode = WebSettings.LOAD_NO_CACHE
            setSupportMultipleWindows(false)
            safeBrowsingEnabled = true
            textZoom = host.prefs.textPercent
        }
        w.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val uri = request.url
                if (inInbox(uri) && uri.path != "/view" && uri.path != "/file") return false
                host.openLink(uri.toString())
                return true
            }

            override fun onPageFinished(view: WebView, url: String) {
                val uri = Uri.parse(url)
                if (inInbox(uri) && (uri.path == "/" || uri.path.isNullOrEmpty()) && cookies.getCookie("${host.prefs.base}/") != null) {
                    host.pairedNow()
                }
                host.refreshStatus()
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: android.webkit.WebResourceError) {
                if (request.isForMainFrame) host.setStatus("Cannot reach the laptop. Is Tailscale on? (${error.description})")
            }
        }
        frame.addView(w, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        web = w
        w.loadUrl(url)
    }

    override fun textSizeChanged() {
        web?.settings?.textZoom = host.prefs.textPercent
    }
}
