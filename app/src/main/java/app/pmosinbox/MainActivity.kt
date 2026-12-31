package app.pmosinbox

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.Menu
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Toast
import com.google.android.gms.common.moduleinstall.ModuleInstall
import com.google.android.gms.common.moduleinstall.ModuleInstallRequest
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.navigation.NavigationBarView
import com.google.android.material.navigationrail.NavigationRailView
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning

/**
 * Switchboard (PM OS Remote up to 1.1): the phone and tablet console for PM OS. Five tabs: Inbox (the asks waiting
 * on you, as native cards), Nudges (1.9.0: the backlog run of the nudge rules, Wrong marks and the labels ask), CoS (native chat), Workers (every wmux tab, live, and a button to start a new worker),
 * and wmux (the laptop's wmux console with a phone-keyboard compose bar). A bottom navigation bar on the phone; a
 * navigation rail and list-and-detail panes on the tablet. The app lock covers everything.
 *
 * Pairing: scan the QR code that `inbox_server.py pair` prints on the laptop (or open its one-time link), check the
 * code matches, tap Pair. The app pairs natively and keeps the cookie in its own storage, never in a WebView. The
 * wmux tab pairs from wmux's own QR code, or from a link the laptop hands over (WmuxPair).
 */
class MainActivity : LockedActivity() {

    lateinit var api: Api
    private lateinit var content: FrameLayout
    /** 1.8.3 (rt-7b29b5cd6c1b): every snackbar shows in this layer over the tabs, so it swipes away, and sits above the
     *  reply box on screen, never over it. */
    private lateinit var snackLayer: SnackLayer
    /** The reply boxes built (Composer, and the wmux tab's own), so a snackbar can sit above the one on screen. */
    private val boxes = java.util.WeakHashMap<View, Boolean>()
    private lateinit var status: TextView
    private lateinit var header: View
    private lateinit var headerMark: View
    private lateinit var headerName: android.widget.TextView
    private lateinit var nav: NavigationBarView
    private val tabs = mutableListOf<Tab>()
    private var current = -1
    private var reopen = TAB_INBOX       // the tab to come back to when Android redraws the app (dark at sunset, a new text size)
    private var pendingIntent: Intent? = null
    private var setupShown = false

    // Attach an image (rt-b7265fdc4a3d): the system photo picker (no storage permission) or the camera app (no
    // camera permission: the camera app takes the photo and writes it to a FileProvider file the app reads once).
    private var attachTo: Attachments? = null
    private var cameraFile: java.io.File? = null
    /** rt-001308af7ada: the composer key a camera request was for, saved across a process death with the file path, and
     *  a photo that came back before its composer was rebuilt (the lock was still showing). */
    private var cameraKey: String? = null
    private var orphanShot: Pair<String, java.io.File>? = null
    private val composers = mutableListOf<java.lang.ref.WeakReference<Attachments>>()
    private val picker = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.PickMultipleVisualMedia(Attachments.MAX)) { uris ->
        val to = attachTo
        attachTo = null
        if (uris.isNotEmpty() && to != null) to.addAll(uris)
    }
    private val camera = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.TakePicture()) { ok ->
        val to = attachTo
        val file = cameraFile
        val key = cameraKey
        attachTo = null
        cameraFile = null
        cameraKey = null
        when {
            !ok || file == null || file.length() == 0L -> file?.delete()
            to != null -> to.add(androidx.core.content.FileProvider.getUriForFile(this, "$packageName.camera", file)) { file.delete() }
            // Android killed the app while the camera was open: the composer comes back when its tab is rebuilt.
            key != null -> { orphanShot = key to file; composers.mapNotNull { it.get() }.forEach { adopt(it) } }
            else -> { file.delete(); snack(window.decorView, "The photo was lost when Android closed the app. Take it again.") }
        }
    }

    /** Every composer registers here once built; one whose key matches a photo taken before a process death gets it. */
    fun adopt(a: Attachments) {
        if (composers.none { it.get() === a }) {
            composers.removeAll { it.get() == null }
            composers.add(java.lang.ref.WeakReference(a))
        }
        val (key, file) = orphanShot ?: return
        if (a.key != key) return
        orphanShot = null
        a.add(androidx.core.content.FileProvider.getUriForFile(this, "$packageName.camera", file)) { file.delete() }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        cameraFile?.let { outState.putString(STATE_CAMERA_FILE, it.path) }
        (attachTo?.key ?: cameraKey)?.let { outState.putString(STATE_CAMERA_KEY, it) }
        outState.putBoolean(STATE_MIC_RATIONALE, micRationaleBefore)
        outState.putBoolean(STATE_SMS_RATIONALE, smsRationaleBefore)
        if (isChangingConfigurations && current >= 0) outState.putInt(STATE_TAB, current)   // a fresh start opens Today
        // A tapped alert outlives a redraw, on its page or still behind the lock. Only to be opened: a Later or Choose is not.
        (pendingIntent?.let { alertIn(it) } ?: alerts.showing?.takeIf { isChangingConfigurations } ?: savedAlert)?.let { AlertScreen.put(outState, it) }
    }

    fun pickImage(to: Attachments) {
        attachTo = to
        keepDialogsWhileAway()
        try {
            picker.launch(androidx.activity.result.PickVisualMediaRequest(
                androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia.ImageOnly))
        } catch (e: Exception) {
            attachTo = null
            keepDialogsWhileAway(false)
            snack(window.decorView, "No photo picker on this device.")
        }
    }

    fun takePhoto(to: Attachments) {
        val dir = java.io.File(cacheDir, "camera").apply { mkdirs() }
        val file = java.io.File(dir, "shot-${System.currentTimeMillis()}.jpg")
        attachTo = to
        cameraFile = file
        cameraKey = to.key
        keepDialogsWhileAway()
        try {
            camera.launch(androidx.core.content.FileProvider.getUriForFile(this, "$packageName.camera", file))
        } catch (e: Exception) {
            attachTo = null
            cameraFile = null
            cameraKey = null
            file.delete()
            keepDialogsWhileAway(false)
            snack(window.decorView, "No camera app on this device.")
        }
    }

    /** Dictation into any composer (rt-001308af7ada), one at a time. */
    val dictation by lazy { Dictation(this) }

    /** Read aloud in chats (1.9.x, rt-2b6ac204e34d): the phone's own text-to-speech, stopped when the app locks. */
    val readAloud by lazy { ReadAloud(this) }

    override fun onLocked() { dictation.stop(); readAloud.stop() }

    fun micAllowed(): Boolean = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private var micThen: (() -> Unit)? = null
    /** The rationale before the last mic prompt: with the one after, it tells a final refusal from a dismissed prompt. */
    private var micRationaleBefore = false

    /** RECORD_AUDIO, asked at the first tap on a mic and every tap after while it is off: Android decides whether it
     *  can still prompt (an "Only this time" grant that expired, a dismissed prompt). Only when it answers no without
     *  asking ("don't ask again") does the app offer Settings; a refusal is said plainly and never crashes. */
    fun askMic(then: () -> Unit) {
        micThen = then
        micRationaleBefore = shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)
        if (micRationaleBefore && prefs.micDeniedForGood) prefs.micDeniedForGood = false   // Android will ask again
        keepDialogsWhileAway()   // the new-worker sheet stays open behind Android's prompt
        requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_MIC)
    }

    private fun micSettings() {
        if (isFinishing || isDestroyed) return
        track(MaterialAlertDialogBuilder(this)
                .setTitle(DictationLogic.SETTINGS_TITLE)
                .setMessage(DictationLogic.SETTINGS_BODY)
                .setPositiveButton("Open settings") { _, _ ->
                    try {
                        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
                    } catch (e: Exception) { }
                }
                .setNegativeButton("Cancel", null)
                .show())
    }

    private var smsThen: ((Boolean) -> Unit)? = null
    private var smsRationaleBefore = false

    /** READ_SMS, asked only from the Nudges tab's Texts card, on his tap (rt-28475dbb799d). When Android refuses
     *  without asking (denied for good, or a restricted setting on a sideloaded app), App info is the way. */
    fun askSms(then: (Boolean) -> Unit) {
        smsThen = then
        smsRationaleBefore = shouldShowRequestPermissionRationale(Manifest.permission.READ_SMS)
        keepDialogsWhileAway()
        requestPermissions(arrayOf(Manifest.permission.READ_SMS), REQ_SMS)
    }

    fun openAppInfo() {
        try {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        } catch (e: Exception) { }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        boxNext(false)
        if (requestCode == REQ_SMS) {
            keepDialogsWhileAway(false)
            val then = smsThen
            smsThen = null
            val granted = grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED
            if (granted) SmsReader.moment(this, now = true)
            else if (SmsRules.settingsNext(false, smsRationaleBefore, shouldShowRequestPermissionRationale(Manifest.permission.READ_SMS))) {
                if (!isFinishing && !isDestroyed) track(MaterialAlertDialogBuilder(this)
                    .setTitle(SmsRules.ASK_TITLE)
                    .setMessage(SmsRules.ASK_SETTINGS)
                    .setPositiveButton("Open App info") { _, _ -> openAppInfo() }
                    .setNegativeButton("Cancel", null)
                    .show())
            }
            then?.invoke(granted)
            return
        }
        if (requestCode != REQ_MIC) return
        keepDialogsWhileAway(false)
        val then = micThen
        micThen = null
        val granted = grantResults.firstOrNull()?.let { it == PackageManager.PERMISSION_GRANTED }
        val after = shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)
        val forGood = prefs.micDeniedForGood
        val asked = DictationLogic.afterAsk(granted, micRationaleBefore, after, forGood)
        val next = DictationLogic.deniedForGoodAfter(asked, after, forGood)
        if (next != forGood) prefs.micDeniedForGood = next
        when (asked) {
            DictationLogic.Asked.GRANTED -> then?.invoke()
            DictationLogic.Asked.SETTINGS -> micSettings()
            DictationLogic.Asked.DENIED -> snack(window.decorView, DictationLogic.PERMISSION)
        }
    }

    /** 1.8.4 (rt-24fa529a1991): what waits on the phone while the laptop cannot be reached. */
    val outbox: Outbox by lazy { Outbox.get(this) }
    /** The tabs' outbox listeners live with this screen, never on the process-wide queue, so a closed or recreated
     *  screen is never kept alive by it (code review). */
    private val outboxTabs = mutableListOf<() -> Unit>()
    fun onOutbox(l: () -> Unit) { outboxTabs.add(l) }
    private val outboxChanged: () -> Unit = {
        if (!isFinishing && !isDestroyed) {
            if (::status.isInitialized) refreshStatus()
            outboxTabs.toList().forEach { it() }
        }
    }

    private val inboxLazy = lazy { InboxTab(this) }
    private val inbox by inboxLazy
    /** 2.0.0: the Today page, in the Inbox's place while New Today page is on. Only the one in use is ever made. */
    private val todayLazy = lazy { TodayTab(this) }
    private val today by todayLazy
    private val first: Tab get() = if (showsToday) today else inbox
    /** The laptop has no Today page (switched off there, or older): the 1.9.4 Inbox stands in, so he can still answer. Taken
     *  from Prefs.noToday as home opens, and not while he is on it. */
    private var noToday = false
    private var noTodayAt = 0L      // when the laptop last said so, 0 since the app started
    private var askingToday = false
    val showsToday get() = prefs.todayPage && !noToday

    /** 2.0.0 (rt-8bc4d183cd7d): what a tapped notification opens. The rest is what it needs from the first tab. */
    val alerts by lazy { AlertScreen(this) }
    /** One on screen, or still waiting for the lock, when Android redrew the app. */
    private var savedAlert: Alert? = null
    fun seekCard(a: Alert): AlertTap.Found = when (val tab = tabs.getOrNull(TAB_INBOX)) {
        is TodayTab -> tab.seek(a)
        is InboxTab -> tab.seek(a)
        else -> AlertTap.Found.UNKNOWN
    }
    fun openCard(item: TodayItem) = today.openItem(item)
    fun askList() { if (tabs.getOrNull(TAB_INBOX) is TodayTab) today.ask() else inbox.reload() }
    fun overlay(page: View) = content.addView(page, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    /** A time on the phone's clock, with the day when it is not today. */
    fun clockText(at: Long): String = android.text.format.DateUtils.formatDateTime(this, at, android.text.format.DateUtils.FORMAT_SHOW_TIME or
        (if (android.text.format.DateUtils.isToday(at)) 0 else android.text.format.DateUtils.FORMAT_SHOW_DATE or android.text.format.DateUtils.FORMAT_ABBREV_ALL))

    fun todayGone() {
        if (isDestroyed || !showsToday) return
        noToday = true
        prefs.noToday = true
        noTodayAt = android.os.SystemClock.elapsedRealtime()
        if (tabs.isNotEmpty() && !isLocked) showHome()      // locked: showHome runs when it opens
    }

    /** Asks quietly whether the laptop has a Today page by now. When it does, home opens on it the next time. A version it
     *  never has, so this doesn't count as him looking at the list. */
    private fun askForToday() {
        val cookie = prefs.inboxCookie
        if (askingToday || cookie == null || Api.preview != null) return
        askingToday = true
        Thread({
            var none = false
            val there = try { api.getJson("${TodayApi.FEED}&v=count", timeoutS = 60); true }
                catch (e: Exception) { none = e is Api.Failed && e.code == 404; false }
            runOnUiThread {
                askingToday = false
                if (none) noTodayAt = android.os.SystemClock.elapsedRealtime()
                if (there && prefs.paired && prefs.inboxCookie == cookie) prefs.noToday = false
            }
        }, "ask-today").start()
    }
    /** 1.9.0 (nudges task 9, rt-24f8c2241fca): the Nudges tab, Backlog only. */
    private val nudges by lazy { NudgesTab(this) }
    private val cos by lazy { CosTab(this) }
    private val workers by lazy { WorkersTab(this) }
    private val wmux by lazy { WmuxTab(this) }
    /** 2.0.0 (rt-b3aebf1cc019): the list, the chat and the modes, fetched while the app lock is up. */
    private val firstScreen by lazy { FirstScreen(this) }

    override fun onStart() {
        super.onStart()
        FirstScreen.mark(window.decorView, "start locked=$isLocked")
        firstScreen.ask(isLocked, showsToday, current == TAB_COS) { drawFirst() }
        // The page is built while the lock is up, empty and in no window: its saved list is read only once it shows.
        if (isLocked && prefs.paired && showsToday && Api.preview == null)
            window.decorView.post { if (isLocked && !isDestroyed && prefs.paired) todayLazy.value }
    }

    fun fetchedToday(): String? = firstScreen.tag()

    /** Never while the lock is up: the answer waits in memory until onUnlockedContent. */
    private fun drawFirst() {
        if (!prefs.paired) { firstScreen.drop(); return }
        if (isLocked || !started || tabs.isEmpty()) return
        val got = firstScreen.take() ?: return
        got.json.optJSONObject("modes")?.let { ModesUi.keep(prefs, it) }
        got.json.optJSONObject("today")?.let { if (showsToday) today.offer(it, got.asked, got.at) }
        got.json.optJSONObject("inbox")?.let { if (!showsToday) inbox.offer(it, got.asked, got.at) }
        got.json.optJSONObject("cos")?.let { cos.offer(it, got.asked) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        onBackPressedDispatcher.addCallback(this, backInTab)
        api = Api(prefs)
        noToday = prefs.noToday
        Api.onReached = reachedHook   // 1.5.2: any answer from the laptop clears "can't reach the laptop" at once
        CookieMove.migrate(prefs)   // 1.1 kept the inbox cookie in the WebView store: move it, no re-pair
        InboxWatchService.ensureChannels(this)
        // A photo left from a camera request the app never got back (the app was closed meanwhile): delete it. A request
        // still open across a process death keeps its file, and its result is handed to the composer (rt-001308af7ada).
        micRationaleBefore = savedInstanceState?.getBoolean(STATE_MIC_RATIONALE) ?: false
        smsRationaleBefore = savedInstanceState?.getBoolean(STATE_SMS_RATIONALE) ?: false
        reopen = savedInstanceState?.getInt(STATE_TAB, TAB_INBOX) ?: TAB_INBOX
        val shot = savedInstanceState?.getString(STATE_CAMERA_FILE)
        if (shot != null) {
            cameraFile = java.io.File(shot)
            cameraKey = savedInstanceState.getString(STATE_CAMERA_KEY)
        }
        java.io.File(cacheDir, "camera").listFiles()?.forEach { if (it.path != shot) it.delete() }
        Share.cleanup(this)   // 1.5.4: shared files and handed-off PDFs older than an hour
        buildShell()
        outbox.listen(outboxChanged)
        preloadScanner()
        // A recreated activity (a theme or font change) must not replay the intent it was first started with.
        if (savedInstanceState == null) pendingIntent = NotificationPick.arrived(this, intent)
        else savedAlert = AlertScreen.of(savedInstanceState)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        pendingIntent = NotificationPick.arrived(this, intent)
        // onNewIntent runs before onStart: back from the background the lock check has not run yet, so the intent
        // waits for onUnlockedContent.
        if (started && !isLocked) consumeIntent()
    }

    override fun onUnlockedContent() {
        if (Api.preview == null) askNotificationPermission()
        if (prefs.paired && Api.preview == null) InboxWatchService.start(this)
        if (prefs.paired) PhoneFeed.moment(this, FeedRules.Moment.OPEN)   // 1.7: what waits rides the app open
        if (prefs.paired) SmsReader.moment(this)   // texts, read only, once allowed (rt-28475dbb799d)
        publishShortcuts()
        val again = savedAlert
        savedAlert = null
        if (!consumeIntent()) { showHome(); if (again != null && prefs.paired) alerts.open(again) }
        FirstScreen.mark(window.decorView, "unlocked")
        drawFirst()
        refreshStatus()
        startNetworkWatch()
        if (prefs.paired) outbox.kick()   // 1.8.4: anything held tries again on open
        runSettingsStep()   // 1.9.0: a Settings step that came back while this screen was locked
    }

    private val reachedHook: () -> Unit = {
        InboxWatchService.appReached(applicationContext)
        Outbox.get(applicationContext).kick()   // 1.8.4: the laptop answered, so what is held goes now, in order
        runOnUiThread { if (!isFinishing) refreshStatus() }
    }

    // rt-001308af7ada: the header redraws every 30 s while the app is on screen, so "connected" never lingers through
    // an outage (it used to redraw only after a successful answer, on start, or on pairing).
    private val statusTick = object : Runnable {
        override fun run() {
            if (::status.isInitialized) refreshStatus()
            window.decorView.postDelayed(this, 30_000)
        }
    }

    override fun onResume() {
        Composer.reread()
        super.onResume()
        window.decorView.removeCallbacks(statusTick)
        window.decorView.postDelayed(statusTick, 30_000)
        // Back from Settings with the microphone allowed: a later refusal starts over, never a stale "for good".
        if (prefs.micDeniedForGood && micAllowed()) prefs.micDeniedForGood = false
        // 1.5.6: the Inbox badge follows the watch service's count while another tab is open.
        InboxWatchService.onWaiting = { n -> runOnUiThread { if (showsToday && tabs.isNotEmpty()) today.recount(n) else if (current != TAB_INBOX) setBadge(TAB_INBOX, n) } }
    }

    override fun onPause() {
        InboxWatchService.onWaiting = null
        window.decorView.removeCallbacks(statusTick)
        dictation.stop()   // leaving the screen ends a dictation; the words stay in the box (a recording is transcribed)
        super.onPause()
    }

    override fun onStop() {
        readAloud.stop()   // leaving the screen (Home, another app, the power button) ends a read: review, rt-2b6ac204e34d
        if (current >= 0) tabs[current].hidden()
        firstScreen.drop()
        stopNetworkWatch()
        super.onStop()
    }

    // 1.5.2: a phone network change (Wi-Fi to 5G, or back) can leave a held request hanging on the old connection. The
    // open feed asks again at once when a real network (never the Tailscale VPN, which stays the default network
    // across the change) comes or goes, so the chat keeps streaming (the owner, Dec 10 2026).
    private var netCallback: ConnectivityManager.NetworkCallback? = null
    @Volatile private var netWatchSince = 0L
    // rt-3394c3667ffb: a network that went leaves nothing to reconnect over; the feed waits for one on its own.
    private val reconnectSoon = Runnable { if (started && !isLocked && NetState.get(this).online()) reconnectFeed() }

    private fun networkChanged() {
        if (System.currentTimeMillis() - netWatchSince < 2_000) return   // the first callbacks list what is already up
        runOnUiThread {
            window.decorView.removeCallbacks(reconnectSoon)
            window.decorView.postDelayed(reconnectSoon, 1_500)   // one reconnect for a burst of changes
        }
    }

    // rt-3394c3667ffb, code review: onAvailable often comes before Android validates the network, when reconnectSoon
    // still sees no network and skips. A held read left on a dead connection then waited for StreamWatch (70 s). Now the
    // moment the phone counts as online again, the open feed asks again too.
    @Volatile private var wasOnline = true
    private val onNet: () -> Unit = {
        val on = NetState.get(this).online()
        if (on && !wasOnline) networkChanged()
        wasOnline = on
    }

    private fun startNetworkWatch() {
        if (netCallback != null || Api.preview != null) return
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = networkChanged()
            override fun onLost(network: Network) = networkChanged()
        }
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        try {
            netWatchSince = System.currentTimeMillis()
            getSystemService(ConnectivityManager::class.java).registerNetworkCallback(request, cb)
            netCallback = cb
            // Only once registered, so onStop always takes it off again (code review: never keep a closed screen).
            wasOnline = NetState.get(this).online()
            NetState.get(this).listen(onNet)
        } catch (e: Exception) {
            netCallback = null
        }
    }

    private fun stopNetworkWatch() {
        NetState.get(this).unlisten(onNet)
        netCallback?.let { try { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(it) } catch (e: Exception) { } }
        netCallback = null
        window.decorView.removeCallbacks(reconnectSoon)
    }

    /** The open feed starts a fresh request (the wmux tab is a web page and reconnects on its own). */
    private fun reconnectFeed() {
        when (val tab = tabs.getOrNull(current)) {
            null, wmux -> {}
            is TodayTab -> tab.reload()
            is TodayTab.FaceTab -> tab.reconnect()
            is InboxTab -> tab.reload()
            else -> tab.reconnect()
        }
    }

    override fun onDestroy() {
        if (Api.onReached === reachedHook) Api.onReached = null   // never keep a closed screen alive (code review)
        outbox.unlisten(outboxChanged)
        dictation.cancel()   // a closing screen sends nothing to the laptop
        readAloud.shutdown()
        if (inboxLazy.isInitialized()) inbox.destroy()
        if (todayLazy.isInitialized()) today.destroy()
        wmux.destroy()
        super.onDestroy()
    }

    /** Back goes back inside the open tab first (a question page, a worker chat, a wmux page). Target SDK 36 routes
     *  Back through the dispatcher, so the old onBackPressed override never ran and Back left the app. */
    private val backInTab = object : androidx.activity.OnBackPressedCallback(true) {
        override fun handleOnBackPressed() {
            if (alerts.back()) return
            val handled = when (val tab = tabs.getOrNull(current)) {
                is TodayTab -> tab.back()
                is TodayTab.FaceTab -> tab.back()
                is InboxTab -> tab.back()
                nudges -> nudges.back()
                workers -> workers.back()
                wmux -> wmux.back()
                else -> false
            }
            if (handled) alerts.closed()
            // A screen opened from More goes back to Today. Back on a place in the bar leaves the app.
            if (!handled && current >= 0 && BarPlan.lit(current, showsToday) == BarPlan.MORE) select(TAB_INBOX)
            else if (!handled) {
                isEnabled = false
                leavingByBack()
                onBackPressedDispatcher.onBackPressed()
                isEnabled = true
            }
        }
    }

    /** The alert a notification tap is about. Only the app's own taps carry one: see the nonce in consumeIntent. */
    private fun alertIn(i: Intent): Alert? =
        if (i.getBooleanExtra(EXTRA_OPEN_INBOX, false) && i.getStringExtra(EXTRA_NONCE) == prefs.notifyNonce) AlertScreen.of(i) else null

    /** A pairing link, a wmux pairing the laptop handed over, or a tap on a notification. True when it showed something. */
    private fun consumeIntent(): Boolean {
        val i = pendingIntent ?: return false
        pendingIntent = null
        if (i.getBooleanExtra(EXTRA_WMUX_PAIR, false)) {
            val link = WmuxPair.take()
            if (link != null && prefs.paired && WmuxPair.validLink(link, prefs.host)) {
                showHome()
                select(TAB_WMUX)
                wmux.pairHandedOver(link, WmuxPair.deviceName(this))
                return true
            }
            return false
        }
        if (handleLink(i)) return true
        if (shareOrShortcut(i)) return true
        if (i.getBooleanExtra(EXTRA_OPEN_HELD, false) && prefs.paired && i.getStringExtra(EXTRA_NONCE) == prefs.notifyNonce) {
            showHome()
            OutboxSheet(this).show()
            return true
        }
        if (i.getBooleanExtra(EXTRA_OPEN_INBOX, false) && prefs.paired) {
            alerts.drop()   // an older alert's page goes first, whatever this one does
            showHome()
            select(TAB_INBOX)
            // From the ongoing notification (1.4): open one question, or Later 3h / Choose on it. This runs only here,
            // after the lock, and acts on the live list with the in-app Undo.
            // Only the app's own notification taps act on a question (rt-001308af7ada): another app can start this
            // exported activity with these extras, but it cannot know the per-install nonce. Without it, the Inbox opens.
            val ours = i.getStringExtra(EXTRA_NONCE) == prefs.notifyNonce
            val key = if (ours) i.getStringExtra(EXTRA_INBOX_KEY).orEmpty() else ""
            val tab = tabs[TAB_INBOX]
            val alert = alertIn(i)
            if (alert != null && (i.getStringExtra(EXTRA_INBOX_ACTION) ?: "open") == "open") { alerts.open(alert); return true }
            if (tab is TodayTab) { if (key.isNotBlank()) tab.fromNotification(NotificationPick.of(i)) else tab.reload() }
            else if (key.isNotBlank()) inbox.fromNotification(NotificationPick.of(i)) else inbox.reload()
            return true
        }
        return false
    }

    /** 1.9.x (rt-2b6ac204e34d): a share from another app, or a launcher shortcut. Runs only after the app lock, like
     *  every other way in. A share fills the CoS box or the New worker sheet and sends nothing on its own. */
    private fun shareOrShortcut(i: Intent): Boolean {
        val share = ShareIn.isShare(i)
        val shortcut = i.action == ShareIn.ACTION_SHORTCUT
        if (!share && !shortcut) return false
        if (!prefs.paired) {
            showHome()
            if (share) snack(window.decorView, "Pair with the laptop first, then share again.")
            return true
        }
        showHome()
        if (shortcut) {
            when (i.getStringExtra(ShareIn.EXTRA_SHORTCUT)) {
                ShareIn.SHORTCUT_COS -> { select(TAB_COS); cos.focusBox() }
                ShareIn.SHORTCUT_WORKER -> { select(TAB_WORKERS); workers.newWorkerWith("", emptyList()) }
                else -> select(TAB_INBOX)
            }
            return true
        }
        val (shared, skipped) = try { ShareIn.read(i, packageName) } catch (e: Exception) { ShareIn.Shared("", emptyList()) to 0 }
        if (shared.isEmpty) {
            snack(window.decorView, if (skipped > 0) "Switchboard takes text and images only." else "Nothing to share came through.")
            return true
        }
        ShareIn.ask(this, shared, skipped,
            toCos = { select(TAB_COS); cos.prefill(ShareIn.forCos(shared.text), shared.images) },
            toWorker = { select(TAB_WORKERS); workers.newWorkerWith(shared.text, shared.images) })
        return true
    }

    /** The launcher's long-press menu: Inbox, Message CoS, New worker (1.9.x). Only once paired; they only open a
     *  screen, so another app starting them can do no more than open the app. */
    private fun publishShortcuts() {
        try {
            val list = if (!prefs.paired) emptyList() else listOf(
                Triple(ShareIn.SHORTCUT_INBOX, "Inbox", R.drawable.ic_inbox),
                Triple(ShareIn.SHORTCUT_COS, "Message CoS", R.drawable.ic_chat),
                Triple(ShareIn.SHORTCUT_WORKER, "New worker", R.drawable.ic_add),
            ).mapIndexed { n, (id, label, icon) ->
                androidx.core.content.pm.ShortcutInfoCompat.Builder(this, id)
                    .setShortLabel(label)
                    .setIcon(androidx.core.graphics.drawable.IconCompat.createWithResource(this, icon))
                    .setRank(n)
                    .setIntent(Intent(this, MainActivity::class.java).setAction(ShareIn.ACTION_SHORTCUT)
                        .putExtra(ShareIn.EXTRA_SHORTCUT, id).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP))
                    .build()
            }
            androidx.core.content.pm.ShortcutManagerCompat.setDynamicShortcuts(this, list)
        } catch (e: Exception) { }
    }

    // --- layout --------------------------------------------------------------------------------------------------

    private fun buildShell() {
        val pal = Palette(this)
        val tablet = Ui.isTablet(this)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; background = edges }
        // 1.5.7 (rt-32c7f3a31907; Abhi, Dec 11 2026: "Theres a lot at the top and bottom here which minimizes what I
        // can view on the page itself. Cut out the extra stuff or combine into a single row"): one slim row, the name
        // and the laptop's state on one line. The wmux tab hides it and keeps only wmux's own pane bar.
        val bar = Ui.hbox(this).apply { setPadding(dp(20), 0, dp(8), 0); minimumHeight = dp(52) }
        headerMark = ImageView(this).apply { setImageResource(R.drawable.ic_brand); contentDescription = null }
        bar.addView(headerMark, LinearLayout.LayoutParams(dp(24), dp(24)).apply { marginEnd = dp(10) })
        headerName = Ui.text(this, getString(R.string.app_name), 17f, pal.ink, bold = true, maxLines = 1).apply { isAccessibilityHeading = true }
        bar.addView(headerName)
        status = Ui.text(this, "", 13f, pal.muted, maxLines = 1).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(dp(10), dp(4), 0, 0)
        }
        bar.addView(status, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        // 1.9.x (MenuPlan.HEADER_BUTTONS): Files and a gear for Settings, no menu. Refresh is a pull down, or a tap
        // on the open tab (nav's reselect).
        for (b in MenuPlan.HEADER_BUTTONS) when (b) {
            MenuPlan.FILES -> bar.addView(Ui.iconButton(this, R.drawable.ic_folder, b) { openFiles() })   // 1.5.4
            MenuPlan.SETTINGS -> bar.addView(Ui.iconButton(this, R.drawable.ic_settings, b) { settings() })
        }
        header = bar
        root.addView(bar)
        content = FrameLayout(this)
        // The snackbar layer (1.8.3, SnackLayer): over the tabs, taking only touches that start on a snackbar, so touches go
        // through to the tab under it, and a snackbar in it swipes away sideways (Abhi, Sat Dec 19 2026 ~3:05 PM MYT:
        // "I need a way to swipe away alerts in switchboard as it blocks the input box").
        snackLayer = SnackLayer(this)
        snackLayer.viewTreeObserver.addOnGlobalLayoutListener { reanchor() }
        val stage = FrameLayout(this).apply {
            setBackgroundColor(pal.bg)
            addView(content, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            addView(snackLayer, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        nav = if (tablet) NavigationRailView(this) else BottomBar(this)
        fillNav()
        nav.labelVisibilityMode = NavigationBarView.LABEL_VISIBILITY_LABELED
        nav.setOnItemSelectedListener {
            when {
                syncingNav -> true
                it.itemId == BarPlan.MORE -> { openMore(); false }   // a sheet: the bar keeps the open tab lit
                else -> { alerts.drop(); select(it.itemId); true }
            }
        }
        nav.setOnItemReselectedListener { if (it.itemId == BarPlan.MORE) openMore() else { alerts.drop(); refreshTab() } }
        nav.visibility = View.GONE
        TodayLook.nav(nav)
        if (tablet) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            (nav as NavigationRailView).menuGravity = Gravity.CENTER_VERTICAL
            row.addView(nav, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT))
            row.addView(stage, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
            root.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        } else {
            root.addView(stage, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            root.addView(nav)
        }
        root.setOnApplyWindowInsetsListener { v, insets ->
            val bars = Ui.barInsets(insets, withIme = true)
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            // 1.9.3: the nav steps aside while the keyboard is up (KeyboardNav).
            keyboardUp = KeyboardNav.keyboardUp(bars.bottom, Ui.barInsets(insets, withIme = false).bottom, dp(100))
            edges.foot = bars.bottom
            applyNav()
            Ui.consumed(insets)
        }
        setContentView(root)
    }

    /** What the bar holds now, so it is filled again only after a switch in Settings. */
    private var navIds: List<Int> = emptyList()
    private val badges = HashMap<Int, Int>()

    /** The bar's places (BarPlan): Today, Later, Handled, CoS and More, or the five tabs of 1.9.x with New Today
     *  page off. */
    private fun fillNav() {
        val ids = BarPlan.ids(showsToday)
        if (ids == navIds) return
        for (id in navIds) nav.removeBadge(id)
        navIds = ids
        syncingNav = true   // the first item added lights itself, which is not a pick
        try {
            nav.menu.clear()
            ids.forEachIndexed { n, id ->
                val (label, icon) = when (id) {
                    TAB_INBOX -> if (showsToday) "Today" to R.drawable.ic_bolt else "Inbox" to R.drawable.ic_inbox
                    TAB_LATER -> "Later" to R.drawable.ic_schedule
                    TAB_HANDLED -> "Handled" to R.drawable.ic_done_all
                    TAB_NUDGES -> "Nudges" to R.drawable.ic_nudges
                    TAB_COS -> "CoS" to R.drawable.ic_chat
                    TAB_WORKERS -> "Workers" to R.drawable.ic_workers
                    TAB_WMUX -> "wmux" to R.drawable.ic_terminal
                    else -> "More" to R.drawable.ic_more
                }
                nav.menu.add(Menu.NONE, id, n, label).setIcon(icon)
            }
        } finally { syncingNav = false }
        TodayLook.nav(nav)   // new item views, so their type again
        for ((id, count) in badges.toMap()) setBadge(id, count)
        // 1.9.x: refresh has no menu item, and TalkBack cannot pull down, so each tab offers it as an action
        // (design review). The item view carries the item's id; posted so the item views exist.
        nav.post {
            val ids = navIds - BarPlan.MORE
            val found = ids.count { id ->
                val item = nav.findViewById<View>(id) ?: return@count false
                androidx.core.view.ViewCompat.addAccessibilityAction(item, MenuPlan.REFRESH) { _, _ ->
                    if (current == id) refreshTab() else select(id)
                    true
                }
                true
            }
            if (BuildConfig.DEBUG) android.util.Log.d("Switchboard", "tab refresh actions: $found of ${ids.size}")
        }
    }

    /** More: what left the bar, then Files and Settings (Today's own top row has them too). */
    private fun openMore() {
        val places = BarPlan.MORE_TABS.map { id ->
            when (id) {
                TAB_WORKERS -> MoreSheet.Row(R.drawable.ic_workers, "Workers", "What each worker is doing, and new ones") { select(id) }
                else -> MoreSheet.Row(R.drawable.ic_terminal, "wmux", "The laptop's terminal") { select(id) }
            }
        }
        val briefings = if (!showsToday) emptyList() else listOf(MoreSheet.Row(R.drawable.ic_calendar, "Briefings", "This morning's or evening's, and the last seven days") {
            select(TAB_INBOX); today.openBriefings() })
        MoreSheet(this).show(briefings + places + MoreSheet.Row(R.drawable.ic_send, "Drafts", "Replies written for you, and what you haven't sent") { DraftsActivity.open(this) } +
            MoreSheet.Row(R.drawable.ic_folder, MenuPlan.FILES, "Notes and files on the laptop") { openFiles() } +
            MoreSheet.Row(R.drawable.ic_settings, MenuPlan.SETTINGS, "Alerts, the app lock and pairing") { settings() })
    }

    /** A count on a place in the bar. Today's is the live asks and steps, the same number the laptop shows. Later's is its rows. */
    fun setBadge(tab: Int, count: Int) {
        badges[tab] = count
        if (tab !in navIds) return
        if (count > 0) nav.getOrCreateBadge(tab).apply {
            number = count; isVisible = true; horizontalOffset = -dp(3)
            // What waits in Later asks for nothing today, so its count is quiet.
            val tone = TodayLook.tone(if (tab == TAB_LATER) TodayLogic.Tier.LATER else TodayLogic.Tier.URGENT, TodayLook.dark(this@MainActivity))
            backgroundColor = tone.head; badgeTextColor = tone.onHead
        }
        else nav.removeBadge(tab)
    }

    /** The Inbox tab's number, from the page that is in use. After a switch in Settings the other one can still be
     *  finishing a request, and its answer is dropped. */
    fun setInboxBadge(from: Tab, count: Int) { if (tabs.getOrNull(TAB_INBOX) === from) setBadge(TAB_INBOX, count) }

    /** The wmux tab's menu, opened from its own button (the header has none since 1.9.x), with its own items first
     *  and the laptop's state as the top line (1.5.7). */
    fun menu(anchor: View, extra: List<Pair<String, () -> Unit>> = emptyList(), withStatus: Boolean = false) {
        val popup = PopupMenu(this, anchor)
        track(popup)
        if (withStatus && status.text.isNotBlank()) popup.menu.add(0, 100, 0, status.text).isEnabled = false
        extra.forEachIndexed { i, (label, _) -> popup.menu.add(0, 200 + i, 0, label) }
        // 1.9.0 (MenuPlan): Files where the header is hidden, Refresh and Settings. Everything set once is in Settings,
        // and held messages show in the header ("2 held", a tap opens the list).
        val actions = mapOf(MenuPlan.FILES to { openFiles() }, MenuPlan.REFRESH to { refreshTab() },
            MenuPlan.SETTINGS to { settings() })
        val own = MenuPlan.items(prefs.paired, headerHidden = tabs.getOrNull(current)?.fullBleed == true)
        own.forEachIndexed { i, label -> popup.menu.add(0, 300 + i, 0, label) }
        popup.setOnMenuItemClickListener {
            when {
                it.itemId >= 300 -> own.getOrNull(it.itemId - 300)?.let { label -> actions[label]?.invoke() }
                it.itemId >= 200 -> extra.getOrNull(it.itemId - 200)?.second?.invoke()
            }
            true
        }
        popup.show()
    }

    /** A tap on the open tab, or wmux's Refresh: the tab asks again and shows its spinner while it does (1.9.x). */
    private fun refreshTab() {
        when (val tab = tabs.getOrNull(current)) {
            wmux -> wmux.load(null)
            else -> tab?.refresh()
        }
    }

    fun setStatus(text: String) { status.text = text }

    fun refreshStatus() {
        val host = prefs.host
        val text = when {
            host == null -> "Not paired"
            !prefs.paired -> "Pairing with ${host.substringBefore('.')}"
            prefs.lastOkAt == 0L -> "${host.substringBefore('.')} · connecting"
            else -> "${host.substringBefore('.')} · " + Reach.statusText(System.currentTimeMillis(), prefs.lastOkAt, prefs.reachFailSince)
        }
        // rt-001308af7ada: without the battery exemption Android may stop the watch, and alerts with it, after a
        // low-memory kill. Say so in the header until it is on; a tap opens the setting.
        val batteryOff = prefs.paired && Api.preview == null && !batteryExempt()
        // 1.8.4: "2 held" while sends wait on the phone; it comes first, and a tap opens the list.
        val held = if (host == null) "" else outbox.headerCount()
        status.text = when {
            held.isNotEmpty() -> "$held · $text"
            batteryOff -> "$text · alerts may stop: tap to keep running"
            else -> text
        }
        if (held.isNotEmpty()) status.setOnClickListener { openHeld() }
        else if (batteryOff) status.setOnClickListener { askBatteryExemption(force = false) }
        else { status.setOnClickListener(null); status.isClickable = false }
    }

    /** The header's count: a CoS message that didn't send opens the chat at the first one, where its buttons are. Anything else opens
     *  the Held list. */
    fun openHeld() {
        val items = outbox.all()
        val lost = items.filter { it.state == OutboxLogic.NOT_SENT }
        if (lost.isEmpty() || lost.any { it.kind != "cos" } || items.any { it.waiting }) { OutboxSheet(this).show(); return }
        select(TAB_COS)
        cos.showUnsent()
    }

    private fun batteryExempt(): Boolean = try {
        getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)
    } catch (e: Exception) { true }

    private fun showHome() {
        // Turning New Today page off and on in Settings asks the laptop again at once.
        // Back from the camera with a photo for the card he is in: Today waits for the next time (code review).
        if (prefs.noToday || attachTo == null) noToday = prefs.noToday
        if (noToday && prefs.paired && TodayLogic.askAgain(noTodayAt, android.os.SystemClock.elapsedRealtime())) askForToday()
        if (prefs.paired && prefs.base != null) {
            fillNav()
            if (tabs.isEmpty() && showsToday && (reopen == TAB_INBOX || reopen == TAB_LATER)) today.askEarly()   // before the other tabs are built
            if (tabs.isEmpty()) tabs.addAll(listOf(first, nudges, cos, workers, wmux,   // in TAB_ order
                TodayTab.FaceTab({ today }, TodayTab.Face.LATER), TodayTab.FaceTab({ today }, TodayTab.Face.HANDLED)))
            else if (tabs[TAB_INBOX] !== first) {   // New Today page was switched in Settings
                tabs[TAB_INBOX].hidden()
                tabs[TAB_INBOX] = first
                if (current == TAB_INBOX || (current >= 0 && !BarPlan.reachable(current, showsToday))) { current = -1; select(TAB_INBOX) }
                else if (current >= 0) light(current)
            }
            navWanted = true
            applyNav()
            if (setupShown || current < 0) {
                setupShown = false
                current = -1
                val at = reopen
                reopen = TAB_INBOX
                select(if (at in tabs.indices && BarPlan.reachable(at, showsToday)) at else TAB_INBOX)
            } else {
                tabs[current].shown()
            }
            // A tap on a notification that Today never got to: the Inbox standing in for it takes it (code review).
            if (!showsToday && todayLazy.isInitialized()) today.handOver()?.let { inbox.fromNotification(it) }
        } else {
            showSetup()
        }
        refreshStatus()
    }

    private var syncingNav = false
    /** The nav belongs on screen (home, not setup), and the keyboard is up (1.9.3, KeyboardNav). */
    private var navWanted = false
    private var keyboardUp = false
    val typing: Boolean get() = keyboardUp

    private fun applyNav() {
        if (!::nav.isInitialized) return
        val want = if (KeyboardNav.visible(navWanted, keyboardUp, Ui.isTablet(this)) && (!(sheet || page) || Ui.isTablet(this))) View.VISIBLE else View.GONE
        if (nav.visibility != want) nav.visibility = want
        val skin = TodayLook.skin(TodayLook.dark(this))
        edges.set(top = if (sheet) androidx.core.graphics.ColorUtils.compositeColors(TodayLook.SCRIM, skin.bg) else skin.bg,
            bottom = if (sheet) skin.sheet else if (want == View.VISIBLE) TodayLook.navGround(this) else skin.bg)
    }

    /** An item is open over the page: the tab bar steps aside, and the screen's edges take the sheet's colors. */
    fun sheetUp(on: Boolean) { if (sheet != on) { sheet = on; applyNav() } }
    /** The briefing's own page is up, with its own bar in place of the app's. */
    fun pageUp(on: Boolean) { if (page != on) { page = on; applyNav() } }
    private var page = false
    private var sheet = false
    private val edges = TodayLook.Edges()

    fun openWmux() = select(TAB_WMUX)   // from CoS, after a slash command that may open a menu (1.9.5)

    fun select(n: Int) {
        if (tabs.isEmpty() || syncingNav) return
        light(n)
        header.visibility = if (tabs[n].fullBleed) View.GONE else View.VISIBLE   // 1.5.7
        nameHeader(n)
        if (todayLazy.isInitialized()) today.leavePage()
        if (n == current) { tabs[n].shown(); alerts.at(n); return }
        if (current >= 0) tabs[current].hidden()
        current = n
        content.removeAllViews()
        (tabs[n].view.parent as? ViewGroup)?.removeView(tabs[n].view)
        content.addView(tabs[n].view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        tabs[n].shown()
        alerts.at(n)
    }

    override fun line(text: String, action: String, ms: Int, go: (() -> Unit)?, also: Also?) {
        if (go != null) snackAction(window.decorView, text, action, ms, also, go) else snack(window.decorView, text)
    }

    /** The slim row names the page, as Today, Later and Handled do. The five tabs of 1.9.x and setup keep the app's name. */
    private fun nameHeader(tab: Int) {
        val name = if (!showsToday) "" else when (tab) { TAB_COS -> "CoS"; TAB_WORKERS -> "Workers"; TAB_NUDGES -> "Nudges"; else -> "" }
        headerMark.visibility = if (name.isEmpty()) View.VISIBLE else View.GONE
        headerName.text = name.ifEmpty { getString(R.string.app_name) }
        headerName.textSize = if (name.isEmpty()) 17f else 30f
        headerName.typeface = TodayLook.face(this, if (name.isEmpty()) 600 else 700)
    }

    /** The place in the bar for a tab: its own, or More. */
    private fun light(tab: Int) {
        val at = BarPlan.lit(tab, showsToday)
        if (nav.selectedItemId == at) return
        syncingNav = true
        try { nav.selectedItemId = at } finally { syncingNav = false }
    }

    private fun showSetup(message: String = "") {
        alerts.drop()
        if (current >= 0) tabs[current].hidden()
        current = -1
        setupShown = true
        if (::header.isInitialized) { header.visibility = View.VISIBLE; nameHeader(-1) }
        navWanted = false
        applyNav()
        content.removeAllViews()
        val pal = Palette(this)
        val box = Ui.vbox(this, 28, 36)
        box.addView(ImageView(this).apply { setImageResource(R.drawable.ic_brand); contentDescription = null },
            LinearLayout.LayoutParams(dp(64), dp(64)))
        box.addView(Ui.text(this, "Pair with the laptop", 26f, pal.ink, bold = true).apply {
            setPadding(0, dp(20), 0, 0); isAccessibilityHeading = true
        })
        box.addView(Ui.text(this, "1. On the laptop, in your own PowerShell, run:\n    python system/scripts/inbox_server.py pair --label \"${WmuxPair.deviceName(this)}\"\n\n" +
            "2. Tap Scan and point the camera at the QR code it prints.\n\n" +
            "3. Check the code matches the laptop, then tap Pair.\n\nTailscale must be on, on this device.", 16f, pal.ink).apply {
            setPadding(0, dp(16), 0, dp(24)); setLineSpacing(0f, 1.2f)
        })
        if (message.isNotEmpty()) box.addView(Ui.text(this, message, 15f, pal.error).apply { setPadding(0, 0, 0, dp(16)) })
        box.addView(Ui.button(this, "Scan the QR code", "filled", R.drawable.ic_qr) { scan() },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        content.addView(Ui.column(android.widget.ScrollView(this).apply { addView(box) }, 560))
    }

    // --- links -----------------------------------------------------------------------------------------------------

    /** The Files view (1.5.4): today's notes, each workstream's latest, and search. */
    private fun openFiles() {
        if (!prefs.paired) { snack(window.decorView, "Pair the laptop first."); return }
        startActivity(Intent(this, FilesActivity::class.java))
    }

    /** Any link tapped in the app: the viewer for laptop files, the browser for web pages, else nothing. */
    fun openLink(url: String) = Opener.open(this, api, prefs, url)

    // --- settings ------------------------------------------------------------------------------------------------

    /** The Settings screen (1.9.0, SettingsActivity). A step that needs this screen (Pair again, Forget, Lock now,
     *  wmux's look) comes back as its result; text size and the lock are saved already and applied here. */
    private val settingsResult = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()) { r ->
        applyRecents()
        tabs.forEach { it.textSizeChanged() }
        refreshStatus()
        // Turning the lock on in Settings can lock this screen on return. A step that opens a dialog or the scanner
        // (they are windows of their own, over the lock's cover) waits for the unlock (code review, rt-001308af7ada).
        pendingSettings = r.data?.getStringExtra(SettingsActivity.EXTRA_ACTION)
        window.decorView.post { if (started && !isLocked) runSettingsStep() }
    }

    /** The step Settings handed back, run once this screen is unlocked. */
    private var pendingSettings: String? = null

    private fun runSettingsStep() {
        val step = pendingSettings ?: return
        pendingSettings = null
        when (step) {
            SettingsActivity.ACTION_PAIR -> scan()
            SettingsActivity.ACTION_FORGET -> forget()
            SettingsActivity.ACTION_LOCK -> lockNow()
            SettingsActivity.ACTION_WMUX -> if (prefs.paired && tabs.isNotEmpty()) { select(TAB_WMUX); wmux.openWmuxLook() }
        }
    }

    private fun settings() {
        settingsResult.launch(Intent(this, SettingsActivity::class.java))
    }

    // --- pairing -------------------------------------------------------------------------------------------------

    private fun preloadScanner() {
        try {
            val scanner = GmsBarcodeScanning.getClient(this)
            ModuleInstall.getClient(this).installModules(ModuleInstallRequest.newBuilder().addApi(scanner).build())
        } catch (e: Exception) {
            // Play services fetches the scanner on first use instead.
        }
    }

    private fun scanner() = GmsBarcodeScanning.getClient(this,
        GmsBarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build())

    /** One scan for either QR code (1.9.0: one Pair again replaces Pair again and Pair wmux): Switchboard's from
     *  `inbox_server.py pair`, or wmux's own (wmux Settings, Remote, Pair a device), opened in the wmux tab, same laptop
     *  only. Once paired, a wrong code says so and leaves the tabs as they are. */
    private fun scan() {
        scanner().startScan()
            .addOnSuccessListener { code ->
                val raw = code.rawValue
                val link = PairLink.parse(raw)
                when (MenuPlan.scanned(link != null, WmuxPair.plausible(raw), prefs.paired)) {
                    MenuPlan.Scanned.SWITCHBOARD -> accept(link)
                    MenuPlan.Scanned.WMUX -> handWmux(raw ?: "")
                    // The most common mix-up (the owner on the Tab, Dec 9 2026): wmux's QR code before Switchboard's.
                    MenuPlan.Scanned.WMUX_FIRST -> showSetup("That is wmux's pairing code. Pair Switchboard first with the code from inbox_server.py pair, then scan wmux's code from Settings, Pair again.")
                    MenuPlan.Scanned.OTHER ->
                        if (prefs.paired) Toast.makeText(this, "That QR code is not a pairing code from this laptop.", Toast.LENGTH_LONG).show()
                        else showSetup("That QR code is not an inbox pairing code.")
                }
            }
            .addOnFailureListener {
                if (prefs.paired) Toast.makeText(this, "The scanner did not start. Try again in a minute.", Toast.LENGTH_LONG).show()
                else showSetup("The scanner did not start (${it.javaClass.simpleName}). Try again in a minute.")
            }
    }

    private fun handWmux(raw: String) {
        select(TAB_WMUX)
        if (!wmux.pairHandedOver(raw, WmuxPair.deviceName(this))) {
            Toast.makeText(this, "That QR code is not this laptop's wmux pairing code.", Toast.LENGTH_LONG).show()
        }
    }

    private fun handleLink(intent: Intent?): Boolean {
        val data = intent?.data ?: return false
        if (intent.action != Intent.ACTION_VIEW) return false
        val link = PairLink.parse(data.toString()) ?: return false   // any app can send a VIEW link: ignore the rest
        return accept(link)
    }

    /**
     * Check the link, confirm the laptop and code, then pair natively. Once paired, a link to any other laptop is
     * refused until "Forget this laptop" (a hostile link or QR code can never repoint the app), and the host must
     * resolve only to Tailscale addresses. Nothing changes, and the watch keeps running, until the pairing succeeds.
     */
    private fun accept(link: PairLink?): Boolean {
        if (link == null) return false
        val now = prefs.host
        if (prefs.paired && now != null && (now != link.host || prefs.port != link.port)) {
            showHome()
            track(MaterialAlertDialogBuilder(this)
                .setTitle("Already paired")
                .setMessage("This app is paired with $now. To pair with ${link.host} instead, open Settings and pick Forget this laptop first.")
                .setPositiveButton("OK", null)
                .show())
            return true
        }
        status.text = "Checking ${link.host}…"
        Thread {
            val ok = sandboxHost(link.host) || try { tailnetOnly(java.net.InetAddress.getAllByName(link.host).map { it.address }) } catch (e: Exception) { false }
            runOnUiThread {
                if (isFinishing || isDestroyed || !started) return@runOnUiThread   // gone or behind the lock: no dialog
                if (!ok) {
                    showSetup("${link.host} is not reachable as a Tailscale address. Is Tailscale on, on this device?")
                    refreshStatus()
                    return@runOnUiThread
                }
                track(MaterialAlertDialogBuilder(this)
                    .setTitle("Pair with this laptop?")
                    .setMessage("${link.host}\n\nCode ${link.shownCode}. Check it matches the code on the laptop.")
                    .setPositiveButton("Pair") { _, _ -> pairNow(link) }
                    .setNegativeButton("Cancel") { _, _ -> showHome() }
                    .show())
            }
        }.start()
        return true
    }

    private fun pairNow(link: PairLink) {
        status.text = "Pairing with ${link.host.substringBefore('.')}…"
        Thread {
            val (cookie, why) = Api.pair(link)
            runOnUiThread {
                if (cookie == null) {
                    if (prefs.paired) {
                        showHome()
                        Toast.makeText(this, why ?: "Not paired.", Toast.LENGTH_LONG).show()
                    } else {
                        showSetup(why ?: "Not paired.")
                    }
                    refreshStatus()
                    return@runOnUiThread
                }
                if (!prefs.paired) {
                    // 1.8.4: what waits on the phone was written for the laptop it was paired with; a re-pair to the
                    // same laptop sends it, a pairing with another one never does.
                    if (prefs.host != link.host) outbox.clear()   // after Forget too: a send that failed late can put its words back
                    prefs.host = link.host
                    prefs.port = link.port
                    prefs.lastEventId = -1
                    prefs.lastOkAt = 0
                    InboxCache.clearSaved(filesDir)   // 1.8.2: a new pairing never draws another laptop's lists
                    forgetMemory(this)
                }
                prefs.inboxCookie = cookie
                if (isFinishing || isDestroyed) {   // paired, but the screen is gone: store it, show it next open
                    prefs.paired = true
                    return@runOnUiThread
                }
                pairedNow()
            }
        }.start()
    }

    /** A reply box built on this screen (Composer's init), so snackbars can keep clear of it. */
    fun register(box: Composer) = register(box.view)

    fun register(box: View) { boxes[box] = true }

    /**
     * A snackbar that never covers a reply box (1.8.3, rt-7b29b5cd6c1b; Abhi, Sat Dec 19 2026 ~2:55 PM MYT: "I had an
     * issue with the dictation option. It was covering the input and I couldn't actually send"). Up to 1.8.2 every
     * snackbar sat on the bottom navigation bar, which is exactly where the reply box is, and could not be swiped.
     * Now it goes in the snackbar layer (swipe it sideways to close it; an Undo window runs on regardless) and sits
     * above the highest reply box on screen, else above the navigation bar. A view in another window (a sheet or a
     * dialog) keeps its snackbar in that window, as before.
     */
    private fun makeBar(on: View, text: CharSequence, ms: Int): com.google.android.material.snackbar.Snackbar {
        val here = ::snackLayer.isInitialized && on.rootView === window.decorView
        val bar = com.google.android.material.snackbar.Snackbar.make(if (here) snackLayer else on, text, ms)
        bar.view.findViewById<TextView>(com.google.android.material.R.id.snackbar_text)?.maxLines = 4
        // The bar follows its anchor as it moves (the keyboard opening, a page closing): off by default in Material.
        bar.isAnchorViewLayoutListenerEnabled = true
        bar.anchorView = if (here) boxOnScreen() ?: navAnchor() else navAnchor()
        if (here) {
            shown = bar
            bar.addCallback(object : com.google.android.material.snackbar.BaseTransientBottomBar.BaseCallback<com.google.android.material.snackbar.Snackbar>() {
                override fun onDismissed(b: com.google.android.material.snackbar.Snackbar?, event: Int) { if (shown === b) shown = null }
            })
        }
        return bar
    }

    private fun navAnchor(): View? = if (::nav.isInitialized && nav is BottomNavigationView && nav.isShown) nav else null

    /** The snackbar showing in the snackbar layer, if any, so it can move when a reply box comes or goes. */
    private var shown: com.google.android.material.snackbar.Snackbar? = null

    /** A bar raised on the list stays clear of the reply box of a card page opened under it, and drops back to the
     *  navigation bar when the page closes (emulator check, 1.8.3). Runs on every layout of the window. */
    private fun reanchor() {
        val bar = shown?.takeIf { it.isShown } ?: return
        val want = boxOnScreen() ?: navAnchor()
        if (bar.anchorView === want) return
        bar.anchorView = want
        // The bar measures its place from its anchor on the next layout, so ask for one (it settles: same anchor then).
        bar.view.post { bar.view.requestLayout() }
    }

    /** The highest reply box showing in this window, or null. */
    private fun boxOnScreen(): View? {
        val at = IntArray(2)
        return boxes.keys.toList().filterNotNull()
            .filter { it.isAttachedToWindow && it.isShown && it.height > 0 && it.rootView === window.decorView }
            .minByOrNull { it.getLocationInWindow(at); at[1] }
    }

    /** A Snackbar that keeps clear of the navigation bar and the reply box (see makeBar). */
    fun snack(on: View, text: String, long: Boolean = true) {
        makeBar(on, text, if (long) com.google.android.material.snackbar.Snackbar.LENGTH_LONG
            else com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
    }

    /** A snackbar placed like snack(), not shown yet, for a caller that updates or dismisses it. */
    fun snackBar(on: View, text: String, ms: Int): com.google.android.material.snackbar.Snackbar = makeBar(on, text, ms)

    /** A snackbar with one action (1.4: Undo after a send, a swipe or an action), shown for `ms`. */
    fun snackAction(on: View, text: String, action: String, ms: Int, also: Also? = null, onAction: () -> Unit) {
        val bar = makeBar(on, text, ms)
        bar.setAction(action) { onAction() }
        also?.on(bar)
        bar.show()
    }

    private fun pairedNow() {
        val first = !prefs.paired
        prefs.paired = true
        InboxWatchService.start(this)
        if (first) askBatteryExemption(force = false)
        refreshStatus()
        Toast.makeText(this, "Paired", Toast.LENGTH_SHORT).show()
        if (first) { alerts.drop(); savedAlert = null }
        // Tabs from before belong to the last pairing, and may hold another laptop's lists: start the screen over (reviews).
        if (first && tabs.isNotEmpty()) recreate() else showHome()
    }

    private fun forget() {
        track(MaterialAlertDialogBuilder(this)
            .setTitle("Forget this laptop?")
            .setMessage("The app stops watching the inbox and drops its pairing, the wmux tab's included" +
                (if (outbox.waitingCount() > 0) ", and the ${outbox.waitingCount()} held on the phone are never sent" else "") +
                ". To pair again, " +
                "scan a new QR code from the laptop. On the laptop, also run: inbox_server.py revoke \"${WmuxPair.deviceName(this)}\"")
            .setPositiveButton("Forget") { _, _ ->
                InboxWatchService.stop(this)
                alerts.drop()
                prefs.paired = false
                prefs.host = null
                prefs.inboxCookie = null
                prefs.lastEventId = -1
                prefs.lastOkAt = 0
                firstScreen.drop()
                forgetMemory(this)
                // 1.8.2: the saved Inbox, CoS and Workers lists go with the pairing.
                InboxCache.clearSaved(filesDir)
                outbox.clear()   // 1.8.4: and anything held on the phone (the dialog says so)
                CookieManager.getInstance().removeAllCookies { CookieManager.getInstance().flush() }
                android.webkit.WebView(this).apply { clearCache(true); destroy() }
                WmuxAssets.clear(this)
                android.webkit.WebStorage.getInstance().deleteAllData()
                wmux.destroy()
                if (current >= 0) tabs[current].hidden()
                current = -1   // the next pairing opens on the first tab
                recreate()   // the tabs hold this laptop's lists in memory: a new screen has none, and opens on setup
            }
            .setNegativeButton("Cancel", null)
            .show())
    }

    // --- permissions ---------------------------------------------------------------------------------------------

    private fun askNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            boxNext()
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 7)
        }
    }

    @SuppressLint("BatteryLife")
    private fun askBatteryExemption(force: Boolean) {
        val pm = getSystemService(PowerManager::class.java)
        if (!force && pm.isIgnoringBatteryOptimizations(packageName)) return
        try {
            startActivity(if (pm.isIgnoringBatteryOptimizations(packageName)) Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                else Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        } catch (e: Exception) {
        }
    }

    companion object {
        /** What the app keeps in memory or in the shade from one laptop: Forget, a new pairing, and a revoke. Main thread. */
        fun forgetMemory(c: android.content.Context) {
            ModesUi.forget()
            SlashList.forget()
            SendActivity.forget()
            MailBars.forgetAll()
            WordsSheet.forget()
            TapNow.clear()
            c.getSystemService(android.app.NotificationManager::class.java)?.cancelAll()
        }

        const val EXTRA_OPEN_INBOX = "open_inbox"
        const val EXTRA_INBOX_KEY = "inbox_key"
        const val EXTRA_INBOX_ACTION = "inbox_action"
        const val EXTRA_INBOX_LETTER = "inbox_letter"
        const val EXTRA_NONCE = "nonce"
        /** 1.8.4: the "held items" notification opens the Held on the phone list. */
        const val EXTRA_OPEN_HELD = "open_held"
        private const val REQ_MIC = 8
        private const val REQ_SMS = 9
        private const val STATE_CAMERA_FILE = "camera_file"
        private const val STATE_TAB = "tab"
        private const val STATE_CAMERA_KEY = "camera_key"
        private const val STATE_MIC_RATIONALE = "mic_rationale"
        private const val STATE_SMS_RATIONALE = "sms_rationale"
        const val EXTRA_WMUX_PAIR = "wmux_pair"
        const val TAB_INBOX = 0
        const val TAB_NUDGES = 1
        const val TAB_COS = 2
        const val TAB_WORKERS = 3
        const val TAB_WMUX = 4
        const val TAB_LATER = 5
        const val TAB_HANDLED = 6
        // 7 was Working on, until build 40. A kept last tab of 7 opens on Today.
    }
}
