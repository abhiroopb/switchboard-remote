package app.pmosinbox

import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * Where a tapped link goes. Pure Kotlin (no Android types) so it is unit-tested on the JVM.
 *
 *  - Laptop-only links CoS writes (http://obsidian.localhost:7472/n/<id>, /c/<id>, obsidian://, a vault path, a
 *    file:// link) and the laptop's own /view or /file links: the app's viewer, through /api/resolve, which decides
 *    on the laptop whether the phone may see the file.
 *  - claude.ai artifacts and other https pages: the phone's browser.
 *  - Anything else (javascript:, intent:, content:, data:, a pairing link): nothing.
 */
object LinkRouter {

    sealed class Route {
        /** Ask the laptop what this is (`/api/resolve?ref=`), then open the viewer or say it is not available. */
        data class Resolve(val ref: String) : Route()
        /** A page on the paired laptop the viewer can load directly (`/view?ref=` or `/file?ref=`). */
        data class Laptop(val path: String, val ref: String) : Route()
        data class Browser(val url: String) : Route()
        object Ignore : Route()
    }

    private val LOCAL_HOSTS = setOf("obsidian.localhost", "localhost", "127.0.0.1")
    private val WINDOWS_PATH = Regex("^[A-Za-z]:[\\\\/]")

    fun route(raw: String, pairedHost: String?, pairedPort: Int): Route {
        val link = raw.trim()
        if (link.isEmpty() || link.length > 2000) return Route.Ignore
        val lower = link.lowercase()
        if (lower.startsWith("obsidian://") || lower.startsWith("file://")) return Route.Resolve(link)
        // A Windows path a report writes (C:\Users\…\shot.png): the laptop decides (1.5.4).
        if (WINDOWS_PATH.containsMatchIn(link) && !link.contains("://")) return Route.Resolve(link)
        // A vault path written in text (workstreams/x/y.md, or /view?ref=... from the laptop's own page).
        if (!lower.contains("://") && !lower.contains(":")) {
            if (link.startsWith("/view?") || link.startsWith("/file?")) return laptopPath(link)
            return Route.Resolve(link)
        }
        val uri = try { URI(link) } catch (e: Exception) { return Route.Ignore }
        val scheme = uri.scheme?.lowercase() ?: return Route.Ignore
        val host = uri.host?.lowercase() ?: return Route.Ignore
        if (scheme == "http" || scheme == "https") {
            if (host in LOCAL_HOSTS) return Route.Resolve(link)
            if (pairedHost != null && host == pairedHost.lowercase() && scheme == "https") {
                val port = if (uri.port == -1) 443 else uri.port
                if (port == pairedPort) {
                    val path = uri.rawPath ?: ""
                    if (path == "/view" || path == "/file") return laptopPath(path + "?" + (uri.rawQuery ?: ""))
                    return Route.Ignore   // other inbox pages stay in the Inbox tab
                }
            }
            if (scheme == "https") return Route.Browser(link)
            return Route.Ignore
        }
        return Route.Ignore
    }

    private fun laptopPath(pathAndQuery: String): Route {
        val path = pathAndQuery.substringBefore('?')
        val query = pathAndQuery.substringAfter('?', "")
        val ref = query.split('&').firstOrNull { it.startsWith("ref=") }?.removePrefix("ref=") ?: return Route.Ignore
        val decoded = try { URLDecoder.decode(ref, "UTF-8") } catch (e: Exception) { return Route.Ignore }
        if (decoded.isEmpty()) return Route.Ignore
        return Route.Laptop(path, decoded)
    }

    fun resolvePath(ref: String): String = "/api/resolve?ref=" + enc(ref)
    fun viewPath(ref: String): String = "/view?ref=" + enc(ref)
    fun filePath(ref: String): String = "/file?ref=" + enc(ref)

    private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    /** Whether a page URL is on the paired laptop's inbox origin, exactly (scheme, host and port). */
    fun sameOrigin(url: String, host: String?, port: Int): Boolean {
        if (host == null) return false
        val uri = try { URI(url) } catch (e: Exception) { return false }
        val p = if (uri.port == -1) 443 else uri.port
        return uri.scheme == "https" && uri.host.equals(host, ignoreCase = true) && p == port
    }
}
