package app.pmosinbox

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import com.google.android.material.bottomsheet.BottomSheetDialog

/**
 * Share into Switchboard (1.9.x, rt-2b6ac204e34d; the Claude, Codex and Antigravity apps all take what you share from
 * another app). Text, a link or up to [Attachments.MAX] images shared from any app open a small sheet: **Message CoS**
 * or **New worker**. Either one only fills that box. Nothing is sent until you tap Send or Start there, so a share
 * from another app can never act on its own. The share waits behind the app lock like every other way in.
 *
 * Launcher shortcuts (long-press the app icon): Inbox, Message CoS, New worker. They only open a screen.
 */
object ShareIn {

    /** What a share carried, read from the intent. */
    data class Shared(val text: String, val images: List<Uri>, val cut: Boolean = false) {
        val isEmpty: Boolean get() = text.isBlank() && images.isEmpty()
    }

    const val ACTION_SHORTCUT = "app.pmosinbox.SHORTCUT"
    const val EXTRA_SHORTCUT = "shortcut"
    const val SHORTCUT_INBOX = "inbox"
    const val SHORTCUT_COS = "cos"
    const val SHORTCUT_WORKER = "worker"

    /** The longest share kept: the new-worker brief's own limit. */
    const val MAX_TEXT = 4000

    /** The text a share becomes: the subject on its own line when it adds something (a page title above its link),
     *  then the text, cut to [MAX_TEXT]. Pure, so it is tested. */
    fun textOf(subject: String?, text: String?): String {
        val joined = joined(subject, text)
        return if (joined.length <= MAX_TEXT) joined else joined.take(MAX_TEXT - 1).trimEnd() + "…"
    }

    private fun joined(subject: String?, text: String?): String {
        val s = subject?.trim().orEmpty()
        val t = text?.trim().orEmpty()
        val joined = when {
            s.isEmpty() -> t
            t.isEmpty() -> s
            t.contains(s) -> t
            else -> "$s\n$t"
        }
        return joined
    }

    /** Shared text as it goes into the CoS box: under a label and quoted, so CoS reads it as something shared from
     *  another app (data), never as words typed in the box (security review, rt-2b6ac204e34d). Tested. */
    fun forCos(text: String): String = if (text.isBlank()) "" else
        "Shared from another app:\n" + text.trim().lines().joinToString("\n") { if (it.isBlank()) ">" else "> $it" }

    /** Only content:// images from other apps: never file:// and never this app's own providers (its camera and
     *  shared-image caches). Tested. */
    fun usable(scheme: String?, authority: String?, own: String): Boolean =
        scheme == "content" && !authority.isNullOrEmpty() && !(own.isNotEmpty() && authority.startsWith(own))

    /** True for the intents a share arrives with. */
    fun isShare(i: Intent?): Boolean = i?.action == Intent.ACTION_SEND || i?.action == Intent.ACTION_SEND_MULTIPLE

    /** Reads a share: text and subject, and images only (other file types are left out, said in the sheet). */
    fun read(i: Intent, own: String): Pair<Shared, Int> {
        val subject = i.getStringExtra(Intent.EXTRA_SUBJECT)
        val body = i.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
        val text = textOf(subject, body)
        val cut = joined(subject, body).length > MAX_TEXT
        val all = mutableListOf<Uri>()
        if (i.action == Intent.ACTION_SEND) streamOne(i)?.let { all.add(it) }
        else all.addAll(streamMany(i))
        val uris = all.filter { usable(it.scheme, it.authority, own) }
        val refused = all.size - uris.size
        val type = i.type.orEmpty()
        // A single share carries one type; a multiple share says image/* only when every item is an image.
        val images = if (type.startsWith("image/")) uris else emptyList()
        val skipped = uris.size - images.size
        return Shared(text, images.take(Attachments.MAX), cut) to (refused + skipped + (images.size - images.take(Attachments.MAX).size))
    }

    @Suppress("DEPRECATION")
    private fun streamOne(i: Intent): Uri? =
        if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        else i.getParcelableExtra(Intent.EXTRA_STREAM) as? Uri

    @Suppress("DEPRECATION")
    private fun streamMany(i: Intent): List<Uri> =
        (if (Build.VERSION.SDK_INT >= 33) i.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
        else i.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)).orEmpty().filterNotNull()

    /** The one-line preview of a share in the sheet. Pure, so it is tested. */
    fun preview(s: Shared, skipped: Int): String {
        val parts = mutableListOf<String>()
        if (s.text.isNotBlank()) parts.add(s.text.lineSequence().filter { it.isNotBlank() }.take(2).joinToString(" · ") { it.trim() }
            .let { if (it.length > 140) it.take(139) + "…" else it })
        if (s.cut) parts.add("cut to ${"%,d".format(MAX_TEXT)} characters")
        if (s.images.isNotEmpty()) parts.add("${s.images.size} image${if (s.images.size > 1) "s" else ""}")
        if (skipped > 0) parts.add("$skipped file${if (skipped > 1) "s" else ""} left out (images and text only)")
        return parts.joinToString(" · ")
    }

    /** The sheet: where should this go? Each choice fills a box and sends nothing. */
    fun ask(host: MainActivity, s: Shared, skipped: Int, toCos: () -> Unit, toWorker: () -> Unit) {
        val pal = Palette(host)
        val d = BottomSheetDialog(host)
        val box = Ui.vbox(host, 24, 20)
        box.addView(Ui.text(host, "Send to Switchboard", 22f, pal.ink, bold = true))
        box.addView(Ui.text(host, preview(s, skipped), 15f, pal.muted, maxLines = 3).apply {
            setPadding(0, Ui.dp(host, 6), 0, Ui.dp(host, 4))
        })
        box.addView(Ui.text(host, "It goes into the box. Nothing is sent until you tap Send or Start.", 14f, pal.muted).apply {
            setPadding(0, 0, 0, Ui.dp(host, 14))
        })
        val row = Ui.hbox(host).apply { gravity = Gravity.END }
        row.addView(Ui.button(host, "Cancel", "text", compact = true) { d.dismiss() })
        row.addView(View(host), LinearLayout.LayoutParams(0, 1, 1f))
        row.addView(Ui.button(host, "New worker", "tonal", R.drawable.ic_add, compact = true) { d.dismiss(); toWorker() })
        row.addView(View(host), LinearLayout.LayoutParams(Ui.dp(host, 8), 1))
        row.addView(Ui.button(host, "Message CoS", "filled", compact = true) { d.dismiss(); toCos() })
        box.addView(row)
        d.setContentView(box)
        host.track(d).show()
    }
}
