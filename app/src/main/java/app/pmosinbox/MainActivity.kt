package app.pmosinbox

import android.Manifest
import android.annotation.SuppressLint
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
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import com.google.android.gms.common.moduleinstall.ModuleInstall
import com.google.android.gms.common.moduleinstall.ModuleInstallRequest
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning

/**
 * PM OS Remote: the phone console for PM OS. Four tabs: CoS (native chat), Workers (every wmux tab, live), Inbox
 * (the laptop's inbox page, with its confirm screen), and wmux (the laptop's wmux console with a phone-keyboard
 * compose bar). Links to notes, compare pages, images and PDFs open in the app's viewer. The app lock covers
 * everything until fingerprint, face or the phone's PIN.
 *
 * Pairing: scan the QR code that `inbox_server.py pair` prints on the laptop (or open its one-time link), check the
 * code matches, tap Pair. The wmux tab pairs on its own, from wmux's own QR code.
 */
class MainActivity : LockedActivity() {

    lateinit var api: Api
    private lateinit var content: FrameLayout
    private lateinit var status: TextView
    private lateinit var tabBar: LinearLayout
    private val tabs = mutableListOf<Tab>()
    private val tabButtons = mutableListOf<Button>()
    private var current = -1
    private var pendingIntent: Intent? = null
    private var setupShown = false

    private val cos by lazy { CosTab(this) }
    private val workers by lazy { WorkersTab(this) }
    private val inbox by lazy { InboxTab(this) }
    private val wmux by lazy { WmuxTab(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        api = Api(prefs)
        InboxWatchService.ensureChannels(this)
        buildShell()
        preloadScanner()
        // A recreated activity (a theme or font change) must not replay the intent it was first started with.
        if (savedInstanceState == null) pendingIntent = intent
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        pendingIntent = intent
        // onNewIntent runs before onStart: when the app comes back from the background the lock check has not run
        // yet, so the intent waits for onUnlockedContent.
        if (started && !isLocked) consumeIntent()
    }

    override fun onUnlockedContent() {
        askNotificationPermission()
        if (prefs.paired) InboxWatchService.start(this)
        if (!consumeIntent()) showHome()
        refreshStatus()
    }

    override fun onStop() {
        if (current >= 0) tabs[current].hidden()
        super.onStop()
    }

    override fun onDestroy() {
        inbox.destroy()
        wmux.destroy()
        super.onDestroy()
    }

    @Deprecated("Back goes back inside the open tab first")
    override fun onBackPressed() {
        val handled = when (tabs.getOrNull(current)) {
            workers -> workers.back()
            inbox -> inbox.back()
            wmux -> wmux.back()
            else -> false
        }
        if (!handled) super.onBackPressed()
    }

    /** A pairing link or a tap on a notification. Returns true when it showed something. */
    private fun consumeIntent(): Boolean {
        val i = pendingIntent ?: return false
        pendingIntent = null
        if (handleLink(i)) return true
        if (i.getBooleanExtra(EXTRA_OPEN_INBOX, false) && prefs.paired) {
            showHome()
            select(TAB_INBOX)
            inbox.reload()
            return true
        }
        return false
    }

    // --- layout --------------------------------------------------------------------------------------------------

    private fun buildShell() {
        val pal = Palette(this)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(pal.bg) }
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(6), dp(4), dp(6))
        }
        val titles = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        titles.addView(TextView(this).apply {
            text = getString(R.string.app_name)
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(pal.ink)
        })
        status = TextView(this).apply { textSize = 12f; setTextColor(pal.muted) }
        titles.addView(status)
        bar.addView(titles, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        bar.addView(Button(this, null, android.R.attr.borderlessButtonStyle).apply {
            text = "⋮"
            contentDescription = "Menu"
            setOnClickListener { menu(it) }
        })
        root.addView(bar)
        content = FrameLayout(this)
        root.addView(content, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        tabBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(pal.card)
            visibility = View.GONE
        }
        listOf("Inbox", "CoS", "Workers", "wmux").forEachIndexed { n, label ->
            val b = Button(this, null, android.R.attr.borderlessButtonStyle).apply {
                text = label
                isAllCaps = false
                textSize = 15f
                setOnClickListener { select(n) }
            }
            tabButtons.add(b)
            tabBar.addView(b, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        root.addView(tabBar)
        root.setOnApplyWindowInsetsListener { v, insets ->
            val bars = Ui.barInsets(insets, withIme = true)
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            Ui.consumed(insets)
        }
        setContentView(root)
    }

    private fun menu(anchor: View) {
        val popup = PopupMenu(this, anchor)
        track(popup)
        popup.menu.add(0, 5, 0, "Settings: lock and text size")
        if (prefs.paired) popup.menu.add(0, 6, 1, "Refresh this tab")
        popup.menu.add(0, 1, 2, "Pair again (scan QR)")
        if (prefs.paired) popup.menu.add(0, 7, 3, "Pair wmux (scan its QR)")
        popup.menu.add(0, 2, 4, "Battery: keep running")
        popup.menu.add(0, 3, 5, "Notification settings")
        if (prefs.lockEnabled) popup.menu.add(0, 8, 6, "Lock now")
        if (prefs.host != null) popup.menu.add(0, 4, 7, "Forget this laptop")
        popup.setOnMenuItemClickListener {
            when (it.itemId) {
                1 -> scan()
                2 -> askBatteryExemption(force = true)
                3 -> startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
                4 -> forget()
                5 -> settings()
                6 -> refreshTab()
                7 -> scanWmuxPairing()
                8 -> lockNow()
            }
            true
        }
        popup.show()
    }

    private fun refreshTab() {
        when (tabs.getOrNull(current)) {
            inbox -> inbox.reload()
            wmux -> wmux.load(null)
            else -> { tabs.getOrNull(current)?.hidden(); tabs.getOrNull(current)?.shown() }
        }
    }

    fun setStatus(text: String) { status.text = text }

    fun refreshStatus() {
        val host = prefs.host
        status.text = when {
            host == null -> "Not paired"
            !prefs.paired -> "Pairing with ${host.substringBefore('.')}"
            prefs.lastOkAt == 0L -> "Paired with ${host.substringBefore('.')} · connecting"
            else -> {
                val mins = (System.currentTimeMillis() - prefs.lastOkAt) / 60_000
                val seen = if (mins < 2) "connected" else "last reached $mins min ago"
                "Paired with ${host.substringBefore('.')} · $seen"
            }
        }
    }

    private fun showHome() {
        if (prefs.paired && prefs.base != null) {
            // Inbox first, and the app opens on it (Abhi, Dec 9 2026: "In the app make Inbox the first tab").
            if (tabs.isEmpty()) tabs.addAll(listOf(inbox, cos, workers, wmux))
            tabBar.visibility = View.VISIBLE
            if (setupShown || current < 0) {
                setupShown = false
                current = -1
                select(TAB_INBOX)
            } else {
                tabs[current].shown()
            }
        } else {
            showSetup()
        }
        refreshStatus()
    }

    fun select(n: Int) {
        if (tabs.isEmpty()) return
        if (n == current) { tabs[n].shown(); return }
        if (current >= 0) tabs[current].hidden()
        current = n
        content.removeAllViews()
        (tabs[n].view.parent as? ViewGroup)?.removeView(tabs[n].view)
        content.addView(tabs[n].view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        val pal = Palette(this)
        tabButtons.forEachIndexed { i, b ->
            b.setTextColor(if (i == n) pal.accent else pal.muted)
            b.setTypeface(null, if (i == n) Typeface.BOLD else Typeface.NORMAL)
        }
        tabs[n].shown()
    }

    private fun showSetup(message: String = "") {
        if (current >= 0) tabs[current].hidden()
        current = -1
        setupShown = true
        tabBar.visibility = View.GONE
        content.removeAllViews()
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(32), dp(24), dp(24))
        }
        box.addView(TextView(this).apply {
            text = "Pair this phone with the laptop"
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

    // --- links -----------------------------------------------------------------------------------------------------

    /** Any link tapped in the app: the viewer for laptop files, the phone browser for web pages, else nothing. */
    fun openLink(url: String) = Opener.open(this, api, prefs, url)

    // --- settings ------------------------------------------------------------------------------------------------

    private fun settings() {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(22), dp(12), dp(22), 0) }
        val lock = Switch(this).apply {
            text = "App lock (fingerprint, face or PIN)"
            textSize = 16f
            isChecked = prefs.lockEnabled
        }
        box.addView(lock)
        box.addView(TextView(this).apply { text = "Ask again after this long in the background:"; setPadding(0, dp(14), 0, dp(4)) })
        val choices = listOf(0 to "Every time", 1 to "1 minute", 5 to "5 minutes", 15 to "15 minutes", 60 to "1 hour")
        val group = RadioGroup(this)
        choices.forEachIndexed { i, (min, label) ->
            group.addView(RadioButton(this).apply { id = 100 + i; text = label; isChecked = prefs.lockTimeoutMin == min })
        }
        box.addView(group)
        val sizeLabel = TextView(this).apply { text = "Text size: ${prefs.textPercent}%"; setPadding(0, dp(14), 0, dp(4)) }
        box.addView(sizeLabel)
        val seek = SeekBar(this).apply {
            max = 130
            progress = prefs.textPercent - 70
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar, p: Int, fromUser: Boolean) { sizeLabel.text = "Text size: ${p + 70}%" }
                override fun onStartTrackingTouch(s: SeekBar) {}
                override fun onStopTrackingTouch(s: SeekBar) {}
            })
        }
        box.addView(seek)
        box.addView(TextView(this).apply {
            text = if (deviceSecure()) "With the lock on, notifications say only that something needs you; open the app to read it."
                else "Lock unavailable: this phone has no screen lock. Set a PIN, pattern or fingerprint in Android settings first."
            textSize = 13f
            alpha = 0.7f
            setPadding(0, dp(12), 0, 0)
        })
        track(AlertDialog.Builder(this)
            .setTitle("Settings")
            .setView(box)
            .setPositiveButton("Save") { _, _ ->
                val picked = group.checkedRadioButtonId - 100
                val save = {
                    prefs.lockEnabled = lock.isChecked
                    if (picked in choices.indices) prefs.lockTimeoutMin = choices[picked].first
                    prefs.textPercent = seek.progress + 70
                    applyRecents()
                    tabs.forEach { it.textSizeChanged() }
                }
                val weaker = prefs.lockEnabled && (!lock.isChecked ||
                    (picked in choices.indices && choices[picked].first > prefs.lockTimeoutMin))
                // Turning the lock off, or making it ask less often, needs the same unlock as the lock itself.
                if (weaker) confirmIdentity("Change the app lock", save) else save()
            }
            .setNegativeButton("Cancel", null)
            .show())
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

    private fun scanner() = GmsBarcodeScanning.getClient(this,
        GmsBarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build())

    private fun scan() {
        scanner().startScan()
            .addOnSuccessListener { code -> if (!accept(PairLink.parse(code.rawValue))) showSetup("That QR code is not an inbox pairing code.") }
            .addOnFailureListener { showSetup("The scanner did not start (${it.javaClass.simpleName}). Try again in a minute.") }
    }

    /** wmux's own pairing QR code (wmux Settings, Remote, Pair a device): opened in the wmux tab, same laptop only. */
    fun scanWmuxPairing() {
        if (!prefs.paired) return
        scanner().startScan()
            .addOnSuccessListener { code ->
                val raw = code.rawValue ?: ""
                select(TAB_WMUX)
                wmux.load(raw)
                Toast.makeText(this, "Name this device Pixel on the wmux page, then tap Pair.", Toast.LENGTH_LONG).show()
            }
            .addOnFailureListener { Toast.makeText(this, "The scanner did not start.", Toast.LENGTH_SHORT).show() }
    }

    private fun handleLink(intent: Intent?): Boolean {
        val data = intent?.data ?: return false
        if (intent.action != Intent.ACTION_VIEW) return false
        val link = PairLink.parse(data.toString())
        if (link == null) return false   // any other app can send a VIEW link: ignore what is not a pairing link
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
            track(AlertDialog.Builder(this)
                .setTitle("Already paired")
                .setMessage("This app is paired with ${current}. To pair with ${link.host} instead, open the menu and " +
                    "pick Forget this laptop first.")
                .setPositiveButton("OK", null)
                .show())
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
                track(AlertDialog.Builder(this)
                    .setTitle("Pair with this laptop?")
                    .setMessage("${link.host}\n\nCode ${link.shownCode}. Check it matches the code on the laptop.")
                    .setPositiveButton("Continue") { _, _ ->
                        if (!prefs.paired) {
                            prefs.host = link.host
                            prefs.port = link.port
                            prefs.lastEventId = -1
                            prefs.lastOkAt = 0
                        }
                        showPairPage(link.pairUrl)
                        refreshStatus()
                    }
                    .setNegativeButton("Cancel") { _, _ -> showHome() }
                    .show())
            }
        }.start()
        return true
    }

    /** The pairing form in the Inbox tab's view, before the other tabs exist. */
    private fun showPairPage(url: String) {
        if (current >= 0) tabs[current].hidden()
        current = -1
        setupShown = true
        tabBar.visibility = View.GONE
        content.removeAllViews()
        (inbox.view.parent as? ViewGroup)?.removeView(inbox.view)
        content.addView(inbox.view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        inbox.load(url)
    }

    fun pairedNow() {
        CookieManager.getInstance().flush()
        if (prefs.paired) return
        prefs.paired = true
        InboxWatchService.start(this)
        askBatteryExemption(force = false)
        refreshStatus()
        showHome()
    }

    private fun forget() {
        track(AlertDialog.Builder(this)
            .setTitle("Forget this laptop?")
            .setMessage("The app stops watching the inbox and drops its pairing, the wmux tab's pairing included. To " +
                "pair again, scan a new QR code from the laptop. On the laptop, also run: inbox_server.py revoke Pixel")
            .setPositiveButton("Forget") { _, _ ->
                InboxWatchService.stop(this)
                prefs.paired = false
                prefs.host = null
                prefs.lastEventId = -1
                prefs.lastOkAt = 0
                CookieManager.getInstance().removeAllCookies { CookieManager.getInstance().flush() }
                android.webkit.WebView(this).apply { clearCache(true); destroy() }
                android.webkit.WebStorage.getInstance().deleteAllData()
                inbox.destroy()
                wmux.destroy()
                showSetup()
                refreshStatus()
            }
            .setNegativeButton("Cancel", null)
            .show())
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

    companion object {
        const val EXTRA_OPEN_INBOX = "open_inbox"
        const val TAB_INBOX = 0
        const val TAB_WMUX = 3
    }
}
