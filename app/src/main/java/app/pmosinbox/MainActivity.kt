package app.pmosinbox

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import com.google.android.gms.common.moduleinstall.ModuleInstall
import com.google.android.gms.common.moduleinstall.ModuleInstallRequest
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning

/**
 * The inbox itself is the laptop's page (cards, labelled options, a confirm screen before every send, free-text
 * reply), shown in a WebView that may only load the paired inbox origin. Pairing: scan the QR code that
 * `inbox_server.py pair` prints on the laptop (or open its one-time link), check the code matches, tap Pair.
 */
class MainActivity : Activity() {

    private lateinit var prefs: Prefs
    private lateinit var content: FrameLayout
    private lateinit var status: TextView
    private var web: WebView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        InboxWatchService.ensureChannels(this)
        buildShell()
        preloadScanner()
        if (!handleLink(intent)) showHome()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (!handleLink(intent)) web?.reload()
    }

    override fun onResume() {
        super.onResume()
        askNotificationPermission()
        refreshStatus()
        if (prefs.paired) InboxWatchService.start(this)
    }

    @Deprecated("Back goes back inside the inbox first")
    override fun onBackPressed() {
        val w = web
        if (w != null && w.canGoBack()) w.goBack() else super.onBackPressed()
    }

    // --- layout --------------------------------------------------------------------------------------------------

    private fun buildShell() {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(8), dp(8), dp(8))
        }
        val titles = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        titles.addView(TextView(this).apply {
            text = getString(R.string.app_name)
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
        })
        status = TextView(this).apply { textSize = 12f; alpha = 0.7f }
        titles.addView(status)
        bar.addView(titles, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        bar.addView(Button(this, null, android.R.attr.borderlessButtonStyle).apply {
            text = "Refresh"
            setOnClickListener { if (web != null) web?.reload() else showHome() }
        })
        bar.addView(Button(this, null, android.R.attr.borderlessButtonStyle).apply {
            text = "⋮"
            setOnClickListener { menu(it) }
        })
        root.addView(bar)
        content = FrameLayout(this)
        root.addView(content, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.setOnApplyWindowInsetsListener { v, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            WindowInsets.CONSUMED
        }
        setContentView(root)
    }

    private fun menu(anchor: View) {
        val popup = PopupMenu(this, anchor)
        popup.menu.add(0, 1, 0, "Pair again (scan QR)")
        popup.menu.add(0, 2, 1, "Battery: keep running")
        popup.menu.add(0, 3, 2, "Notification settings")
        if (prefs.host != null) popup.menu.add(0, 4, 3, "Forget this laptop")
        popup.setOnMenuItemClickListener {
            when (it.itemId) {
                1 -> scan()
                2 -> askBatteryExemption(force = true)
                3 -> startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
                4 -> forget()
            }
            true
        }
        popup.show()
    }

    private fun refreshStatus() {
        val host = prefs.host
        status.text = when {
            host == null -> "Not paired"
            !prefs.paired -> "Pairing with ${host.substringBefore('.')}"
            prefs.lastOkAt == 0L -> "Paired with ${host.substringBefore('.')} · connecting"
            else -> {
                val mins = (System.currentTimeMillis() - prefs.lastOkAt) / 60_000
                val seen = if (mins < 2) "connected" else "last reached ${mins} min ago"
                "Paired with ${host.substringBefore('.')} · $seen"
            }
        }
    }

    private fun showHome() {
        val base = prefs.base
        if (prefs.paired && base != null) {
            showWeb("$base/")
        } else {
            showSetup()
        }
        refreshStatus()
    }

    private fun showSetup(message: String = "") {
        web?.destroy()
        web = null
        content.removeAllViews()
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(32), dp(24), dp(24))
        }
        box.addView(TextView(this).apply {
            text = "Pair this phone with the inbox"
            textSize = 22f
            setTypeface(typeface, Typeface.BOLD)
        })
        box.addView(TextView(this).apply {
            text = "1. On the laptop, in your own PowerShell, run:\n    python system/scripts/inbox_server.py pair\n\n" +
                "2. Tap Scan and point the camera at the QR code it prints.\n\n" +
                "3. Check the code matches the laptop, then tap Pair.\n\nTailscale must be on, on this phone."
            textSize = 15f
            setPadding(0, dp(16), 0, dp(24))
        })
        if (message.isNotEmpty()) {
            box.addView(TextView(this).apply { text = message; textSize = 14f; setPadding(0, 0, 0, dp(16)) })
        }
        box.addView(Button(this).apply { text = "Scan the QR code"; setOnClickListener { scan() } })
        content.addView(box)
    }

    // --- pairing -------------------------------------------------------------------------------------------------

    private fun preloadScanner() {
        try {
            val scanner = GmsBarcodeScanning.getClient(this)
            ModuleInstall.getClient(this).installModules(ModuleInstallRequest.newBuilder().addApi(scanner).build())
        } catch (e: Exception) {
            // Play services will fetch the scanner on first use instead.
        }
    }

    private fun scan() {
        val options = GmsBarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build()
        GmsBarcodeScanning.getClient(this, options).startScan()
            .addOnSuccessListener { code -> if (!accept(PairLink.parse(code.rawValue))) showSetup("That QR code is not an inbox pairing code.") }
            .addOnFailureListener { showSetup("The scanner did not start (${it.javaClass.simpleName}). Try again in a minute.") }
    }

    private fun handleLink(intent: Intent?): Boolean {
        val data = intent?.data ?: return false
        if (intent.action != Intent.ACTION_VIEW) return false
        val link = PairLink.parse(data.toString())
        if (link == null) {
            showSetup("That link is not an inbox pairing link.")
            return true
        }
        return accept(link)
    }

    /**
     * Check the link, confirm the laptop and code, then open the pre-filled pair form; the user taps Pair there.
     * Once paired, a link to any other laptop is refused until "Forget this laptop" (a hostile link or QR code can
     * never repoint the app), and the host must resolve only to Tailscale addresses (a Funnel name in someone
     * else's tailnet resolves to public relays). Nothing changes, and the watch keeps running, until the new
     * pairing succeeds.
     */
    private fun accept(link: PairLink?): Boolean {
        if (link == null) return false
        val current = prefs.host
        if (prefs.paired && current != null && (current != link.host || prefs.port != link.port)) {
            showHome()
            AlertDialog.Builder(this)
                .setTitle("Already paired")
                .setMessage("This app is paired with ${current}. To pair with ${link.host} instead, open the menu and " +
                    "pick Forget this laptop first.")
                .setPositiveButton("OK", null)
                .show()
            return true
        }
        status.text = "Checking ${link.host}…"
        Thread {
            val ok = try {
                tailnetOnly(java.net.InetAddress.getAllByName(link.host).map { it.address })
            } catch (e: Exception) {
                false
            }
            runOnUiThread {
                if (!ok) {
                    showSetup("${link.host} is not reachable as a Tailscale address. Is Tailscale on, on this phone?")
                    refreshStatus()
                    return@runOnUiThread
                }
                AlertDialog.Builder(this)
                    .setTitle("Pair with this laptop?")
                    .setMessage("${link.host}\n\nCode ${link.shownCode}. Check it matches the code on the laptop.")
                    .setPositiveButton("Continue") { _, _ ->
                        if (!prefs.paired) {
                            prefs.host = link.host
                            prefs.port = link.port
                            prefs.lastEventId = -1
                            prefs.lastOkAt = 0
                        }
                        showWeb(link.pairUrl)
                        refreshStatus()
                    }
                    .setNegativeButton("Cancel") { _, _ -> showHome() }
                    .show()
            }
        }.start()
        return true
    }

    private fun pairedNow() {
        CookieManager.getInstance().flush()
        if (prefs.paired) return
        prefs.paired = true
        InboxWatchService.start(this)
        askBatteryExemption(force = false)
        refreshStatus()
    }

    private fun forget() {
        AlertDialog.Builder(this)
            .setTitle("Forget this laptop?")
            .setMessage("The app stops watching the inbox and drops its pairing. To pair again, scan a new QR code " +
                "from the laptop. On the laptop, also run: inbox_server.py revoke Pixel")
            .setPositiveButton("Forget") { _, _ ->
                InboxWatchService.stop(this)
                prefs.paired = false
                prefs.host = null
                prefs.lastEventId = -1
                prefs.lastOkAt = 0
                CookieManager.getInstance().removeAllCookies { CookieManager.getInstance().flush() }
                showSetup()
                refreshStatus()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // --- the inbox page ------------------------------------------------------------------------------------------

    private fun inInbox(uri: Uri): Boolean {
        val host = prefs.host ?: return false
        val port = if (uri.port == -1) 443 else uri.port
        return uri.scheme == "https" && uri.host.equals(host, ignoreCase = true) && port == prefs.port
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun showWeb(url: String) {
        content.removeAllViews()
        web?.destroy()
        val cookies = CookieManager.getInstance()
        cookies.setAcceptCookie(true)
        val w = WebView(this)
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
        }
        w.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val uri = request.url
                if (inInbox(uri)) return false
                // The only other link the page carries is the wmux console on the same laptop: open it outside.
                if (uri.scheme == "https" && uri.host.equals(prefs.host, ignoreCase = true)) {
                    try { startActivity(Intent(Intent.ACTION_VIEW, uri)) } catch (e: Exception) { }
                }
                return true
            }

            override fun onPageFinished(view: WebView, url: String) {
                val uri = Uri.parse(url)
                if (inInbox(uri) && (uri.path == "/" || uri.path.isNullOrEmpty()) && cookies.getCookie("${prefs.base}/") != null) {
                    pairedNow()
                }
                refreshStatus()
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: android.webkit.WebResourceError) {
                if (request.isForMainFrame) {
                    status.text = "Cannot reach the laptop. Is Tailscale on? (${error.description})"
                }
            }
        }
        content.addView(w, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        web = w
        w.loadUrl(url)
    }

    // --- permissions ---------------------------------------------------------------------------------------------

    private fun askNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 7)
        }
    }

    @SuppressLint("BatteryLife")
    private fun askBatteryExemption(force: Boolean) {
        val pm = getSystemService(PowerManager::class.java)
        if (!force && pm.isIgnoringBatteryOptimizations(packageName)) return
        try {
            val intent = if (pm.isIgnoringBatteryOptimizations(packageName)) {
                Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
            } else {
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))
            }
            startActivity(intent)
        } catch (e: Exception) {
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
}
