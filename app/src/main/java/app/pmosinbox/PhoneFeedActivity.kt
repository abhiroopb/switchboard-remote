package app.pmosinbox

import android.Manifest
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import java.time.LocalDate

/**
 * The Phone feed screen (Switchboard 1.7): a pause switch, a switch per offered app, what is read and where it goes,
 * the way to grant notification access, and what waits to be sent. Opened from Settings.
 */
class PhoneFeedActivity : LockedActivity() {

    private lateinit var pal: Palette
    private lateinit var access: TextView
    private lateinit var queue: TextView
    private lateinit var counted: TextView
    private lateinit var clearing: TextView
    private lateinit var contacts: TextView
    private lateinit var askContacts: View
    private var contactsRationaleBefore = false
    private companion object { const val REQ_CONTACTS = 11 }

    private val switches = mutableListOf<Pair<FeedRules.Offer, MaterialSwitch>>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pal = Palette(this)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(pal.bg) }
        val bar = Ui.hbox(this).apply { setPadding(dp(4), dp(4), dp(12), dp(4)) }
        bar.addView(Ui.iconButton(this, R.drawable.ic_back, "Back") { finish() })
        bar.addView(Ui.text(this, "Phone feed", 20f, pal.ink, bold = true).apply { isAccessibilityHeading = true },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(bar)

        val box = Ui.vbox(this, 20, 8)
        val pause = MaterialSwitch(this).apply {
            text = "Pause the phone feed"
            textSize = 16f
            isChecked = prefs.feedPaused
            minHeight = Ui.touch(this@PhoneFeedActivity)
            setOnCheckedChangeListener { _, on ->
                prefs.feedPaused = on
                if (on) PhoneFeed.discard(this@PhoneFeedActivity)
                PhoneFeed.apply(this@PhoneFeedActivity)
                refresh()
            }
        }
        box.addView(pause)
        box.addView(muted("Pausing stops reading at once and deletes anything still waiting to go. Nothing is read " +
            "or sent until you switch it back."))

        box.addView(label("Apps"))
        val today = LocalDate.now()
        val offers = FeedRules.OFFERED.filter { it.pkg in FeedRules.ALWAYS || it.pkg in prefs.feedApps || installed(it.pkg) } +
            (if (PhoneFeed.testBuild()) listOf(FeedRules.Offer(FeedRules.SHELL, "Shell (test build only)")) else emptyList())
        for (offer in offers) {
            val open = offer.pkg == FeedRules.SHELL || FeedRules.canEnable(offer.pkg, today)
            val sw = MaterialSwitch(this).apply {
                text = if (open) offer.label else "${offer.label} (not offered yet)"
                textSize = 16f
                isChecked = open && offer.pkg in prefs.feedApps
                isEnabled = open
                minHeight = Ui.touch(this@PhoneFeedActivity)
                setOnCheckedChangeListener { _, on ->
                    prefs.feedApps = if (on) prefs.feedApps + offer.pkg else prefs.feedApps - offer.pkg
                    PhoneFeed.apply(this@PhoneFeedActivity)
                    refresh()
                }
            }
            switches.add(offer to sw)
            box.addView(sw)
        }
        box.addView(muted("All apps start off, and each is read only once you switch it on. Bank, health and sign-in apps " +
            "are never offered."))

        box.addView(label("Count every app"))
        box.addView(MaterialSwitch(this).apply {
            text = "Count notifications from every app"
            textSize = 16f
            isChecked = prefs.feedCounts
            minHeight = Ui.touch(this@PhoneFeedActivity)
            setOnCheckedChangeListener { _, on ->
                prefs.feedCounts = on
                PhoneFeed.apply(this@PhoneFeedActivity)
                refresh()
            }
        })
        box.addView(muted("How many came and whether you dealt with them. Never what they say. The laptop gets the names of the " +
            "apps above, and one number for all the others. Bank, health and sign-in apps have no names here either."))
        counted = Ui.text(this, "", 15f, pal.ink).apply { setLineSpacing(0f, 1.2f) }
        box.addView(counted)

        box.addView(label("Clearing"))
        clearing = Ui.text(this, "", 15f, pal.ink)
        box.addView(clearing)
        box.addView(MaterialSwitch(this).apply {
            text = "Stop clearing"
            textSize = 16f
            isChecked = prefs.feedClearStopped
            minHeight = Ui.touch(this@PhoneFeedActivity)
            setOnCheckedChangeListener { _, on -> prefs.feedClearStopped = on; refresh() }
        })
        box.addView(muted("Once you say yes in Switchboard, Nudges clears one notification at a time, after it's recorded " +
            "and there's nothing left for you to do about it. A question for you clears when you answer its card. Alarms, " +
            "calls, timers, music, directions, sign-in prompts, bank apps and anything Nudges couldn't read always stay. " +
            "Clearing never marks a chat as read. A cleared notification can't be put back. Its record stays in Switchboard."))

        box.addView(label("What is read"))
        box.addView(Ui.text(this, "For the apps you switch on: the app, the notification channel, the title, the text " +
            "(up to 500 characters), the time, whether it's a group chat, what kind of notification it is, whether " +
            "you opened it or swiped it away, and whether a WhatsApp or Messages sender is in your contacts, if you " +
            "allow that below. A sender shown only as a phone number goes as \"Unknown number\". Never " +
            "pictures or replies. What looks like a code, a short-code sender, a bank message or a health message stays " +
            "on the phone. The laptop is told only that one came.\n\n" +
            "It goes only to your laptop, over Tailscale, through the same pairing as the inbox. The laptop keeps it " +
            "14 days in its private folder, then keeps only daily counts.", 15f, pal.ink).apply {
            setLineSpacing(0f, 1.2f)
        })

        box.addView(label("Notification access"))
        access = Ui.text(this, "", 15f, pal.ink)
        box.addView(access)
        box.addView(Ui.button(this, "Open notification access", "tonal") {
            try { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) } catch (e: Exception) { }
        }.apply { layoutParams = wrap(top = 8) })
        box.addView(muted("Switchboard is sideloaded, so Android may say the setting is restricted. Then open App " +
            "info, tap the three-dot menu, tap Allow restricted settings, and allow Switchboard again."))
        box.addView(Ui.button(this, "Open App info", "outlined") { openAppInfo() }.apply { layoutParams = wrap(top = 8) })

        box.addView(label("Contacts"))
        box.addView(Ui.text(this, FeedRules.CONTACTS_WHY, 15f, pal.ink).apply { setLineSpacing(0f, 1.2f) })
        box.addView(muted(FeedRules.CONTACTS_HOW))
        contacts = Ui.text(this, "", 15f, pal.ink)
        box.addView(contacts)
        askContacts = Ui.button(this, "Allow contacts", "tonal") { askContacts() }.apply { layoutParams = wrap(top = 8) }
        box.addView(askContacts)

        box.addView(label("Sending"))
        queue = Ui.text(this, "", 15f, pal.ink)
        box.addView(queue)

        root.addView(Ui.column(ScrollView(this).apply { addView(box) }, 640),
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.setOnApplyWindowInsetsListener { v, insets ->
            val bars = Ui.barInsets(insets, withIme = false)
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            Ui.consumed(insets)
        }
        setContentView(root)
    }

    override fun onUnlockedContent() {
        PhoneFeed.moment(this, FeedRules.Moment.OPEN)
    }

    override fun onResume() {
        super.onResume()
        refresh()   // back from Android's notification access page
    }

    /** READ_CONTACTS, asked only here, on his tap. Android may refuse without asking once he said no twice: then only App
     *  info can change it. */
    private fun askContacts() {
        contactsRationaleBefore = shouldShowRequestPermissionRationale(Manifest.permission.READ_CONTACTS)
        boxNext()
        requestPermissions(arrayOf(Manifest.permission.READ_CONTACTS), REQ_CONTACTS)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQ_CONTACTS) return
        boxNext(false)
        refresh()
        if (grantResults.isEmpty()) return   // cancelled, as on a double tap: not a no
        val after = shouldShowRequestPermissionRationale(Manifest.permission.READ_CONTACTS)
        if (SmsRules.settingsNext(PhoneFeedContact.allowed(this), contactsRationaleBefore, after) && canShowDialog()) {
            track(MaterialAlertDialogBuilder(this)
                .setTitle("Allow contacts")
                .setMessage(FeedRules.CONTACTS_SETTINGS)
                .setPositiveButton("Open App info") { _, _ -> openAppInfo() }
                .setNegativeButton("Cancel", null)
                .show())
        }
    }

    private fun openAppInfo() {
        try {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        } catch (e: Exception) { }
    }

    private fun refresh() {
        if (!::access.isInitialized) return
        val granted = try {
            getSystemService(NotificationManager::class.java)
                .isNotificationListenerAccessGranted(ComponentName(this, PhoneFeedListener::class.java))
        } catch (e: Exception) { false }
        val on = PhoneFeed.collecting(prefs)
        access.text = when {
            !granted -> "Not allowed yet. Nothing is read."
            prefs.feedPaused -> "Allowed. Paused, so nothing is read."
            !on -> "Allowed. Nothing is switched on, so nothing is read or counted."
            prefs.feedApps.isEmpty() -> "Allowed. Counting every app, and reading none."
            else -> "Allowed and reading the apps switched on above."
        }
        val contactsOn = PhoneFeedContact.allowed(this)
        contacts.text = if (!contactsOn) FeedRules.CONTACTS_OFF else
            "Allowed. Since Switchboard last started:\n" + listOf("WhatsApp" to PhoneFeedContact.whatsApp, "Messages" to PhoneFeedContact.messages)
                .joinToString("\n") { (app, t) ->
                    FeedRules.contactsLine(app, t.yesByLink.get(), t.yesByNumber.get(), t.no.get(), t.unlinked.get(), t.failed.get())
                }
        askContacts.visibility = if (contactsOn) View.GONE else View.VISIBLE
        switches.forEach { (_, sw) -> sw.alpha = if (prefs.feedPaused) 0.6f else 1f }
        val today = if (granted && on && prefs.feedCounts) PhoneFeed.today(this) else emptyList()
        val more = today.drop(12).sumOf { it.second }
        counted.text = if (today.isEmpty()) "Nothing counted yet today."
            else today.take(12).joinToString("\n", prefix = "So far today\n") { (app, n) -> "${CountRules.label(app)}: $n" } +
                (if (more > 0) "\nOther apps: $more" else "")
        clearing.text = when {
            prefs.feedClearStopped -> "Stopped here. Nothing is cleared."
            prefs.feedPaused -> "Off while the phone feed is paused."
            prefs.feedClearing -> "On, for the apps you said yes to."
            else -> "Off. Nothing is cleared until you say yes in Switchboard."
        }
        val n = PhoneFeed.queued(this)
        val last = prefs.feedLastSent
        val sent = if (last == 0L) "Nothing sent yet."
            else "Last sent ${android.text.format.DateFormat.getTimeFormat(this).format(java.util.Date(last))}, " +
                android.text.format.DateFormat.getMediumDateFormat(this).format(java.util.Date(last)) + "."
        queue.text = "Waiting to send: $n. $sent Items go when the app opens, with the inbox watch, or when 20 wait."
    }

    @Suppress("DEPRECATION")
    private fun installed(pkg: String): Boolean = try {
        packageManager.getPackageInfo(pkg, 0); true
    } catch (e: PackageManager.NameNotFoundException) { false }

    private fun label(text: String): View = Ui.text(this, text, 14f, pal.muted, bold = true).apply {
        setPadding(0, dp(20), 0, dp(6)); isAccessibilityHeading = true
    }

    private fun muted(text: String): View = Ui.text(this, text, 13f, pal.muted).apply {
        setPadding(0, dp(4), 0, dp(4)); setLineSpacing(0f, 1.15f)
    }

    private fun wrap(top: Int = 0) = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
        ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(top) }
}
