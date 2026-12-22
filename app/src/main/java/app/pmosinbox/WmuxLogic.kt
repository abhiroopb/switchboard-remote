package app.pmosinbox

/** The wmux tab's pure parts (1.5.7, rt-32c7f3a31907), unit-tested on the JVM. */
object WmuxLogic {

    private val ASSET = Regex("^/(?:[A-Za-z0-9_-]+/)*assets/(remote-[A-Za-z0-9_-]+\\.js)$")

    /** The cache file name for one of wmux's own phone-page scripts (a name with its content hash, so a new wmux is a
     *  new name), or null for any other path. */
    fun assetName(path: String?): String? = path?.let { ASSET.matchEntire(it)?.groupValues?.get(1) }

    /** A script that carries the raised line limit (WmuxAssets keeps only these). */
    fun isPatched(body: ByteArray): Boolean = body.toString(Charsets.UTF_8).contains("scrollback:${Js.SCROLLBACK}")

    private val SURFACE = Regex("^surf-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")

    /** The page's page-key ask (1.5.9, Js.SCROLL_PATH) as (pane id, "up" or "down"), or null for anything else: a POST
     *  naming one wmux pane and one direction. */
    fun scrollAsk(method: String?, surface: String?, dir: String?): Pair<String, String>? {
        if (!method.equals("POST", ignoreCase = true)) return null
        if (surface == null || !SURFACE.matches(surface)) return null
        if (dir != "up" && dir != "down") return null
        return surface to dir
    }

    /** True when a failed laptop ask surely never reached the laptop (not paired, no connection, no such host), so
     *  the key can go over wmux's own connection instead. A timeout or a reset after sending may have reached it. */
    fun neverArrived(e: Throwable): Boolean =
        e is Api.Unpaired || e is java.net.ConnectException || e is java.net.UnknownHostException ||
            e is java.net.NoRouteToHostException

    private val KEYS = setOf("enter", "esc", "tab", "shift-tab", "backspace", "up", "down", "left", "right", "home", "end",
        "ctrl-c", "ctrl-d", "ctrl-l", "ctrl-r", "1", "2", "3", "y", "n")
    private val CLIENT_ID = Regex("^[A-Za-z0-9_-]{8,64}$")

    data class KeyAsk(val surface: String, val key: String, val clientId: String)

    /** The page's key ask (1.9.5, Js.KEY_PATH): a POST naming one pane, one key of the row and a request id, else null. */
    fun keyAsk(method: String?, surface: String?, key: String?, clientId: String?): KeyAsk? {
        if (!method.equals("POST", ignoreCase = true)) return null
        if (surface == null || !SURFACE.matches(surface)) return null
        if (key == null || key !in KEYS) return null
        if (clientId == null || !CLIENT_ID.matches(clientId)) return null
        return KeyAsk(surface, key, clientId)
    }

    /** What the laptop made of a key or a message (1.9.5): it went, it needs his yes, the text goes back in the box with
     *  a reason, or the text is (or may be) in the pane already, so it stays out of the box. */
    sealed class Sent {
        object Ok : Sent()
        data class Ask(val reason: String, val title: String, val text: String, val proof: String, val yes: String) : Sent()
        data class Back(val message: String) : Sent()
        data class InPane(val message: String) : Sent()
    }

    const val MOVED_ON = "The pane moved on, so nothing was typed. Look at it first."

    /** What a send is, for keeping its request id: the same words to another pane, or with other images, are another
     *  request, and the laptop refuses an id it saw with a different one. */
    fun sendKey(surface: String, text: String, imageIds: List<String>): String =
        (listOf(surface, text) + imageIds).joinToString("\u0001")

    /** The message box after a send that failed: his words back, above anything he typed since. A password never comes
     *  back, since the box may be an ordinary one by now. */
    fun afterFailure(sent: String, now: String, hidden: Boolean): String = when {
        hidden || sent.isEmpty() -> now
        now.isBlank() -> sent
        else -> sent + "\n" + now
    }

    const val OLD_SERVER = "The laptop is still on the older Switchboard server. It updates on its own shortly."

    fun sent(code: Int, field: (String) -> String): Sent {
        val text = field("text")
        return when (field("state")) {
            "sent" -> Sent.Ok
            "confirm" -> Sent.Ask(field("reason"), field("title").ifBlank { "Send it?" }, text,
                field("proof"), field("yes").ifBlank { "Send" })
            "unsure" -> Sent.InPane(text.ifBlank { "Check the pane before sending again." })
            "" -> Sent.Back(if (code == 404) OLD_SERVER else "Not sent (HTTP $code).")
            else -> Sent.Back(text.ifBlank { "Not sent." })
        }
    }

    /** No answer at all: nothing was typed when the ask never arrived, else it may have been. */
    fun lost(e: Throwable): Sent = when {
        e is Api.Failed -> Sent.Back(e.plain())
        neverArrived(e) -> Sent.Back("The laptop did not answer. Nothing was typed.")
        else -> Sent.Back("No answer from the laptop. Check the pane before sending again.")
    }

    /** The string an evaluateJavascript callback hands back (a JSON string literal), or "" for anything else. */
    fun jsString(result: String?): String {
        val r = result?.trim() ?: return ""
        if (r.length < 2 || r.first() != '"' || r.last() != '"') return ""
        val out = StringBuilder()
        var i = 1
        while (i < r.length - 1) {
            val ch = r[i]
            if (ch != '\\') { out.append(ch); i++; continue }
            if (i + 1 >= r.length - 1) return ""
            when (val e = r[i + 1]) {
                'n' -> out.append('\n'); 'r' -> out.append('\r'); 't' -> out.append('\t')
                'b' -> out.append('\b'); 'f' -> out.append('\u000c')
                'u' -> {
                    if (i + 6 > r.length - 1) return ""
                    out.append(r.substring(i + 2, i + 6).toIntOrNull(16)?.toChar() ?: return "")
                    i += 4
                }
                else -> out.append(e)
            }
            i += 2
        }
        return out.toString()
    }
}
