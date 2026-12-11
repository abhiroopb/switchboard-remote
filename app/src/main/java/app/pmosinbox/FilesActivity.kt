package app.pmosinbox

import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * Files (1.5.4, the owner, Dec 10 2026: "Can you add a way to open files and notes within switchboard directly").
 * Today's notes and compare pages, then each workstream's latest notes (newest workstream first), or a search by
 * name and title. The laptop builds the list (`/api/files`) under the viewer's own rules; a tap opens the viewer.
 */
class FilesActivity : LockedActivity() {

    private lateinit var api: Api
    private lateinit var list: LinearLayout
    private lateinit var swipe: SwipeRefreshLayout
    private lateinit var search: EditText
    private lateinit var pal: Palette
    private var loaded = false
    private var seq = 0
    private val searchSoon = Runnable { load() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        api = Api(prefs)
        pal = Palette(this)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(pal.bg) }
        val bar = Ui.hbox(this).apply { setPadding(dp(4), dp(4), dp(12), dp(4)) }
        bar.addView(Ui.iconButton(this, R.drawable.ic_back, "Back") { finish() })
        bar.addView(Ui.text(this, "Files", 20f, pal.ink, bold = true).apply { isAccessibilityHeading = true },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(bar)

        val field = Ui.hbox(this).apply {
            background = pal.rounded(pal.cardHigh, Ui.dpf(context, 24f))
            setPadding(dp(14), 0, dp(6), 0)
        }
        field.addView(ImageView(this).apply { setImageResource(R.drawable.ic_search); setColorFilter(pal.muted); contentDescription = null },
            LinearLayout.LayoutParams(dp(22), dp(22)).apply { marginEnd = dp(10) })
        search = EditText(this).apply {
            hint = "Search notes by name or title"
            background = null
            setSingleLine()
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            setTextColor(pal.ink)
            setHintTextColor(pal.muted)
            minHeight = Ui.touch(context)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    removeCallbacks(searchSoon)
                    postDelayed(searchSoon, 350)
                }
            })
            setOnEditorActionListener { _, _, _ -> removeCallbacks(searchSoon); load(); true }
        }
        field.addView(search, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        field.addView(Ui.iconButton(this, R.drawable.ic_close, "Clear search") { search.setText("") })
        root.addView(field, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { setMargins(dp(16), dp(4), dp(16), dp(8)) })

        list = Ui.vbox(this, 16, 4)
        val scroll = ScrollView(this).apply { addView(list); isFillViewport = true }
        swipe = SwipeRefreshLayout(this).apply {
            addView(scroll)
            setOnRefreshListener { load() }
        }
        root.addView(Ui.column(swipe, 900), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.setOnApplyWindowInsetsListener { v, insets ->
            val bars = Ui.barInsets(insets, withIme = true)
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            Ui.consumed(insets)
        }
        setContentView(root)
    }

    override fun onUnlockedContent() {
        if (loaded) return
        loaded = true
        load()
    }

    private fun load() {
        val q = search.text.toString().trim()
        val mine = ++seq
        swipe.isRefreshing = true
        Thread {
            val path = if (q.isEmpty()) "/api/files" else "/api/files?q=" + java.net.URLEncoder.encode(q, "UTF-8").replace("+", "%20")
            val got: Any = try { api.getJson(path, 40) } catch (e: Api.Failed) { e.plain() } catch (e: Api.Unpaired) {
                "Pair the laptop first (menu, Pair again)."
            } catch (e: Exception) { "Cannot reach the laptop. Pull down to try again." }
            runOnUiThread {
                if (isDestroyed || mine != seq) return@runOnUiThread
                swipe.isRefreshing = false
                list.removeAllViews()
                when (got) {
                    is JSONObject -> if (q.isEmpty()) showHome(got) else showResults(got)
                    else -> list.addView(message(got.toString()))
                }
            }
        }.start()
    }

    private fun showHome(data: JSONObject) {
        val today = data.optJSONArray("today") ?: JSONArray()
        list.addView(header("Today"))
        if (today.length() == 0) list.addView(message("No notes changed today yet."))
        else list.addView(group(today, showWorkstream = true))
        val groups = data.optJSONArray("workstreams") ?: JSONArray()
        for (n in 0 until groups.length()) {
            val g = groups.getJSONObject(n)
            val name = listOf(g.optString("emoji"), g.optString("name")).filter { it.isNotBlank() }.joinToString(" ")
            list.addView(header(name))
            list.addView(group(g.optJSONArray("notes") ?: JSONArray(), showWorkstream = false))
        }
    }

    private fun showResults(data: JSONObject) {
        val results = data.optJSONArray("results") ?: JSONArray()
        val total = data.optInt("total", results.length())
        list.addView(header(when {
            results.length() == 0 -> "No matches"
            total > results.length() -> "Newest ${results.length()} of $total matches"
            else -> if (total == 1) "1 match" else "$total matches"
        }))
        if (results.length() > 0) list.addView(group(results, showWorkstream = true))
    }

    private fun header(text: String): View = Ui.text(this, text, 14f, pal.muted, bold = true).apply {
        isAccessibilityHeading = true
        setPadding(dp(4), dp(18), dp(4), dp(8))
    }

    private fun message(text: String): View = Ui.text(this, text, 15f, pal.muted).apply { setPadding(dp(4), dp(8), dp(4), dp(8)) }

    private fun group(items: JSONArray, showWorkstream: Boolean): View {
        val card = Ui.card(this, pal).apply { isClickable = false; isFocusable = false }
        val col = Ui.vbox(this)
        for (n in 0 until items.length()) {
            if (n > 0) col.addView(View(this).apply { setBackgroundColor(pal.line) },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1).apply { marginStart = dp(16) })
            col.addView(row(items.getJSONObject(n), showWorkstream))
        }
        card.addView(col)
        return card
    }

    private fun row(item: JSONObject, showWorkstream: Boolean): View {
        val ref = item.optString("ref")
        val box = Ui.vbox(this, 16, 12).apply {
            minimumHeight = Ui.touch(context)
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = true
            val ta = context.obtainStyledAttributes(intArrayOf(android.R.attr.selectableItemBackground))
            foreground = ta.getDrawable(0)
            ta.recycle()
            contentDescription = "Open ${item.optString("title")}"
            setOnClickListener { Opener.open(this@FilesActivity, api, prefs, ref) }
        }
        val kind = when (item.optString("kind")) { "compare" -> "Images · "; "pdf" -> "PDF · "; "image" -> "Image · "; else -> "" }
        box.addView(Ui.text(this, item.optString("title").ifBlank { item.optString("name") }, 16f, pal.ink, maxLines = 2))
        val ws = if (showWorkstream) listOf(item.optString("emoji"), item.optString("workstream_name"))
            .filter { it.isNotBlank() }.joinToString(" ") else ""
        val meta = listOf(kind + when_(item.optString("modified")), ws).filter { it.isNotBlank() }.joinToString(" · ")
        box.addView(Ui.text(this, meta, 13f, pal.muted, maxLines = 1).apply { setPadding(0, dp(2), 0, 0) })
        return box
    }

    /** "9:41 PM" today, "Wed 9:41 PM" this week, else "Dec 3". In the phone's own zone. */
    private fun when_(iso: String): String = FilesLogic.shortTime(iso, System.currentTimeMillis(), TimeZone.getDefault())

}

/** Pure helpers for the Files view, unit-tested on the JVM. */
object FilesLogic {
    fun parse(iso: String): Long? = try {
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.parse(iso)?.time
    } catch (e: Exception) { null }

    fun shortTime(iso: String, now: Long, zone: TimeZone): String {
        val t = parse(iso) ?: return ""
        fun fmt(p: String, at: Long) = SimpleDateFormat(p, Locale.US).apply { timeZone = zone }.format(at)
        val day = fmt("yyyyMMdd", t)
        return when {
            day == fmt("yyyyMMdd", now) -> fmt("h:mm a", t)
            now - t in 0..(6L * 86_400_000) -> fmt("EEE h:mm a", t)
            else -> fmt("MMM d", t)
        }
    }
}
