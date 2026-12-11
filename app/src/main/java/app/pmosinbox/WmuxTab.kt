package app.pmosinbox

import android.annotation.SuppressLint
import android.net.Uri
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

/**
 * The laptop's wmux Remote Console, as in Chrome ("It replicated exactly the app which was handy"), with the
 * phone keyboard: a native compose bar at the bottom fills wmux's own composer and presses its send button, so the
 * text reaches the focused pane through wmux's own cleaning. JavaScript and page storage are on for this view only,
 * and it loads only https://<the paired laptop> on port 443; any other link leaves through the link router. Pinch
 * zoom, a text-size control, and landscape.
 *
 * Pairing: wmux pairs each browser on its own. Either the laptop hands the pairing link over (wmux_app_pair.py on
 * the laptop, through adb, see WmuxPairActivity) and the app submits wmux's pair form itself, or scan wmux's pairing
 * QR code (wmux Settings, Remote, Pair a device) with the QR button. The name is "Pixel" on the phone and
 * "Samsung Tab" on the tablet (the laptop allows exactly those two).
 */
class WmuxTab(private val host: MainActivity) : Tab {

    private val pal = Palette(host)
    private val root = LinearLayout(host).apply { orientation = LinearLayout.VERTICAL }
    private val webFrame = FrameLayout(host)
    private val box = EditText(host)
    private var web: WebView? = null
    override val view: View get() = root

    init {
        val tools = Ui.hbox(host).apply { setPadding(Ui.dp(host, 4), 0, Ui.dp(host, 4), 0) }
        tools.addView(Ui.iconButton(host, R.drawable.ic_zoom_out, "Smaller text") { zoom(-10) })
        tools.addView(Ui.iconButton(host, R.drawable.ic_zoom_in, "Larger text") { zoom(10) })
        tools.addView(View(host), LinearLayout.LayoutParams(0, 1, 1f))
        tools.addView(Ui.iconButton(host, R.drawable.ic_refresh, "Reload wmux") { web?.reload() ?: load(null) })
        tools.addView(Ui.iconButton(host, R.drawable.ic_qr, "Pair wmux by scanning its QR code") { host.scanWmuxPairing() })
        root.addView(tools)
        root.addView(webFrame, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        val bar = Ui.hbox(host).apply {
            gravity = Gravity.BOTTOM
            setPadding(Ui.dp(host, 12), Ui.dp(host, 8), Ui.dp(host, 8), Ui.dp(host, 10))
        }
        box.apply {
            hint = "Type to the focused pane"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT
            imeOptions = EditorInfo.IME_FLAG_NO_ENTER_ACTION
            maxLines = 5
            textSize = 16f
            minHeight = Ui.touch(host)
            setTextColor(pal.ink)
            setHintTextColor(pal.muted)
            background = pal.rounded(pal.cardHigh, Ui.dpf(host, 24f))
            setPadding(Ui.dp(host, 18), Ui.dp(host, 12), Ui.dp(host, 18), Ui.dp(host, 12))
        }
        bar.addView(box, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        bar.addView(host.dictation.micButton(box))   // 1.5.5 (rt-001308af7ada)
        bar.addView(Ui.iconButton(host, R.drawable.ic_send, "Send to the focused pane") { send() }.apply { iconTint = Ui.tint(pal.accent) })
        root.addView(bar)
    }

    override fun shown() {
        if (web == null) load(null)
        web?.onResume()
    }

    override fun hidden() {
        web?.onPause()
    }

    fun destroy() {
        web?.let { w ->   // detached first, with no pending auto-pair left to run on it (code review)
            w.removeCallbacks(null)
            w.handler?.removeCallbacksAndMessages(null)
            (w.parent as? android.view.ViewGroup)?.removeView(w)
            w.stopLoading()
        }
        web?.destroy()
        web = null
    }

    fun back(): Boolean {
        val w = web ?: return false
        if (w.canGoBack()) { w.goBack(); return true }
        return false
    }

    private fun inWmux(uri: Uri): Boolean {
        val h = host.prefs.host ?: return false
        val port = if (uri.port == -1) 443 else uri.port
        return uri.scheme == "https" && uri.host.equals(h, ignoreCase = true) && port == 443
    }

    /**
     * A scanned wmux pairing link, rebuilt from its parsed parts on the paired laptop's own host, so the URL parser
     * that checked it and the one that loads it cannot disagree about the host. Null for anything else.
     */
    private fun rebuiltPairUrl(raw: String): String? {
        if (raw.contains('\\') || raw.contains('@') || raw.any { it.isWhitespace() || it.isISOControl() }) return null
        val uri = Uri.parse(raw)
        if (!inWmux(uri) || uri.userInfo != null) return null
        val h = host.prefs.host ?: return null
        return Uri.Builder().scheme("https").encodedAuthority(h)
            .encodedPath(uri.encodedPath ?: "/").encodedQuery(uri.encodedQuery).encodedFragment(uri.encodedFragment)
            .build().toString()
    }

    /** The device name the pair form is filled with, while a laptop-handed pairing link is loading. */
    private var autoPairName: String? = null
    private var autoPairTries = 0

    /**
     * A pairing link the laptop handed over (WmuxPairActivity, adb only): open it and submit wmux's own pair form
     * under this device's name, so nobody types or scans. The checks are the same as for a scanned link.
     */
    fun pairHandedOver(raw: String, name: String): Boolean {
        if (!WmuxPair.validLink(raw, host.prefs.host)) return false
        autoPairName = name
        autoPairTries = 0
        autoPairStarted = false
        load(raw)
        // A link on the page already open changes only the hash: wmux picks it up without a page load.
        web?.let { w -> w.postDelayed({ startAutoPair(w) }, 1_000) }
        return true
    }

    private var autoPairStarted = false

    /** One retry chain per handed-over link, whichever of page load or the timer comes first. */
    private fun startAutoPair(view: WebView) {
        if (autoPairName == null || autoPairStarted) return
        autoPairStarted = true
        tryAutoPair(view)
    }

    private fun tryAutoPair(view: WebView) {
        val name = autoPairName ?: return
        view.evaluateJavascript(Js.pairSubmit(name)) { result ->
            when (result?.trim('"')) {
                "submitted" -> {
                    autoPairName = null
                    Toast.makeText(host, "Pairing wmux as $name", Toast.LENGTH_SHORT).show()
                }
                else -> if (++autoPairTries < 20) view.postDelayed({ tryAutoPair(view) }, 500) else {
                    autoPairName = null
                    Toast.makeText(host, "The wmux pair page did not open. Pick Pair a device in wmux again.", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    /** Load the console, or a scanned wmux pairing link on the same laptop. */
    @SuppressLint("SetJavaScriptEnabled")
    fun load(pairUrl: String?) {
        val base = host.prefs.wmuxBase
        if (base == null) {
            webFrame.removeAllViews()
            webFrame.addView(TextView(host).apply { text = "Pair the app with the laptop first."; setPadding(host.dp(16), host.dp(16), 0, 0) })
            return
        }
        val target = if (pairUrl == null) "$base/" else rebuiltPairUrl(pairUrl)
        if (target == null) {
            Toast.makeText(host, "That QR code is not this laptop's wmux.", Toast.LENGTH_LONG).show()
            return
        }
        var w = web
        if (w == null) {
            w = WebView(host)
            CookieManager.getInstance().setAcceptThirdPartyCookies(w, false)
            w.settings.apply {
                javaScriptEnabled = true          // wmux's console is a script page; only its origin loads here
                domStorageEnabled = true          // wmux keeps its device key in this origin's storage
                allowFileAccess = false
                allowContentAccess = false
                setGeolocationEnabled(false)
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                setSupportMultipleWindows(false)
                javaScriptCanOpenWindowsAutomatically = false
                safeBrowsingEnabled = true
                builtInZoomControls = true
                displayZoomControls = false
                setSupportZoom(true)
                textZoom = host.prefs.wmuxTextPercent
                mediaPlaybackRequiresUserGesture = true
            }
            w.webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    if (inWmux(request.url)) return false
                    host.openLink(request.url.toString())
                    return true
                }

                /** Every request the page makes (scripts, images, fetches, form posts) stays on the wmux origin. */
                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                    val u = request.url
                    if (inWmux(u) || u.scheme == "data" || u.scheme == "blob") return null
                    return WebResourceResponse("text/plain", "utf-8", 403, "Forbidden", emptyMap(), null)
                }

                override fun onPageFinished(view: WebView, url: String?) {
                    if (url != null && inWmux(Uri.parse(url))) startAutoPair(view)
                }

                /** A navigation that skipped shouldOverrideUrlLoading (a form post) is stopped before it renders. */
                override fun onPageStarted(view: WebView, url: String?, favicon: android.graphics.Bitmap?) {
                    if (url != null && url != "about:blank" && !inWmux(Uri.parse(url))) {
                        view.stopLoading()
                        view.loadUrl("about:blank")
                    }
                }
            }
            webFrame.removeAllViews()
            webFrame.addView(w, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            web = w
        }
        w.loadUrl(target)
    }

    private fun zoom(delta: Int) {
        val pct = (host.prefs.wmuxTextPercent + delta).coerceIn(50, 250)
        host.prefs.wmuxTextPercent = pct
        web?.settings?.textZoom = pct
        Toast.makeText(host, "Text $pct%", Toast.LENGTH_SHORT).show()
    }

    private fun send() {
        host.dictation.stopIf(box)
        val text = box.text.toString().trim()
        val w = web ?: return
        if (text.isEmpty()) return
        val at = w.url
        if (at == null || !inWmux(Uri.parse(at))) {   // never type into a page that is not the laptop's wmux
            Toast.makeText(host, "The wmux console is not open. Tap Reload.", Toast.LENGTH_LONG).show()
            return
        }
        w.evaluateJavascript(Js.composeAndSend(text)) { result ->
            when (result?.trim('"')) {
                "sent" -> box.setText("")
                "no-composer" -> Toast.makeText(host, "Open a pane in wmux first, then send.", Toast.LENGTH_LONG).show()
                "no-send" -> Toast.makeText(host, "The text is in the wmux box; tap its send button.", Toast.LENGTH_LONG).show()
                else -> Toast.makeText(host, "wmux did not take the text. Is the console open?", Toast.LENGTH_LONG).show()
            }
        }
    }
}
