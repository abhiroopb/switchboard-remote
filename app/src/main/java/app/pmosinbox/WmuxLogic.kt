package app.pmosinbox

/** The wmux tab's pure parts (1.5.7, rt-32c7f3a31907), unit-tested on the JVM. */
object WmuxLogic {

    /** The text typed into the pane: the words, then one "Image: <laptop path>" line per attached photo, so the agent
     *  in the pane can open each one. */
    fun withImagePaths(text: String, paths: List<String>): String {
        val lines = paths.filter { it.isNotBlank() }.map { "Image: $it" }
        if (lines.isEmpty()) return text
        return (if (text.isBlank()) "" else text.trimEnd() + "\n\n") + lines.joinToString("\n")
    }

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
