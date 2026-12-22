package app.pmosinbox

import android.content.Intent
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.slider.Slider

/**
 * The Settings screen (Switchboard 1.9.0): everything set once, in four plain sections with one line each, rarely
 * used and risky items last (MenuPlan). A screen of its own, not a dialog, so coming back from Android's battery or
 * notification page lands here again with the line updated.
 *
 * Text size and the lock save as they change. Pair again, Forget this laptop, Lock now and wmux's look need the main
 * screen, so they close Settings and hand the step back (EXTRA_ACTION).
 */
class SettingsActivity : LockedActivity() {

    private lateinit var pal: Palette
    private lateinit var box: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pal = Palette(this)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(pal.bg) }
        val bar = Ui.hbox(this).apply { setPadding(dp(4), dp(4), dp(12), dp(4)) }
        bar.addView(Ui.iconButton(this, R.drawable.ic_back, "Back") { finish() })
        bar.addView(Ui.text(this, "Settings", 20f, pal.ink, bold = true).apply { isAccessibilityHeading = true },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(bar)
        box = Ui.vbox(this, 0, 4)
        root.addView(Ui.column(ScrollView(this).apply { addView(box) }, 640),
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.setOnApplyWindowInsetsListener { v, insets ->
            val bars = Ui.barInsets(insets, withIme = false)
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            Ui.consumed(insets)
        }
        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        build()   // back from Android's battery, notification or phone feed page: the lines say what is set now
    }

    private fun build() {
        box.removeAllViews()
        val paired = prefs.paired

        section("This phone")
        textSize()
        todayRow()
        lockRow()
        if (prefs.lockEnabled) {
            row("Ask again after", MenuPlan.timeoutLabel(prefs.lockTimeoutMin)) { pickTimeout() }
            row("Lock now", "Locks Switchboard until you unlock it.") { done(ACTION_LOCK) }
        }

        section("Alerts")
        row("Notifications", "Sounds, banners and the lock screen, in Android's settings.") {
            open(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
        }
        InboxWatchService.ensureChannels(this)
        row("Wake me through Do Not Disturb", PushChannel.wakeLine(InboxWatchService.passesDnd(this, PushChannel.WAKE))) {
            open(Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                .putExtra(Settings.EXTRA_CHANNEL_ID, PushChannel.WAKE.id))
        }
        row("Test buzz", "Sends this phone one test, so you can hear and feel each kind.") { pickTest() }
        row("Battery: keep running", MenuPlan.batteryLine(batteryExempt()), warn = !batteryExempt()) { askBattery() }
        row("Phone feed", MenuPlan.feedLine(prefs.feedPaused, prefs.feedApps.size)) {
            open(Intent(this, PhoneFeedActivity::class.java))
        }

        section(prefs.host?.let { "Laptop · ${it.substringBefore('.')}" } ?: "Laptop")
        row(MenuPlan.pairTitle(paired), MenuPlan.pairLine(paired)) { done(ACTION_PAIR) }
        if (paired) row("wmux settings", "wmux's own theme, language and alerts for this tab.") { done(ACTION_WMUX) }

        if (prefs.host != null) {
            section("Rarely used")
            row("Forget this laptop", "Unpairs this phone. Pairing again needs a new QR code from the laptop.",
                danger = true) { done(ACTION_FORGET) }
        }

        box.addView(Ui.text(this, "Switchboard ${BuildConfig.VERSION_NAME}", 14f, pal.muted).apply {
            setPadding(dp(20), dp(24), dp(20), dp(16))
        })
    }

    // --- rows ----------------------------------------------------------------------------------------------------

    /** The card the rows of the section being built go in. */
    private lateinit var group: LinearLayout

    private fun section(title: String) {
        box.addView(Ui.text(this, title, 16f, pal.ink, bold = true).apply {
            setPadding(dp(20), dp(if (box.childCount == 0) 8 else 24), dp(20), dp(10))
            isAccessibilityHeading = true
        })
        group = Ui.group(this)
        box.addView(group, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginStart = dp(16); marginEnd = dp(16) })
    }

    private fun row(title: String, line: String, warn: Boolean = false, danger: Boolean = false, onTap: () -> Unit) {
        val r = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(64)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            isClickable = true
            isFocusable = true
            background = ripple()
            setOnClickListener { onTap() }
        }
        r.addView(Ui.text(this, title, 16f, if (danger) pal.error else pal.ink, bold = true))
        r.addView(Ui.text(this, line, 14f, if (warn) pal.gold else pal.muted).apply { setPadding(0, dp(2), 0, 0) })
        group.addView(r, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    private fun ripple(): android.graphics.drawable.Drawable? {
        val tv = TypedValue()
        theme.resolveAttribute(android.R.attr.selectableItemBackground, tv, true)
        return getDrawable(tv.resourceId)
    }

    private fun textSize() {
        val wrap = Ui.vbox(this, 16, 12)
        val label = Ui.text(this, "Text size: ${prefs.textPercent}%", 16f, pal.ink, bold = true)
        wrap.addView(label)
        wrap.addView(Ui.text(this, "Inbox, CoS, Workers and files. The wmux tab sizes its text from its menu.", 14f, pal.muted)
            .apply { setPadding(0, dp(2), 0, 0) })
        val slider = Slider(this).apply {
            valueFrom = 70f; valueTo = 200f; stepSize = 10f
            value = (((prefs.textPercent - 70) / 10) * 10 + 70).toFloat().coerceIn(70f, 200f)
            contentDescription = "Text size"
            addOnChangeListener { _, v, _ -> label.text = "Text size: ${v.toInt()}%"; prefs.textPercent = v.toInt() }
        }
        wrap.addView(slider)
        group.addView(wrap)
    }

    /** A switch's name with its line under it, spaced like the rows around it. The whole row is the switch. */
    private fun switchLabel(title: String, line: String) = android.text.SpannableStringBuilder().apply {
        append(title, android.text.style.TypefaceSpan(TodayLook.face(this@SettingsActivity, 600)), 0)
        append("\n")
        val at = length
        append(line, android.text.style.RelativeSizeSpan(14f / 16f), 0)
        setSpan(android.text.style.ForegroundColorSpan(pal.muted), at, length, 0)
    }

    /** 2.0.0: the way back to the 1.9.4 Inbox. */
    private fun todayRow() {
        val wrap = Ui.vbox(this, 16, 8)
        wrap.addView(MaterialSwitch(this).apply {
            text = switchLabel("New Today page", "Off brings back the Inbox from 1.9.4.")
            textSize = 16f
            setTextColor(android.content.res.ColorStateList(arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()), intArrayOf(pal.muted, pal.ink)))
            isChecked = prefs.todayPage
            minHeight = Ui.touch(this@SettingsActivity)
            setOnCheckedChangeListener { _, on -> prefs.todayPage = on }
        })
        group.addView(wrap)
    }

    private fun lockRow() {
        val secure = deviceSecure()
        val wrap = Ui.vbox(this, 16, 8)
        val sw = MaterialSwitch(this).apply {
            text = switchLabel("App lock", MenuPlan.lockLine(prefs.lockEnabled, secure))
            textSize = 16f
            setTextColor(android.content.res.ColorStateList(arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()), intArrayOf(pal.muted, pal.ink)))
            isChecked = prefs.lockEnabled
            isEnabled = secure || prefs.lockEnabled
            minHeight = Ui.touch(this@SettingsActivity)
        }
        sw.setOnCheckedChangeListener { b, on ->
            val off = { prefs.lockEnabled = false; applyRecents(); build() }
            when {
                on -> { prefs.lockEnabled = true; applyRecents(); build() }
                // Turning the lock off needs the same unlock as the lock itself; the switch stays on until it passes.
                MenuPlan.needsUnlock(prefs.lockEnabled, turningOff = true, oldMin = 0, newMin = 0) -> {
                    b.isChecked = true
                    confirmIdentity("Turn off the app lock", off)
                }
                else -> off()
            }
        }
        wrap.addView(sw)
        group.addView(wrap)
    }

    private fun pickTimeout() {
        val choices = MenuPlan.TIMEOUTS
        val at = choices.indexOf(prefs.lockTimeoutMin).coerceAtLeast(0)
        track(MaterialAlertDialogBuilder(this)
            .setTitle("Ask again after this long in the background")
            .setSingleChoiceItems(choices.map { MenuPlan.timeoutLabel(it) }.toTypedArray(), at) { d, i ->
                d.dismiss()
                val min = choices[i]
                val save = { prefs.lockTimeoutMin = min; build() }
                // Asking less often needs the same unlock as the lock itself.
                if (MenuPlan.needsUnlock(prefs.lockEnabled, turningOff = false, oldMin = prefs.lockTimeoutMin, newMin = min))
                    confirmIdentity("Change the app lock", save) else save()
            }
            .setNegativeButton("Cancel", null)
            .show())
    }

    private fun pickTest() {
        val kinds = PushChannel.values()
        track(MaterialAlertDialogBuilder(this)
            .setTitle("Test which buzz?")
            .setItems(kinds.map { it.title }.toTypedArray()) { d, i ->
                d.dismiss()
                val note = InboxWatchService.testBuzz(this, kinds[i])
                com.google.android.material.snackbar.Snackbar.make(box, note.ifEmpty { "Sent. ${PushChannel.testBody(kinds[i])}" },
                    com.google.android.material.snackbar.Snackbar.LENGTH_LONG).show()
            }
            .setNegativeButton("Cancel", null)
            .show())
    }

    private fun batteryExempt(): Boolean = try {
        getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)
    } catch (e: Exception) { true }

    @android.annotation.SuppressLint("BatteryLife")
    private fun askBattery() {
        open(if (batteryExempt()) Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
            else Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, android.net.Uri.parse("package:$packageName")))
    }

    private fun open(intent: Intent) {
        try { startActivity(intent) } catch (e: Exception) { }
    }

    private fun done(action: String) {
        setResult(RESULT_OK, Intent().putExtra(EXTRA_ACTION, action))
        finish()
    }

    companion object {
        const val EXTRA_ACTION = "settings_action"
        const val ACTION_PAIR = "pair"
        const val ACTION_FORGET = "forget"
        const val ACTION_LOCK = "lock"
        const val ACTION_WMUX = "wmux"
    }
}

