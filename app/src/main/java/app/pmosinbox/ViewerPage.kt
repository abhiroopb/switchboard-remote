package app.pmosinbox

/** What the viewer decides about a page the laptop served, with no Android types so the JVM tests reach it. */
object ViewerPage {
    /** The laptop sets this on a rendered Markdown note and on nothing else (inbox_server.py, serve_file). */
    const val KIND = "X-PMOS-Page"

    /**
     * The viewer rebuilds each response, which drops the laptop's own policy. This one goes on in its place: no page's
     * script runs, not even in the moment the viewer turns script on to read a selection, and no frame loads.
     */
    const val POLICY = "script-src 'none'; connect-src 'none'; frame-src 'none'; object-src 'none'; worker-src 'none'; base-uri 'none'; form-action 'self'"

    val HEADERS = mapOf("Cache-Control" to "no-store", "Content-Security-Policy" to POLICY, "X-Content-Type-Options" to "nosniff")

    /** Whether this answer makes `url` a note: the page itself, not a picture in it, and the laptop says so. */
    fun isNote(url: String, mainFrame: Boolean, header: (String) -> String?): Boolean =
        mainFrame && header(KIND) == "markdown" && oneRef(url)

    /** Exactly one file named, so a comment goes to the note on screen. */
    private fun oneRef(url: String): Boolean = key(url).substringAfter('?', "").split('&').count {
        try { java.net.URLDecoder.decode(it.substringBefore('='), "UTF-8") == "ref" } catch (e: Exception) { return false }
    } == 1

    /** Whether an email's own page (card_page.py) may hold a code, a password or a key. His notes and reports never count. */
    fun mayHold(path: String, page: ByteArray): Boolean {
        val ref = try { java.net.URLDecoder.decode(path.substringAfter("ref=", "").substringBefore('&'), "UTF-8") } catch (e: Exception) { "" }
        if (!ref.startsWith("pm-os:card:mail:")) return false
        if (page.size > 1_000_000) return true   // no email page is this big, so it isn't read
        val words = String(page).substringAfter("</style>").replace(TAG, "\n").replace("&#x27;", "'").replace("&quot;", "\"").replace("&amp;", "&")
        return SecretLook.holds(words.replace(GAPS, "\n"))
    }
    private val TAG = Regex("<[^<>]{0,2000}>")
    private val GAPS = Regex("\\n[ \\t\\n]{0,200}")

    /** An address without its fragment: a jump inside a note stays the same page. */
    fun key(url: String): String = url.substringBefore('#')
}
