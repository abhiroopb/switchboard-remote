package app.pmosinbox

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowInsets
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File

/** Opens any link tapped in the app: the viewer for laptop files the laptop allows, the phone browser for web pages. */
object Opener {
    fun open(activity: Activity, api: Api, prefs: Prefs, url: String) {
        when (val route = LinkRouter.route(url, prefs.host, prefs.port)) {
            is LinkRouter.Route.Resolve -> resolve(activity, api, route.ref)
            is LinkRouter.Route.Laptop -> resolve(activity, api, route.ref)
            is LinkRouter.Route.Browser -> web(activity, route.url)
            LinkRouter.Route.Ignore -> Toast.makeText(activity, "That link can't be opened here.", Toast.LENGTH_SHORT).show()
        }
    }

    /** A web address in its own app when that is installed and takes it (AppLinks), else in the phone's browser, and never a list
     *  of apps to choose from. An email's goes to the browser through GmailSite: the Gmail app shows its inbox instead (rt-cf19fb9d5169). */
    private fun web(activity: Activity, url: String) {
        fun go(change: Intent.() -> Unit): Boolean = try {
            activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE).apply(change)); true
        } catch (e: Exception) { false }     // not installed, or it doesn't take this address
        fun browser(): Boolean = try { GmailSite.browser(activity) } catch (e: Exception) { null }?.let { p -> go { setPackage(p) } } ?: (!AppLinks.browserOnly(url) && go {})
        val opened = if (MailLogic.safeLink(url).isNotEmpty()) GmailSite.open(activity, url) else when {
            AppLinks.host(url).isEmpty() -> browser()
            else -> AppLinks.apps(url).any { p -> go { setPackage(p); addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) } } ||
                android.os.Build.VERSION.SDK_INT >= 30 && go { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_REQUIRE_NON_BROWSER or Intent.FLAG_ACTIVITY_REQUIRE_DEFAULT) } ||
                browser()
        }
        if (!opened) Toast.makeText(activity, "No browser to open it.", Toast.LENGTH_SHORT).show()
    }

    private val inFlight = HashSet<String>()

    /** The laptop's own page for an email link, for a laptop too old to open it in MailActivity. */
    fun oldPage(activity: Activity, api: Api, key: String) = resolve(activity, api, "pm-os:card:$key", old = true)

    private fun resolve(activity: Activity, api: Api, ref: String, old: Boolean = false) {
        // An email has a screen of its own, with what he can do about it under it (rt-548377e78567).
        val mail = MailLogic.linked(ref)
        if (mail.isNotEmpty() && !old) { MailActivity.openLinked(activity, mail); return }
        // A second tap on the same row while the laptop is still answering does nothing (rt-001308af7ada).
        if (!OpenerLogic.claim(inFlight, ref)) return
        Toast.makeText(activity, OpenerLogic.OPENING, Toast.LENGTH_SHORT).show()
        val secure = activity.window.attributes.flags and android.view.WindowManager.LayoutParams.FLAG_SECURE != 0
        Thread {
            var failure: Throwable? = null
            val got = try { api.getJson(LinkRouter.resolvePath(ref), 20) } catch (e: Throwable) { failure = e; null }
            activity.runOnUiThread {
                inFlight.remove(ref)
                if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                when (val kind = got?.optString("kind") ?: "") {
                    "note", "compare", "image", "pdf" -> activity.startActivity(Intent(activity, ViewerActivity::class.java)
                        .putExtra(ViewerActivity.EXTRA_PATH, got!!.optString("url"))
                        .putExtra(ViewerActivity.EXTRA_KIND, kind)
                        .putExtra(ViewerActivity.EXTRA_NAME, got.optString("name"))
                        .putExtra(ViewerActivity.EXTRA_SECURE, secure))
                    "browser" -> if (ref.startsWith("https://")) web(activity, ref) else Toast.makeText(activity, OpenerLogic.NOT_ON_PHONE, Toast.LENGTH_SHORT).show()
                    "" -> Toast.makeText(activity, OpenerLogic.failMessage(failure), Toast.LENGTH_SHORT).show()
                    else -> Toast.makeText(activity, OpenerLogic.NOT_ON_PHONE, Toast.LENGTH_SHORT).show()
                }
            }
        }.start()
    }
}

/** The pure parts of Opener, kept apart for unit tests. */
object OpenerLogic {
    const val OPENING = "Opening…"
    const val NOT_ON_PHONE = "Not available on the phone"
    const val TIMED_OUT = "The laptop didn't answer in time. Try again."
    const val UNREACHABLE = "Cannot reach the laptop to open it."

    /** True when this ref was not already being resolved; it is then marked in flight. */
    fun claim(inFlight: MutableSet<String>, ref: String): Boolean = inFlight.add(ref)

    /** The timeout wording only for a timeout, anywhere in the cause chain; the old wording otherwise. */
    fun failMessage(e: Throwable?): String {
        var t = e
        var depth = 0
        while (t != null && depth < 8) {
            if (t is java.net.SocketTimeoutException) return TIMED_OUT
            t = t.cause
            depth++
        }
        return UNREACHABLE
    }
}

/**
 * The file viewer (the owner, Dec 9 2026: "letting me read the artifacts, view images, etc."). Notes render as readable
 * text with images inline, compare pages as swipeable labelled images, single images full width: all as pages the
 * laptop renders, shown in a WebView with no script that loads only the paired origin. PDFs are downloaded into
 * the app's private cache and drawn page by page with Android's PdfRenderer; the copy is deleted as soon as it is open.
 */
class ViewerActivity : LockedActivity() {

    companion object {
        const val PDF_PAGES = 30
        /** Pixel memory for all rendered pages together (about 13 Letter pages at full width). */
        const val PDF_BUDGET = 96L * 1024 * 1024

        /** Any PDF copy left from an earlier run (the app killed between write and open) is removed at start. */
        fun clearLeftovers(dir: File) {
            dir.listFiles { f -> f.name.startsWith("viewer-") && f.name.endsWith(".pdf") }?.forEach { it.delete() }
        }

        const val EXTRA_PATH = "path"
        const val EXTRA_KIND = "kind"
        const val EXTRA_NAME = "name"
        /** Draw a PDF here instead of handing it to the phone's PDF app. */
        const val EXTRA_IN_APP = "in_app"
        /** Opened from an approval, a code or a message: no screenshots here either. */
        const val EXTRA_SECURE = "secure"
    }

    private lateinit var api: Api
    private lateinit var body: FrameLayout
    private var web: WebView? = null

    /** True only while script is on to read a selection: every request of any kind is refused then. */
    @Volatile private var scriptWindow = false
    private var loaded = false

    /** Pages the laptop itself said are a rendered Markdown note, by address. */
    private val markdown = java.util.concurrent.ConcurrentHashMap<String, Boolean>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent.getBooleanExtra(EXTRA_SECURE, false)) MailActivity.blockScreenshots(this)
        onBackPressedDispatcher.addCallback(this, backInPage)
        api = Api(prefs)
        val pal = Palette(this)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(pal.bg) }
        val bar = Ui.hbox(this).apply { setPadding(dp(4), dp(4), dp(12), dp(4)) }
        bar.addView(Ui.iconButton(this, R.drawable.ic_back, "Back") { finish() })
        bar.addView(TextView(this).apply {
            text = intent.getStringExtra(EXTRA_NAME) ?: ""
            textSize = 17f
            typeface = TodayLook.face(context, 600)
            setTextColor(pal.ink)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        // Batch 2 (rt-8d9e79bee53a): comment on the whole note; Comment in the selection bar quotes the words picked.
        if (intent.getStringExtra(EXTRA_KIND) == "note") {
            bar.addView(Ui.iconButton(this, R.drawable.ic_chat, "Comment on this note") { comment("") })
        }
        // 1.5.4: share what is on screen (a note's text, an image, a PDF, a compare page's images).
        bar.addView(Ui.iconButton(this, R.drawable.ic_share, "Share") { shareCurrent() })
        root.addView(bar)
        body = FrameLayout(this)
        // On the tablet the page keeps a readable width instead of stretching edge to edge.
        root.addView(Ui.column(body, 900), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.setOnApplyWindowInsetsListener { v, insets ->
            val bars = Ui.barInsets(insets, withIme = false)
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            Ui.consumed(insets)
        }
        setContentView(root)
    }

    override fun onStart() {
        super.onStart()
        if (intent.getBooleanExtra(EXTRA_SECURE, false)) MailActivity.blockScreenshots(this)
    }

    override fun onUnlockedContent() {
        if (loaded) return
        loaded = true
        val path = intent.getStringExtra(EXTRA_PATH) ?: ""
        val base = prefs.base
        if (base == null || !(path.startsWith("/view?") || path.startsWith("/file?"))) { finish(); return }
        if (intent.getStringExtra(EXTRA_KIND) == "pdf") showPdf(path) else showPage(base + path)
    }

    override fun onDestroy() {
        web?.destroy()
        super.onDestroy()
    }

    /** One comment sheet per note on screen, so a comment that did not send is still there when it opens again. */
    private var comments: Pair<String, CommentSheet>? = null

    /** Batch 2 (rt-8d9e79bee53a): the comment sheet for the note on screen, quoting `selected` when given. */
    private fun comment(selected: String) {
        val ref = Share.refOf(web?.url) ?: Share.refOf(intent.getStringExtra(EXTRA_PATH)) ?: return
        val sheet = comments?.takeIf { it.first == ref }?.second ?: CommentSheet(this, api, ref, body).also { comments = ref to it }
        sheet.show(selected)
    }

    /**
     * A Markdown note's /view page: the laptop escapes every bit of HTML in it, so it holds no script of its own. The
     * laptop says so in a header. The address can't: a link that ends in .md can open an .html page (security, 2.0.0).
     */
    private fun isMarkdownView(url: String?): Boolean =
        url != null && LinkRouter.sameOrigin(url, prefs.host, prefs.port) && markdown[ViewerPage.key(url)] == true

    /**
     * Comment in the selection bar: the selected words, read with one `getSelection()` call. The page runs with
     * script off (security review, 1.2), so script is on only for that call and off again in its answer, or after
     * two seconds if no answer comes. Only on a page the laptop calls a Markdown note (security review, batch 2). In
     * that moment every request is refused, and every page carries ViewerPage.POLICY, so script of its own never runs.
     * Anywhere else the sheet opens with no quote and script stays off.
     */
    private fun commentOnSelection(mode: android.view.ActionMode) {
        val w = web ?: return
        if (!isMarkdownView(w.url)) {
            mode.finish()
            comment("")
            return
        }
        var done = false
        val finish = { result: String? ->
            if (!done) {
                done = true
                w.settings.javaScriptEnabled = false
                scriptWindow = false
                mode.finish()
                comment(CommentLogic.quoteFromJs(result))
            }
        }
        scriptWindow = true
        w.settings.javaScriptEnabled = true
        w.evaluateJavascript("(function(){var s=window.getSelection();return s?String(s):''})()") { finish(it) }
        w.postDelayed({ finish(null) }, 2000)
    }

    /** The file on screen: the page the viewer navigated to (a relative link inside a note), else the one it opened. */
    private fun shareCurrent() {
        val ref = Share.refOf(web?.url) ?: Share.refOf(intent.getStringExtra(EXTRA_PATH)) ?: return
        Share.share(this, api, ref)
    }

    /** Back goes back inside the viewer first (through the dispatcher: target SDK 36 skips onBackPressed). */
    private val backInPage = object : androidx.activity.OnBackPressedCallback(true) {
        override fun handleOnBackPressed() {
            val w = web
            if (w != null && w.canGoBack()) { w.goBack(); return }
            isEnabled = false
            onBackPressedDispatcher.onBackPressed()
            isEnabled = true
        }
    }

    private fun showPage(url: String) {
        val w = CommentWebView(this)
        w.setBackgroundColor(Palette(this).bg)   // no white flash while the page loads
        if (intent.getStringExtra(EXTRA_KIND) == "note") {
            w.onComment = { mode -> commentOnSelection(mode) }
            w.canComment = { isMarkdownView(w.url) }
        }
        CookieManager.getInstance().setAcceptThirdPartyCookies(w, false)
        w.settings.apply {
            javaScriptEnabled = false
            domStorageEnabled = false
            allowFileAccess = false
            allowContentAccess = false
            setGeolocationEnabled(false)
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            cacheMode = WebSettings.LOAD_NO_CACHE
            setSupportMultipleWindows(false)
            safeBrowsingEnabled = true
            builtInZoomControls = true
            displayZoomControls = false
            useWideViewPort = true
            loadWithOverviewMode = true
            textZoom = prefs.textPercent
        }
        w.webViewClient = object : WebViewClient() {
            @Volatile private var codePage = false
            override fun onPageCommitVisible(view: WebView, url: String) { secureMail(ViewerPage, codePage) }

            /**
             * Every request the page makes is fetched natively with the inbox cookie from the app's own storage (no
             * WebView holds it since 1.2), and only from the paired origin. Anything else gets a 403.
             */
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                val u = request.url
                if (scriptWindow) return refused()
                if (u.scheme == "data") return null
                if (request.method != "GET" || !LinkRouter.sameOrigin(u.toString(), prefs.host, prefs.port)) return refused()
                val path = (u.encodedPath ?: "/") + (u.encodedQuery?.let { "?$it" } ?: "")
                if (path == TodayLook.NOTE_FONT) return WebResourceResponse("font/ttf", null, 200, "OK", emptyMap(),
                    resources.openRawResource(R.font.hanken_grotesk))
                val key = ViewerPage.key(u.toString())
                if (request.isForMainFrame) markdown.remove(key)
                return try {
                    val (type, got) = api.getBytes(path, 16 * 1024 * 1024) { header ->
                        if (ViewerPage.isNote(key, request.isForMainFrame, header)) markdown[key] = true
                    }
                    val bytes = if (path == "/view.css") got + TodayLook.noteCss(TodayLook.dark(this@ViewerActivity)).toByteArray() else got
                    // An email's page: out of screenshots while it may hold a code, set before the page can draw and
                    // taken off only once another page has taken its place.
                    if (request.isForMainFrame) {
                        codePage = ViewerPage.mayHold(path, got) || intent.getBooleanExtra(EXTRA_SECURE, false)
                        if (codePage) runOnUiThread { secureMail(ViewerPage, true) }
                    }
                    val mime = type.substringBefore(';').trim().ifBlank { "application/octet-stream" }
                    val charset = Regex("charset=([\\w-]+)", RegexOption.IGNORE_CASE).find(type)?.groupValues?.get(1)
                    WebResourceResponse(mime, charset, 200, "OK", ViewerPage.HEADERS, bytes.inputStream())
                } catch (e: Exception) {
                    refused()
                }
            }

            private fun refused() = WebResourceResponse("text/plain", "utf-8", 403, "Forbidden", emptyMap(), "".byteInputStream())

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (scriptWindow) return true   // nothing leaves or loads while script is on
                val u = request.url
                if (LinkRouter.sameOrigin(u.toString(), prefs.host, prefs.port) && (u.path == "/view" || u.path == "/file")) {
                    val ref = u.getQueryParameter("ref") ?: ""
                    if (!ref.lowercase().endsWith(".pdf") && MailLogic.linked(ref).isEmpty()) return false
                }
                Opener.open(this@ViewerActivity, api, prefs, u.toString())
                return true
            }
        }
        body.addView(w, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        web = w
        w.loadUrl(url)
    }

    private fun showPdf(path: String) {
        val note = TextView(this).apply { text = "Loading the PDF…"; setPadding(dp(16), dp(16), dp(16), dp(16)) }
        body.addView(note)
        val width = (resources.displayMetrics.widthPixels - dp(12)).coerceAtMost(dp(900)).coerceAtMost(1800)
        Thread {
            val bytes = try { api.getBytes(path).second } catch (e: Exception) { null }
            if (bytes == null || bytes.size < 5 || String(bytes, 0, 5) != "%PDF-") {
                runOnUiThread { note.text = "Not available on the phone" }
                return@Thread
            }
            // 1.5.4: the phone's own PDF app first (the owner asked for the system viewer); the in-app pages only
            // when no app takes it.
            if (!intent.getBooleanExtra(EXTRA_IN_APP, false)) {
                // The copy is written here, off the main thread; only the hand-off runs on it. If the hand-off has
                // not run within 10 s, it is called off (state 2), so the PDF never opens both in-app and outside.
                val handed = java.util.concurrent.atomic.AtomicBoolean(false)
                val state = java.util.concurrent.atomic.AtomicInteger(0)   // 0 waiting, 1 running, 2 called off
                val done = java.util.concurrent.CountDownLatch(1)
                val pdf = try { Share.pdfFile(this, intent.getStringExtra(EXTRA_NAME) ?: "document.pdf", bytes) } catch (e: Exception) { null }
                if (pdf != null) {
                    runOnUiThread {
                        try {
                            if (state.compareAndSet(0, 1)) handed.set(!isDestroyed && Share.openPdf(this, pdf))
                        } finally {
                            done.countDown()
                        }
                    }
                    if (!done.await(10, java.util.concurrent.TimeUnit.SECONDS)) state.compareAndSet(0, 2)
                    done.await(2, java.util.concurrent.TimeUnit.SECONDS)
                    if (handed.get()) { runOnUiThread { finish() }; return@Thread }
                    if (state.get() != 1) pdf.delete()
                }
            }
            // PdfRenderer needs a file. The copy is deleted as soon as it is open (the open handle keeps working),
            // so nothing stays on disk even if Android kills the app mid-render.
            val file = File(cacheDir, "viewer-${System.nanoTime()}.pdf")
            val pages = mutableListOf<Bitmap>()
            var total = 0
            var failure: String? = null
            try {
                file.writeBytes(bytes)
                val fd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
                file.delete()
                PdfRenderer(fd).use { renderer ->
                    total = renderer.pageCount
                    var bytesUsed = 0L
                    for (i in 0 until total.coerceAtMost(PDF_PAGES)) {
                        renderer.openPage(i).use { page ->
                            val scale = width.toFloat() / page.width.coerceAtLeast(1)
                            val h = (page.height * scale).toInt().coerceIn(1, width * 3)
                            bytesUsed += width.toLong() * h * 4
                            if (bytesUsed > PDF_BUDGET && pages.isNotEmpty()) return@use
                            val bmp = Bitmap.createBitmap(width, h, Bitmap.Config.ARGB_8888)
                            bmp.eraseColor(Color.WHITE)
                            page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            pages.add(bmp)
                        }
                    }
                }
            } catch (e: Throwable) {   // OutOfMemoryError included: a huge or hostile PDF must not crash the app
                failure = e.javaClass.simpleName
            } finally {
                file.delete()
            }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                if (failure != null && pages.isEmpty()) {
                    note.text = "This PDF could not be shown ($failure)."
                    return@runOnUiThread
                }
                val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(6), dp(6), dp(6), dp(24)) }
                pages.forEach { bmp ->
                    col.addView(ImageView(this).apply { setImageBitmap(bmp); adjustViewBounds = true; setPadding(0, 0, 0, dp(8)) })
                }
                if (total > pages.size) col.addView(TextView(this).apply {
                    text = "Showing the first ${pages.size} of $total pages."
                    setPadding(dp(10), dp(8), dp(10), dp(8))
                })
                body.removeView(note)
                body.addView(ScrollView(this).apply { addView(col) })
            }
        }.start()
    }
}
