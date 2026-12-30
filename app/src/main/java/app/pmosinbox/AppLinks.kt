package app.pmosinbox

import java.net.URI

/**
 * Which installed app a web link belongs to (rt-185ee517a889). Abhi, Thu Dec 24 2026: "Also opening links in later should first try
 * to open the app (eg Dropbox)". Android hands a web link to an app only when the app's maker proved the address is theirs, and
 * otherwise picks the browser, so the usual ones are named here, by exact address. An app that isn't installed or doesn't take the
 * link is passed over, and any other site goes to the app Android has proof for, else the browser (Opener.web).
 */
object AppLinks {
    /** The address a link really goes to, or "" when any part of it could make it read as another: a name before an @, a port, or
     *  letters from outside plain ASCII. Those open in the browser, which shows where they go. So does an email's own site, since
     *  the Gmail app shows its inbox for it (GmailSite). */
    fun host(url: String): String = try {
        val u = URI(url)
        val h = u.host.orEmpty().lowercase()
        if (u.scheme.equals("https", true) && u.rawUserInfo == null && u.port == -1 && h.isNotEmpty() && h.all { it in 'a'..'z' || it in '0'..'9' || it == '.' || it == '-' }
            && h.split('.').none { it.startsWith("xn--") } && h !in EMAIL) h else ""
    } catch (e: Exception) { "" }

    /** An email's own site, or an address that can't be read. Only a browser may have it: left to Android, the Gmail app could take it. */
    fun browserOnly(url: String): Boolean = try { URI(url).host.orEmpty().lowercase().let { it.isEmpty() || it in EMAIL } } catch (e: Exception) { true }

    /** The apps to try, by their own package names. */
    fun apps(url: String): List<String> {
        val h = host(url)
        val path = try { URI(url).rawPath.orEmpty() } catch (e: Exception) { "" }
        fun under(p: String) = path == p || path.startsWith("$p/")
        return when {
            h in DROPBOX -> listOf("com.dropbox.android")
            h in WHATSAPP -> listOf("com.whatsapp", "com.whatsapp.w4b")
            h == "maps.google.com" || h == "maps.app.goo.gl" || h in GOOGLE && under("/maps") -> listOf("com.google.android.apps.maps")
            h == "calendar.google.com" || h in GOOGLE && under("/calendar") -> listOf("com.google.android.calendar")
            h == "docs.google.com" && under("/document") -> listOf("com.google.android.apps.docs.editors.docs", DRIVE)
            h == "docs.google.com" && under("/spreadsheets") -> listOf("com.google.android.apps.docs.editors.sheets", DRIVE)
            h == "docs.google.com" && under("/presentation") -> listOf("com.google.android.apps.docs.editors.slides", DRIVE)
            h == "drive.google.com" -> listOf(DRIVE)
            else -> emptyList()
        }
    }

    private val EMAIL = setOf("mail.google.com", "gmail.com", "www.gmail.com")
    private const val DRIVE = "com.google.android.apps.docs"
    private val DROPBOX = setOf("dropbox.com", "www.dropbox.com")
    private val WHATSAPP = setOf("wa.me", "api.whatsapp.com", "chat.whatsapp.com")
    private val GOOGLE = setOf("google.com", "www.google.com")
}
