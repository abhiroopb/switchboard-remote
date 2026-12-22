package app.pmosinbox

import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.LinearLayout
import android.widget.ScrollView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.chip.Chip
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.json.JSONObject

/**
 * Named model modes on the phone (1.9.x, rt-9f6ebaaf85f8, laptop protocol 16): the CoS chip and its sheet, and the
 * mode list the New worker sheet reads. The words come from [ModesLogic]; the laptop (model_modes.py) owns which modes
 * exist and which are offered, so a mode that is not offered there can never be picked here.
 */
object ModesUi {

    fun parse(json: JSONObject?): List<ModesLogic.Mode> {
        val arr = json?.optJSONArray("modes") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val m = arr.optJSONObject(i) ?: return@mapNotNull null
            val name = m.optString("name")
            if (name.isBlank()) null else ModesLogic.Mode(name, m.optString("label", name), m.optString("blurb"),
                m.optString("harness"), m.optString("model"), m.optString("effort"), m.optBoolean("offered"),
                m.optString("reason"))
        }
    }

    /** The last modes this laptop sent, in memory only, so the sheet opens at once (rt-b3aebf1cc019). Kept with the pairing
     *  they came over: another laptop's never show. */
    private var kept: Pair<String, JSONObject>? = null
    fun keep(prefs: Prefs, json: JSONObject, askedOver: String? = prefs.inboxCookie) {
        if (askedOver != null && prefs.paired && askedOver == prefs.inboxCookie && parse(json).isNotEmpty()) kept = askedOver to json
    }
    fun forget() { kept = null }
    fun kept(prefs: Prefs): JSONObject? = kept?.takeIf { prefs.paired && it.first == prefs.inboxCookie }?.second

    /** The chip above the CoS composer. Hidden until the laptop says which mode CoS runs (an older laptop never does). */
    class CosChip(private val host: MainActivity, private val anchor: () -> View) {
        private val pal = Palette(host)
        private var current = ""
        private var workersToo = false   // the laptop can move new workers with CoS (rt-c9505ca3b5f0)
        private var cosModel = ""        // the exact model CoS answers on, "" from an older laptop
        private var workersMode = ""     // the mode new workers start on, when it can move from here
        val view: Chip = Chip(host).apply {
            isCheckable = false
            visibility = View.GONE
            chipBackgroundColor = Ui.tint(pal.cardHigh)
            setTextColor(pal.ink)
            chipStrokeWidth = 0f
            setOnClickListener { open() }
        }
        /** 1.9.3: the mode as words at the end of CoS's status line ("Smart ▾"), no row of its own; a tap opens the
         *  same sheet. The tap area is 48dp tall though the words are small (design review). */
        val inline: TextView = Ui.text(host, "", 13f, pal.accent, bold = true).apply {
            visibility = View.GONE
            minHeight = Ui.dp(host, 48)
            minWidth = Ui.dp(host, 48)
            gravity = android.view.Gravity.CENTER_VERTICAL or android.view.Gravity.END
            setPadding(Ui.dp(host, 12), 0, Ui.dp(host, 16), 0)
            isClickable = true
            isFocusable = true
            setOnClickListener { open() }
        }
        val row: LinearLayout = Ui.hbox(host).apply {
            setPadding(Ui.dp(host, 12), Ui.dp(host, 2), Ui.dp(host, 12), 0)
            addView(view, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            visibility = View.GONE
        }

        /** From /api/cos's `mode` ({mode, label, switching, next, next_label}): `mode` is what CoS runs now, or the
         *  target while it switches. Null (an older laptop) hides the chip. */
        fun update(mode: JSONObject?) {
            if (mode == null || mode.optString("mode").isBlank()) {
                row.visibility = View.GONE; view.visibility = View.GONE; inline.visibility = View.GONE; return
            }
            current = mode.optString("mode")
            val words = ModesLogic.chip(mode.optString("label"), mode.optBoolean("switching"), mode.optString("next_label"))
            if (view.text?.toString() != words) {
                view.text = words
                view.contentDescription = "$words. Change the mode CoS runs on"
            }
            row.visibility = View.VISIBLE
            view.visibility = View.VISIBLE
            val short = ModesLogic.inline(mode.optString("label"), mode.optBoolean("switching"), mode.optString("next_label"))
            if (inline.text?.toString() != short) {
                inline.text = short
                inline.contentDescription = "$words. Change the mode CoS runs on"
            }
            inline.visibility = if (short.isBlank()) View.GONE else View.VISIBLE
        }

        /** The modes as last seen open at once and say they are being checked. The laptop checks every pick again itself, so
         *  a mode that closed meanwhile is refused there, in words. */
        private fun open() {
            FirstScreen.mark(host.window.decorView, "modes tap")
            val up = kept(host.prefs)?.let { had ->
                val box = Ui.vbox(host, 24, 20)
                fill(box, sheet(box), had, "Checking with the laptop…", live = false)
                box
            }
            val over = host.prefs.inboxCookie
            Thread {
                val got = try { host.api.getJson("/api/modes", 20) } catch (e: Exception) { null }
                host.runOnUiThread {
                    if (got != null) keep(host.prefs, got, over)
                    if (up != null) {
                        val d = showing?.takeIf { it.first === up }?.second ?: return@runOnUiThread   // he closed it or picked
                        if (got != null) fill(up, d, got, "")
                        else kept(host.prefs)?.let { fill(up, d, it, "The laptop did not answer, so this list may be old.", live = false) }
                        return@runOnUiThread
                    }
                    if (got == null) { host.snack(anchor(), "The laptop did not send its modes. Try again in a moment."); return@runOnUiThread }
                    if (!host.canShowDialog()) return@runOnUiThread
                    val box = Ui.vbox(host, 24, 20)
                    fill(box, sheet(box), got, "")
                }
            }.start()
        }

        private var showing: Pair<LinearLayout, BottomSheetDialog>? = null

        /** `live`: straight from the laptop. The last known modes never overrule what the chat has said since. */
        private fun fill(box: LinearLayout, d: BottomSheetDialog, got: JSONObject, note: String, live: Boolean = true) {
            val said = got.optJSONObject("cos")?.optString("mode").orEmpty()
            if (said.isNotBlank() && (live || current.isBlank())) current = said
            workersToo = got.optBoolean("workers_too")
            cosModel = if (said == current) got.optJSONObject("cos")?.optString("model").orEmpty() else ""
            workersMode = if (workersToo) got.optString("default") else ""
            box.removeAllViews()
            box.addView(Ui.text(host, "CoS mode", 22f, pal.ink, bold = true))
            box.addView(Ui.text(host, ModesLogic.sheetNote(workersToo), 14f, pal.muted).apply {
                setPadding(0, Ui.dp(host, 4), 0, Ui.dp(host, 4)) })
            // Its line stays when the check is done, so the rows never move under his finger.
            box.addView(Ui.text(host, note, 13f, pal.muted).apply { setPadding(0, 0, 0, Ui.dp(host, 8)) })
            for (m in parse(got)) box.addView(modeRow(m) { d.dismiss(); confirm(m) })
        }

        private fun sheet(box: LinearLayout): BottomSheetDialog {
            val d = BottomSheetDialog(host)
            d.setContentView(ScrollView(host).apply { addView(box); setPadding(0, 0, 0, Ui.dp(host, 40)); clipToPadding = false })
            d.behavior.state = BottomSheetBehavior.STATE_EXPANDED
            d.behavior.skipCollapsed = true
            showing = box to d
            host.track(d) { if (showing?.second === d) showing = null }
            d.show()
            d.window?.let { FirstScreen.mark(it.decorView, "modes sheet") }
            return d
        }

        private fun modeRow(m: ModesLogic.Mode, onPick: () -> Unit): View {
            val selected = m.name == current
            val open = m.offered && !ModesLogic.settled(m, current, cosModel, workersMode)
            val tag = ModesLogic.nowTag(m, current, cosModel)
            val row = Ui.vbox(host).apply {
                setPadding(Ui.dp(host, 14), Ui.dp(host, 10), Ui.dp(host, 14), Ui.dp(host, 10))
                minimumHeight = Ui.touch(host)
                background = pal.rounded(if (selected) pal.accentContainer else if (m.offered) pal.cardHigh else pal.card, Ui.dpf(host, 14f))
                isEnabled = open
                alpha = if (m.offered) 1f else 0.55f
                if (open) setOnClickListener { onPick() }
                contentDescription = "${m.label}. ${ModesLogic.detail(m)}" + if (selected) " Current." else ""
            }
            row.addView(Ui.text(host, m.label + tag, 16f,
                if (selected) pal.onAccentContainer else pal.ink, bold = true))
            row.addView(Ui.text(host, ModesLogic.detail(m), 13f, if (selected) pal.onAccentContainer else pal.muted))
            return android.widget.FrameLayout(host).apply {
                setPadding(0, Ui.dp(host, 4), 0, Ui.dp(host, 4))
                addView(row)
            }
        }

        private fun confirm(m: ModesLogic.Mode) {
            // On by default: a switch he asks for is for everything new. Next start moves CoS only.
            val both = if (workersToo) android.widget.CheckBox(host).apply {
                text = "New workers too"
                isChecked = true
                textSize = 16f
                minHeight = Ui.touch(host)
            } else null
            val extra = both?.let { box ->
                android.widget.FrameLayout(host).apply { setPadding(Ui.dp(host, 20), 0, Ui.dp(host, 20), 0); addView(box) }
            }
            host.track(MaterialAlertDialogBuilder(host)
                .setTitle("Switch CoS to ${m.label}?")
                .setMessage("${ModesLogic.runs(m)}. Use now restarts CoS onto this same conversation once it is idle, " +
                    "so nothing in the chat is lost.")
                .setView(extra)
                .setPositiveButton("Use now") { _, _ -> send(m, true, both?.isChecked == true) }
                .setNeutralButton("Next start") { _, _ -> send(m, false, false) }
                .setNegativeButton("Cancel", null)
                .show())
        }

        private fun send(m: ModesLogic.Mode, now: Boolean, workers: Boolean) {
            val over = host.prefs.inboxCookie
            Thread {
                val text = try {
                    val (code, json) = host.api.postJson("/api/modes",
                        JSONObject().put("scope", "cos").put("mode", m.name).put("now", now).put("workers", workers), 20)
                    if (code == 200) {
                        json.optJSONObject("modes")?.let { m -> host.runOnUiThread { keep(host.prefs, m, over) } }
                        json.optJSONObject("modes")?.optJSONObject("cos")?.let { host.runOnUiThread { update(it) } }
                    }
                    json.optString("text").ifBlank {
                        if (code == 404) "The laptop is still on the older server. Try again once it updates." else "Not changed (HTTP $code)."
                    }
                } catch (e: Exception) {
                    "Not changed: cannot reach the laptop. Is Tailscale on?"
                }
                host.runOnUiThread { host.snack(anchor(), text) }
            }.start()
        }
    }
}
