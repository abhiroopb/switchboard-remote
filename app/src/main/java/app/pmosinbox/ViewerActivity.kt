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
            is LinkRouter.Route.Browser -> try {
                activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(route.url)).addCategory(Intent.CATEGORY_BROWSABLE))
            } catch (e: Exception) {
                Toast.makeText(activity, "No browser to open it.", Toast.LENGTH_SHORT).show()
            }
            LinkRouter.Route.Ignore -> {}
        }
    }

    private fun resolve(activity: Activity, api: Api, ref: String) {
        Thread {
            val got = try { api.getJson(LinkRouter.resolvePath(ref), 20) } catch (e: Exception) { null }
            activity.runOnUiThread {
                when (val kind = got?.optString("kind") ?: "") {
                    "note", "compare", "image", "pdf" -> activity.startActivity(Intent(activity, ViewerActivity::class.java)
                        .putExtra(ViewerActivity.EXTRA_PATH, got!!.optString("url"))
                        .putExtra(ViewerActivity.EXTRA_KIND, kind)
                        .putExtra(ViewerActivity.EXTRA_NAME, got.optString("name")))
                    "browser" -> if (ref.startsWith("https://")) try {
                        activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(ref)).addCategory(Intent.CATEGORY_BROWSABLE))
                    } catch (e: Exception) { }
                    "" -> Toast.makeText(activity, "Cannot reach the laptop to open it.", Toast.LENGTH_SHORT).show()
                    else -> Toast.makeText(activity, "Not available on the phone", Toast.LENGTH_SHORT).show()
                }
            }
        }.start()
    }
}

/**
 * The file viewer (Abhi, Dec 9 2026: "letting me read the artifacts, view images, etc."). Notes render as readable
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
    }

    private lateinit var api: Api
    private lateinit var body: FrameLayout
    private var web: WebView? = null
    private var loaded = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        api = Api(prefs)
        val pal = Palette(this)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(pal.bg) }
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        bar.addView(Button(this, null, android.R.attr.borderlessButtonStyle).apply { text = "‹ Back"; setOnClickListener { finish() } })
        bar.addView(TextView(this).apply {
            text = intent.getStringExtra(EXTRA_NAME) ?: ""
            textSize = 15f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(pal.ink)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(bar)
        body = FrameLayout(this)
        root.addView(body, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.setOnApplyWindowInsetsListener { v, insets ->
            val bars = Ui.barInsets(insets, withIme = false)
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            Ui.consumed(insets)
        }
        setContentView(root)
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

    @Deprecated("Back goes back inside the viewer first")
    override fun onBackPressed() {
        val w = web
        if (w != null && w.canGoBack()) w.goBack() else super.onBackPressed()
    }

    private fun showPage(url: String) {
        val w = WebView(this)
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
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val u = request.url
                if (LinkRouter.sameOrigin(u.toString(), prefs.host, prefs.port) && (u.path == "/view" || u.path == "/file")) {
                    val ref = u.getQueryParameter("ref") ?: ""
                    if (!ref.lowercase().endsWith(".pdf")) return false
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
        val width = (resources.displayMetrics.widthPixels - dp(12)).coerceAtMost(1200)
        Thread {
            val bytes = try { api.getBytes(path) } catch (e: Exception) { null }
            if (bytes == null || bytes.size < 5 || String(bytes, 0, 5) != "%PDF-") {
                runOnUiThread { note.text = "Not available on the phone" }
                return@Thread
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
