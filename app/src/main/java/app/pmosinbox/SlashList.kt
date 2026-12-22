package app.pmosinbox

import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView

/**
 * The list over a message box while it holds "/" and part of a name (1.9.5, rt-e87e75e00c7f), in the wmux tab and in
 * CoS. A tap puts the command in the box, where he can add to it; only his Send sends it.
 */
class SlashList(private val host: MainActivity, private val box: EditText) {
    private val pal = Palette(host)
    private val rows = Ui.vbox(host)
    private var shownFor: String? = null
    val view: ScrollView = object : ScrollView(host) {
        override fun onMeasure(w: Int, h: Int) =   // four and a half rows, so it shows that it scrolls
            super.onMeasure(w, View.MeasureSpec.makeMeasureSpec(Ui.dp(host, 52) * 9 / 2, View.MeasureSpec.AT_MOST))
    }.apply {
        addView(rows)
        setPadding(Ui.dp(host, 8), Ui.dp(host, 4), Ui.dp(host, 8), 0)
        contentDescription = "Slash commands"
        visibility = View.GONE
    }

    init {
        box.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) = refresh()
        })
    }

    private fun refresh() {
        val query = SlashLogic.query(box.text.toString())
        if (query == null) { shownFor = null; view.visibility = View.GONE; return }
        if (commands == null) load()
        val key = query + "|" + (commands != null)
        if (key == shownFor) return
        shownFor = key
        val hits = SlashLogic.matches(commands ?: SlashLogic.BUILT_IN, query)
        rows.removeAllViews()
        // An exact name with nothing else to pick is already in the box.
        val done = hits.size == 1 && hits[0].name.equals(query, ignoreCase = true)
        view.visibility = if (hits.isEmpty() || done) View.GONE else View.VISIBLE
        for (hit in hits.take(60)) rows.addView(row(hit))
        view.scrollTo(0, 0)
    }

    private fun row(c: SlashLogic.Command): View = Ui.vbox(host).apply {
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = Ui.dp(host, 52)
        setPadding(Ui.dp(host, 12), Ui.dp(host, 4), Ui.dp(host, 12), Ui.dp(host, 4))
        addView(Ui.text(host, "/${c.name}", 15f, pal.ink, bold = true, maxLines = 1))
        if (c.about.isNotBlank()) addView(Ui.text(host, c.about, 13f, pal.muted, maxLines = 1))
        contentDescription = "/${c.name}. ${c.about}"
        isClickable = true
        isFocusable = true
        setOnClickListener {
            box.setText("/${c.name}")
            box.setSelection(box.text.length)
            shownFor = null
            view.visibility = View.GONE
        }
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    private fun load() {
        if (loading) return
        loading = true
        Thread {
            val got = try { SlashLogic.parse(host.api.getJson("/api/wmux/commands", 15)) } catch (e: Exception) { emptyList() }
            host.runOnUiThread {
                loading = false
                if (got.isNotEmpty()) { commands = got; refresh() }
            }
        }.start()
    }

    companion object {
        /** Kept for the app's life and shared by both boxes; a restart reads new skills. */
        private var commands: List<SlashLogic.Command>? = null
        private var loading = false
        fun forget() { commands = null }
    }
}
