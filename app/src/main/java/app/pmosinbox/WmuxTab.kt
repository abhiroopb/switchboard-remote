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
import org.json.JSONObject
import java.io.ByteArrayInputStream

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
 *
 * 1.5.7 (rt-32c7f3a31907; Abhi, Dec 11 2026 on the Pixel: "Theres a lot at the top and bottom here which minimizes
 * what I can view on the page itself. Cut out the extra stuff or combine into a single row. I also can't scroll up. It
 * stops after a little bit and the pgup button doesn't work"): the app header and the zoom, reload and QR row are
 * gone from this tab. wmux's own pane bar is the one top row, with the app's menu button over its right end (the
 * laptop's state, text size, reload, pairing and the app menu). One composer at the bottom: keys and image on the left
 * inside the pill, the mic on the right, a round send beside it; wmux's own text box hides. An image goes up to the
 * laptop and its path is typed after the text, so the agent in the pane can open it. The terminal keeps
 * Js.SCROLLBACK lines and wmux's Page up and Page down scroll the phone's view (Js.wmuxSetup).
 *
 * 1.5.9 (rt-7a003e78689b): Page Up and Page Down for a full-screen pane (Claude Code) are typed by the laptop. The page
 * asks at Js.SCROLL_PATH, this tab answers it (scrollKey) with the laptop's POST /api/wmux/scroll.
 *
 * 1.9.5 (rt-e87e75e00c7f; Abhi, Tue Dec 22 2026 ~12:05 PM MYT: "In the Wmux worker within switchboard I cant take action
 * like clicking enter"): every key and every message is typed by the laptop. The page asks at Js.KEY_PATH (keyPress)
 * and the compose bar sends through PaneSend. The bar names the pane it types into. The pane's text wraps to the
 * screen (assets/wmux-pane.js). Nothing typed here is kept or logged.
 */
class WmuxTab(private val host: MainActivity) : Tab {

    private val pal = Palette(host)
    private val root = LinearLayout(host).apply { orientation = LinearLayout.VERTICAL }
    private val webFrame = FrameLayout(host)
    private val box = EditText(host)
    private val attach = Attachments(host) { showStrip() }
    private val stripHolder = FrameLayout(host)
    private var web: WebView? = null
    private var sending = false
    /** A message is on its way to the laptop: no key goes beside it, so their questions never stack. */
    @Volatile private var delivering = false
    private val later = android.os.Handler(android.os.Looper.getMainLooper())   // runs also while the tab is not showing
    private val slash = SlashList(host, box)
    private val sender = PaneSend(host)
    private val sendButton = Ui.iconButton(host, R.drawable.ic_send, "Send to the focused pane") { send() }
    private var keptId: Pair<String, String>? = null
    /** The open pane asks for a password: the box hides what is typed and the keyboard learns nothing from it. */
    private var secret = false
    /** One question about a key at a time: a second dialog could take a tap meant for the first. */
    private val asking = java.util.concurrent.atomic.AtomicBoolean(false)
    private var parked = ""   // what was in the box when a password prompt came up, given back after it
    private val paneScript by lazy { host.assets.open("wmux-pane.js").use { it.readBytes().toString(Charsets.UTF_8) } }
    override val view: View get() = root
    override val fullBleed: Boolean get() = true

    /** Over the page while the laptop's wmux doesn't answer, instead of the browser's own white error page. */
    private val away = FrameLayout(host).apply {
        setBackgroundColor(pal.bg)
        isClickable = true   // touches stay off the page under it
        visibility = View.GONE
        val words = TodayLook.trouble(host, 1f, "wmux isn't answering", "The laptop may be off, asleep or away from Tailscale.") {
            trying(true)
            failed = false
            if (web != null) web?.reload() else load(null)
        }
        // It scrolls, so the button is in reach with the phone on its side.
        addView(android.widget.ScrollView(host).apply { isFillViewport = true; addView(words) })
        again = words.getChildAt(words.childCount - 1) as TextView
    }
    private lateinit var again: TextView
    /** One try at a time, and the button says it is on its way. */
    private fun trying(on: Boolean) {
        again.isEnabled = !on
        again.alpha = if (on) 0.6f else 1f
        again.text = if (on) "Trying again…" else "Try again"
    }
    private fun noAnswer() { failed = true; cover(true); trying(false) }
    /** The page under it is out of reach for a screen reader too. */
    private fun cover(on: Boolean) {
        away.visibility = if (on) View.VISIBLE else View.GONE
        webFrame.importantForAccessibility = if (on) View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS else View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
    }
    /** The last load of the page itself failed. Only a new load clears it: the browser's own error page counts as a page
     *  that finished and showed. */
    private var failed = false

    init {
        val page = FrameLayout(host)
        page.addView(webFrame, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        page.addView(away, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        // The app's menu, over the right end of wmux's pane bar (the page leaves it room, Js.wmuxSetup).
        val more = Ui.iconButton(host, R.drawable.ic_more, "Menu") { menu(it) }.apply {
            backgroundTintList = Ui.tint(pal.cardHigh)
            iconTint = Ui.tint(pal.ink)
            cornerRadius = Ui.dp(host, 24)
            Ui.fullIcon(host, this)
            alpha = 0.92f
        }
        page.addView(more, FrameLayout.LayoutParams(Ui.dp(host, 48), Ui.dp(host, 48), Gravity.TOP or Gravity.END))
        root.addView(page, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        box.apply {
            hint = "Open a pane to type"
            inputType = WORDS
            imeOptions = EditorInfo.IME_FLAG_NO_ENTER_ACTION
            maxLines = 5
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO   // no password manager offers to keep what goes in here
            textSize = 16f
            minHeight = Ui.touch(host)
            setTextColor(pal.ink)
            setHintTextColor(pal.muted)
        }
        val keys = Ui.iconButton(host, R.drawable.ic_keyboard, "Show or hide wmux's keys") { toggleKeys() }
            .apply { iconTint = Ui.tint(pal.muted) }
        val image = attach.button().apply { iconTint = Ui.tint(pal.muted) }
        stripHolder.setPadding(Ui.dp(host, 16), 0, Ui.dp(host, 16), 0)
        root.addView(slash.view)
        root.addView(stripHolder)
        root.addView(Ui.pillRow(host, box, listOf(keys, image), listOf(host.dictation.micButton(box)),
            sendButton))
        box.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) = lightSend()
        })
        host.register(box)   // messages from the app sit above it, never over it
        showStrip()
    }

    private fun lightSend() = TodayLook.send(sendButton, box.text.isNotEmpty() || !attach.isEmpty)

    private fun showStrip() {
        stripHolder.removeAllViews()
        stripHolder.addView(attach.strip())
        lightSend()
    }

    /** 1.9.0 (MenuPlan): text size, then the app's Files, Refresh (reloads wmux) and Settings. Page up and Page down
     *  left the menu: a swipe on the pane pages (1.5.8), and so do the PgUp and PgDn keys under the keyboard button. */
    private fun menu(anchor: View) {
        host.menu(anchor, listOf(
            "Smaller text" to { zoom(-10) },
            "Larger text" to { zoom(10) },
        ), withStatus = true)
    }

    /** wmux's own settings (theme, language), opened from Switchboard's Settings now that its gear is hidden (1.9.0).
     *  From an open pane it goes back to wmux's list first, where the gear lives. */
    fun openWmuxLook() {
        val w = web
        val again = "wmux is not showing yet. Pick wmux settings again in a moment."
        if (w == null) { load(null); Toast.makeText(host, again, Toast.LENGTH_LONG).show(); return }
        if (!onWmux(w)) { Toast.makeText(host, again, Toast.LENGTH_LONG).show(); return }   // never press buttons on another page
        w.evaluateJavascript(Js.wmuxOpenSettings()) { r ->
            if (r?.trim('"') == "none") Toast.makeText(host, again, Toast.LENGTH_LONG).show()
        }
    }

    private fun toggleKeys() {
        val w = web ?: return
        w.evaluateJavascript(Js.wmuxToggleKeys()) { r ->
            if (r?.trim('"') == "none") Toast.makeText(host, "Open a pane first: the keys belong to a pane.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun scroll(dir: Int) {
        val w = web ?: return
        w.evaluateJavascript(Js.wmuxScroll(dir)) { r ->
            // "key": the page's pill says whether it went (1.5.9).
            if (r?.trim('"') == "none") Toast.makeText(host, "Open a pane first.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun setup(view: WebView) {
        val url = view.url ?: return
        if (inWmux(Uri.parse(url))) view.evaluateJavascript(Js.wmuxSetup()) { view.evaluateJavascript(paneScript, null) }
    }

    override fun shown() {
        if (web == null) load(null)
        web?.onResume()
        web?.let { setup(it) }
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
        sending = false
    }

    fun back(): Boolean {
        val w = web ?: return false
        if (w.canGoBack()) { failed = false; w.goBack(); return true }
        return false
    }

    private fun inWmux(uri: Uri): Boolean {
        val h = host.prefs.host ?: return false
        if (sandboxHost(h)) return uri.scheme == "http" && uri.host == h && uri.port == SANDBOX_WMUX_PORT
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
                    if (inWmux(u) && u.path == Js.SCROLL_PATH) return scrollKey(request)
                    if (inWmux(u) && u.path == Js.KEY_PATH) return json(keyPress(request))
                    if (inWmux(u) && u.path == Js.PANE_PATH) return json(paneShown(request))
                    if (inWmux(u) && u.path == Js.FONT_PATH) return WebResourceResponse("font/woff2", null, 200, "OK",
                        mapOf("Cache-Control" to "max-age=86400"), host.assets.open("wmux-symbols.woff2"))
                    if (inWmux(u)) return WmuxAssets.patched(host, request)
                    if (u.scheme == "data" || u.scheme == "blob") return null
                    return WebResourceResponse("text/plain", "utf-8", 403, "Forbidden", emptyMap(), null)
                }

                override fun onReceivedError(view: WebView, request: WebResourceRequest, error: android.webkit.WebResourceError) {
                    if (view === web && request.isForMainFrame) noAnswer()
                }

                /** The laptop is up and wmux behind it is not. */
                override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                    if (view === web && request.isForMainFrame && response.statusCode >= 500) noAnswer()
                }

                /** Its page is really on screen. A load that was only stopped never gets here. */
                override fun onPageCommitVisible(view: WebView, url: String?) {
                    if (view === web && !failed) cover(false)
                }

                override fun onPageFinished(view: WebView, url: String?) {
                    if (view === web) trying(false)
                    if (url != null && inWmux(Uri.parse(url))) {
                        startAutoPair(view)
                        setup(view)
                    }
                }

                /** The page's renderer died (the phone ran short of memory): a fresh page instead of the app closing. */
                override fun onRenderProcessGone(view: WebView, detail: android.webkit.RenderProcessGoneDetail): Boolean {
                    if (view !== web) { view.destroy(); return true }
                    destroy()
                    if (webFrame.isShown) {
                        load(null)
                        Toast.makeText(host, "The wmux page restarted.", Toast.LENGTH_SHORT).show()
                    }
                    return true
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
        failed = false
        w.loadUrl(target)
    }

    /**
     * The page's Page Up or Page Down (Js.wmuxSetup, 1.5.9, rt-7a003e78689b), answered here and never sent on to wmux:
     * the laptop types it into the pane (POST /api/wmux/scroll), only when that pane is on the full-screen screen.
     * Runs on the WebView's request thread. "unavailable" (an older laptop server, or an ask that never reached the
     * laptop) tells the page to fall back to wmux's own connection; "unknown" (no answer after the ask went) does not.
     */
    private fun scrollKey(request: WebResourceRequest): WebResourceResponse {
        val ask = WmuxLogic.scrollAsk(request.method, request.url.getQueryParameter("s"), request.url.getQueryParameter("dir"))
        val out = if (ask == null) {
            JSONObject().put("state", "refused").put("text", "not a page key")
        } else try {
            val (code, json) = host.api.postJson("/api/wmux/scroll", JSONObject().put("surface", ask.first).put("dir", ask.second), 15)
            if (json.has("state")) json
            else JSONObject().put("state", "unavailable").put("text", "the laptop's server answered HTTP $code")
        } catch (e: Exception) {
            // wmux's own connection is tried only when the ask surely never reached the laptop: a key that may
            // already have been typed is never sent twice.
            if (WmuxLogic.neverArrived(e)) JSONObject().put("state", "unavailable").put("text", "the laptop did not answer")
            else JSONObject().put("state", "unknown").put("text", "no answer from the laptop, so it may have gone")
        }
        return json(out)
    }

    private fun json(out: JSONObject) = WebResourceResponse("application/json", "utf-8", 200, "OK",
        mapOf("Cache-Control" to "no-store", "X-Content-Type-Options" to "nosniff"),
        ByteArrayInputStream(out.toString().toByteArray(Charsets.UTF_8)))

    /**
     * A key from the page's key row (1.9.5), answered here and never sent on to wmux: the laptop types it. When the
     * laptop asks first (a permission prompt, Ctrl C on a working pane), the app draws the question and sends the key
     * again on his yes; the page is only told that it waits. Runs on the WebView's request thread.
     */
    private fun keyPress(request: WebResourceRequest): JSONObject {
        val u = request.url
        val ask = WmuxLogic.keyAsk(request.method, u.getQueryParameter("s"), u.getQueryParameter("key"), u.getQueryParameter("id"))
            ?: return JSONObject().put("state", "refused").put("text", "Not a key of this row")
        if (host.isLocked) return JSONObject().put("state", "refused").put("text", "Unlock Switchboard first")
        if (delivering) return JSONObject().put("state", "refused").put("text", "Your message is still going")
        if (asking.get()) return JSONObject().put("state", "refused").put("text", "Answer the question on screen first")
        return when (val got = postKey(ask, null)) {
            is WmuxLogic.Sent.Ok -> JSONObject().put("state", "sent")
            is WmuxLogic.Sent.Ask -> {
                if (asking.compareAndSet(false, true)) host.runOnUiThread { askKey(ask, got) }
                JSONObject().put("state", "confirm")
            }
            is WmuxLogic.Sent.Back -> JSONObject().put("state", "failed").put("text", got.message)
            is WmuxLogic.Sent.InPane -> JSONObject().put("state", "failed").put("text", got.message)
        }
    }

    private fun postKey(ask: WmuxLogic.KeyAsk, yes: WmuxLogic.Sent.Ask?): WmuxLogic.Sent = try {
        val body = JSONObject().put("surface", ask.surface).put("key", ask.key).put("client_id", ask.clientId)
        if (yes != null) body.put("confirm", yes.reason).put("proof", yes.proof)
        val (code, json) = host.api.postJson("/api/wmux/key", body, 15)
        WmuxLogic.sent(code, json::optString)
    } catch (e: Exception) {
        WmuxLogic.lost(e)
    }

    private fun askKey(ask: WmuxLogic.KeyAsk, q: WmuxLogic.Sent.Ask) {
        PaneSend.ask(host, q) { ok -> if (ok) Thread { confirmed(ask, q) }.start() else asking.set(false) }
    }

    private fun confirmed(ask: WmuxLogic.KeyAsk, q: WmuxLogic.Sent.Ask) {
        val got = postKey(ask.copy(clientId = ChatLogic.newClientId()), q)
        asking.set(false)
        host.runOnUiThread {
            when (got) {
                is WmuxLogic.Sent.Ok -> say(q.yes.removePrefix("Press ") + " pressed", false)
                is WmuxLogic.Sent.Ask -> say(WmuxLogic.MOVED_ON, true)   // another prompt: he presses the key again to see it
                is WmuxLogic.Sent.Back -> say(got.message, true)
                is WmuxLogic.Sent.InPane -> say(got.message, true)
            }
        }
    }

    private fun say(text: String, bad: Boolean) {
        val w = web ?: return
        if (onWmux(w)) w.evaluateJavascript(Js.pill(text, bad), null)
    }

    /** The page says which pane is open and whether it asks for a password (1.9.5): the box names the pane. */
    private fun paneShown(request: WebResourceRequest): JSONObject {
        if (!request.method.equals("POST", ignoreCase = true)) return JSONObject().put("state", "refused")   // a tapped link
        val name = request.url.getQueryParameter("name").orEmpty().take(60)
        val asks = request.url.getQueryParameter("secret") == "1"
        host.runOnUiThread {
            box.hint = when {
                name.isBlank() -> "Open a pane to type"
                asks -> "Password for $name"
                else -> "Message $name"
            }
            if (asks != secret) {
                secret = asks
                val kept = if (asks) "" else parked   // a half-typed message never turns into the password
                parked = if (asks) box.text.toString() else ""
                box.setText("")
                box.imeOptions = EditorInfo.IME_FLAG_NO_ENTER_ACTION or   // before the type, which restarts the keyboard
                    (if (asks) EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING else 0)
                box.inputType = if (asks) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD else WORDS
                box.typeface = android.graphics.Typeface.DEFAULT   // a password box switches to a wider font
                box.maxLines = 5
                box.append(kept)
            }
        }
        return JSONObject().put("state", "ok")
    }

    private fun zoom(delta: Int) {
        val pct = (host.prefs.wmuxTextPercent + delta).coerceIn(50, 250)
        host.prefs.wmuxTextPercent = pct
        web?.settings?.textZoom = pct
        Toast.makeText(host, "Text $pct%", Toast.LENGTH_SHORT).show()
    }

    private fun send() {
        if (host.dictation.holdSend(box)) return
        val hidden = secret
        val typed = box.text.toString()
        val text = if (hidden) typed else typed.trim()
        val w = web ?: return
        if (text.isEmpty() && attach.isEmpty) return
        if (sending) {
            host.snack(box, "Still sending the last message.", long = false)
            return
        }
        if (!onWmux(w)) {   // never type into a page that is not the laptop's wmux
            host.snack(box, "The wmux console is not open. Pick Refresh in the menu.")
            return
        }
        sending = true
        toPane(w, typed, text, hidden, null, 0)
    }

    /** Once the keys he already pressed are in (a Backspace or two, then Send), to the pane that was open at his tap.
     *  Anything that changed while it waited (another pane, more words, a password prompt, another tab) stops it. */
    private fun toPane(w: WebView, typed: String, text: String, hidden: Boolean, first: String?, tries: Int) {
        w.evaluateJavascript(Js.PANE_STATE) { r ->
            val pane = try { JSONObject(WmuxLogic.jsString(r)) } catch (e: org.json.JSONException) { JSONObject() }
            val surface = pane.optString("s")
            when {
                !box.isShown || secret != hidden || box.text.toString() != typed || (first != null && first != surface) ->
                    refuse("Not sent. Tap Send again.")
                asking.get() -> refuse("Answer the question on screen first.")
                pane.optInt("waiting") > 0 && tries < 40 -> later.postDelayed({ toPane(w, typed, text, hidden, surface, tries + 1) }, 250)
                pane.optInt("waiting") > 0 -> refuse("The laptop is still typing the last keys.")
                surface.isEmpty() -> refuse("Open a pane first, then send.")
                !pane.optBoolean("operator") ->
                    refuse("This device can only watch the pane. Check Settings, Remote in wmux on the laptop.")
                else -> deliver(surface, pane.optString("name"), text, hidden)
            }
        }
    }

    private fun refuse(message: String) {
        sending = false
        delivering = false
        host.snack(box, message)
    }

    private fun deliver(surface: String, name: String, text: String, hidden: Boolean) {
        val images = attach.take()
        box.setText("")   // cleared now, like the CoS composer; it comes back on failure while the box is still empty
        val go = { ids: List<String> ->
            delivering = true   // from here, not from the upload before it: Esc still stops the pane meanwhile
            val what = WmuxLogic.sendKey(surface, text, ids)
            val clientId = ChatLogic.clientIdFor(what, keptId)
            keptId = null
            sender.go(surface, text, ids, clientId, hidden) { got ->
                when (got) {
                    is WmuxLogic.Sent.Ok -> { sending = false; delivering = false; say("Sent" + if (name.isBlank()) "" else " → $name", false) }
                    is WmuxLogic.Sent.Back -> {
                        if (!hidden) keptId = what to clientId   // the same words again are the same request to the laptop
                        giveBack(text, images, got.message, hidden)
                    }
                    is WmuxLogic.Sent.InPane -> refuse(got.message)   // the words are in the pane: never a second copy
                    is WmuxLogic.Sent.Ask -> giveBack(text, images, "Not sent.", hidden)   // PaneSend answers these itself
                }
            }
        }
        if (images.isEmpty()) { go(emptyList()); return }
        // Images go up to the laptop first (each once, even across a retry); the message then names them by id.
        Thread {
            val ids = try { Result.success(attach.upload(images)) } catch (e: Exception) { Result.failure(e) }
            host.runOnUiThread {
                ids.onSuccess { go(it) }.onFailure { e ->
                    giveBack(text, images, (e as? Api.Failed)?.message ?: "The image did not reach the laptop. Is Tailscale on?", hidden)
                }
            }
        }.start()
    }

    private fun onWmux(w: WebView): Boolean = web === w && w.url?.let { inWmux(Uri.parse(it)) } == true

    /** A send that did not go: the text back in the box, above anything typed since, and the images. A password is typed
     *  again. While a password prompt is up, an ordinary message waits beside it. */
    private fun giveBack(text: String, images: List<Attachments.Item>, message: String, hidden: Boolean) {
        sending = false
        delivering = false
        if (secret) parked = WmuxLogic.afterFailure(text, parked, hidden)
        else if (!hidden && text.isNotEmpty()) {
            box.setText(WmuxLogic.afterFailure(text, box.text.toString(), false))
            box.setSelection(box.text.length)
        }
        attach.restore(images)
        host.snack(box, if (hidden) "$message Type the password again." else message)
    }

    private companion object {
        const val WORDS = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
            InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT
    }
}
