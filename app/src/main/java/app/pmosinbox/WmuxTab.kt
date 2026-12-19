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
    private val ui = android.os.Handler(android.os.Looper.getMainLooper())
    override val view: View get() = root
    override val fullBleed: Boolean get() = true

    init {
        val page = FrameLayout(host)
        page.addView(webFrame, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        // The app's menu, over the right end of wmux's pane bar (the page leaves it room, Js.wmuxSetup).
        val more = Ui.iconButton(host, R.drawable.ic_more, "Menu") { menu(it) }.apply {
            backgroundTintList = Ui.tint(pal.cardHigh)
            iconTint = Ui.tint(pal.ink)
            cornerRadius = Ui.dp(host, 20)
            alpha = 0.92f
        }
        page.addView(more, FrameLayout.LayoutParams(Ui.dp(host, 40), Ui.dp(host, 40), Gravity.TOP or Gravity.END).apply {
            topMargin = Ui.dp(host, 4); marginEnd = Ui.dp(host, 4)
        })
        root.addView(page, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        box.apply {
            hint = "Message the pane"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT
            imeOptions = EditorInfo.IME_FLAG_NO_ENTER_ACTION
            maxLines = 5
            textSize = 16f
            minHeight = Ui.touch(host)
            setTextColor(pal.ink)
            setHintTextColor(pal.muted)
        }
        val keys = Ui.iconButton(host, R.drawable.ic_keyboard, "Show or hide wmux's keys") { toggleKeys() }
            .apply { iconTint = Ui.tint(pal.muted) }
        val image = attach.button().apply { iconTint = Ui.tint(pal.muted) }
        stripHolder.setPadding(Ui.dp(host, 16), 0, Ui.dp(host, 16), 0)
        root.addView(stripHolder)
        root.addView(Ui.pillRow(host, box, listOf(keys, image), listOf(host.dictation.micButton(box)),
            Ui.iconButton(host, R.drawable.ic_send, "Send to the focused pane") { send() }))
        showStrip()
    }

    private fun showStrip() {
        stripHolder.removeAllViews()
        stripHolder.addView(attach.strip())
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
        if (inWmux(Uri.parse(url))) view.evaluateJavascript(Js.wmuxSetup(), null)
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
        ui.removeCallbacksAndMessages(null)
        sending = false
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
                    if (inWmux(u) && u.path == Js.SCROLL_PATH) return scrollKey(request)
                    if (inWmux(u)) return WmuxAssets.patched(host, request)
                    if (u.scheme == "data" || u.scheme == "blob") return null
                    return WebResourceResponse("text/plain", "utf-8", 403, "Forbidden", emptyMap(), null)
                }

                override fun onPageFinished(view: WebView, url: String?) {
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
        return WebResourceResponse("application/json", "utf-8", 200, "OK",
            mapOf("Cache-Control" to "no-store", "X-Content-Type-Options" to "nosniff"),
            ByteArrayInputStream(out.toString().toByteArray(Charsets.UTF_8)))
    }

    private fun zoom(delta: Int) {
        val pct = (host.prefs.wmuxTextPercent + delta).coerceIn(50, 250)
        host.prefs.wmuxTextPercent = pct
        web?.settings?.textZoom = pct
        Toast.makeText(host, "Text $pct%", Toast.LENGTH_SHORT).show()
    }

    private fun send() {
        if (host.dictation.holdSend(box)) return
        val text = box.text.toString().trim()
        val w = web ?: return
        if (text.isEmpty() && attach.isEmpty) return
        if (sending) {
            Toast.makeText(host, "Still sending the last message.", Toast.LENGTH_SHORT).show()
            return
        }
        if (!onWmux(w)) {   // never type into a page that is not the laptop's wmux
            Toast.makeText(host, "The wmux console is not open. Pick Refresh in the menu.", Toast.LENGTH_LONG).show()
            return
        }
        sending = true
        val images = attach.take()
        box.setText("")   // cleared now, like the CoS composer; it comes back on failure while the box is still empty
        if (images.isEmpty()) { type(w, text, images); return }
        // Images go up to the laptop first (each once, even across a retry); their paths follow the text.
        Thread {
            val result = try { Result.success(attach.uploadPaths(images)) } catch (e: Exception) { Result.failure(e) }
            host.runOnUiThread {
                result.onSuccess { paths -> type(w, text, images, paths) }.onFailure { e ->
                    giveBack(text, images, (e as? Api.Failed)?.message ?: "The image did not reach the laptop. Is Tailscale on?")
                }
            }
        }.start()
    }

    private fun onWmux(w: WebView): Boolean = web === w && w.url?.let { inWmux(Uri.parse(it)) } == true

    /** A send that did not go: the text back in the box (unless something new was typed meanwhile) and the images. */
    private fun giveBack(text: String, images: List<Attachments.Item>, message: String) {
        sending = false
        web?.evaluateJavascript(Js.restoreKeys(), null)   // a keys bar opened only for this send closes again
        if (box.text.isBlank() && text.isNotEmpty()) {
            box.setText(text)
            box.setSelection(box.text.length)
        }
        attach.restore(images)
        Toast.makeText(host, message, Toast.LENGTH_LONG).show()
    }

    private fun type(w: WebView, text: String, images: List<Attachments.Item>, paths: List<String> = emptyList(),
                     tries: Int = 0, rebound: Boolean = false) {
        if (!onWmux(w)) {
            giveBack(text, images, "The wmux console closed before the send. Nothing was typed.")
            return
        }
        w.evaluateJavascript(Js.composeAndSend(WmuxLogic.withImagePaths(text, paths))) { result ->
            when (val step = WmuxLogic.sendStep(WmuxLogic.jsString(result), tries + 1, rebound)) {
                is WmuxLogic.SendStep.Confirm -> confirm(w, text, images, 0)
                is WmuxLogic.SendStep.Again -> ui.postDelayed({ type(w, text, images, paths, tries + 1, rebound) }, step.delayMs)
                is WmuxLogic.SendStep.Rebind -> rebind(w, text, images, paths, tries + 1)
                is WmuxLogic.SendStep.GiveBack -> giveBack(text, images, step.message)
            }
        }
    }

    /** The pane this view showed has no composer (1.7.0): back to wmux's list, open the same pane again (its live id
     *  after a wmux restart), then send once more. Nothing is typed until the pane is open again. */
    private fun rebind(w: WebView, text: String, images: List<Attachments.Item>, paths: List<String>, tries: Int) {
        w.evaluateJavascript(Js.wmuxRebind()) { r ->
            if (WmuxLogic.jsString(r) != "back") {
                giveBack(text, images, WmuxLogic.reopenGiveBack("unknown")!!)
                return@evaluateJavascript
            }
            reopen(w, text, images, paths, tries, 0)
        }
    }

    private fun reopen(w: WebView, text: String, images: List<Attachments.Item>, paths: List<String>, tries: Int, waits: Int) {
        ui.postDelayed({
            if (!onWmux(w)) { giveBack(text, images, "The wmux console closed before the send. Nothing was typed."); return@postDelayed }
            w.evaluateJavascript(Js.wmuxReopen()) { r ->
                val got = WmuxLogic.jsString(r)
                val stop = WmuxLogic.reopenGiveBack(got)
                when {
                    stop != null -> giveBack(text, images, stop)
                    got == "waiting" && waits < 6 -> reopen(w, text, images, paths, tries, waits + 1)
                    got == "waiting" -> giveBack(text, images, WmuxLogic.reopenGiveBack("missing")!!)
                    // The reopened pane starts over: its keys bar may be closed again (code review).
                    else -> ui.postDelayed({ type(w, text, images, paths, 0, rebound = true) }, 1200)
                }
            }
        }, 600)
    }

    /** Waits for wmux to say the laptop took the send (its box empties) or failed it (its error shows). */
    private fun confirm(w: WebView, text: String, images: List<Attachments.Item>, tries: Int) {
        ui.postDelayed({
            if (web !== w) {
                giveBack(text, images, "The wmux console closed before the laptop confirmed. Check the pane before sending again.")
                return@postDelayed
            }
            w.evaluateJavascript(Js.composeState()) { result ->
                val state = WmuxLogic.jsString(result)
                when {
                    state == "done" -> {
                        sending = false
                        w.evaluateJavascript(Js.restoreKeys(), null)
                    }
                    state.startsWith("error:") -> {
                        w.evaluateJavascript(Js.composeClear(), null)
                        giveBack(text, images, state.removePrefix("error:").ifBlank { "wmux could not send it." })
                    }
                    state == "gone" -> giveBack(text, images, "The pane closed before the laptop confirmed. Check it before sending again.")
                    tries + 1 >= CONFIRM_TRIES -> {
                        // Still unconfirmed: wmux keeps the text, and shows its own Send button with it if it fails.
                        sending = false
                        Toast.makeText(host, "The laptop has not confirmed the send yet.", Toast.LENGTH_LONG).show()
                    }
                    else -> confirm(w, text, images, tries + 1)
                }
            }
        }, CONFIRM_EVERY_MS)
    }

    private companion object {
        const val CONFIRM_EVERY_MS = 500L
        const val CONFIRM_TRIES = 120   // a minute, room for wmux's confirm sheet
    }
}
