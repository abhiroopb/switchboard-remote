package app.pmosinbox

import android.webkit.CookieManager
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import javax.net.ssl.HttpsURLConnection

/**
 * Native calls to the paired laptop's inbox port, carrying the pairing cookie from the app's own storage. Only ever
 * the paired origin (https, the paired host and port); redirects are never followed.
 */
class Api(private val prefs: Prefs) {

    /** Sample data for the preview build only (src/debug); always null in a release build. */
    interface Preview {
        fun get(path: String): JSONObject
        fun post(path: String, body: JSONObject): Pair<Int, JSONObject>
    }

    class Unpaired : Exception("not paired")
    class Failed(why: String, val code: Int = 0, val body: JSONObject? = null) : Exception(why)

    private fun open(path: String, timeoutS: Int): Pair<HttpsURLConnection, String> {
        val base = prefs.base ?: throw Unpaired()
        require(path.startsWith("/")) { "path" }
        val cookie = prefs.inboxCookie ?: throw Unpaired()
        val conn = URL(base + path).openConnection() as HttpsURLConnection
        conn.connectTimeout = 15_000
        conn.readTimeout = timeoutS * 1000
        conn.instanceFollowRedirects = false
        conn.useCaches = false
        conn.setRequestProperty("Cookie", "${CookieMove.NAME}=$cookie")
        DeviceZone.addTo(conn)
        return conn to base
    }

    private fun check(conn: HttpURLConnection): Int {
        val code = conn.responseCode
        if (code == 401) throw Unpaired()
        return code
    }

    /** GET a JSON object. Blocking: call off the main thread. */
    fun getJson(path: String, timeoutS: Int = 40): JSONObject {
        preview?.let { return it.get(path) }
        val (conn, _) = open(path, timeoutS)
        try {
            conn.setRequestProperty("Accept", "application/json")
            val code = check(conn)
            if (code != 200 && code != 404) throw Failed("HTTP $code", code)
            val body = (if (code == 200) conn.inputStream else conn.errorStream).bufferedReader().use { it.readText() }
            if (code == 404) throw Failed("not found", 404)
            return JSONObject(body)
        } finally {
            conn.disconnect()
        }
    }

    /** POST JSON with the app header and this origin, which the server requires for every app write. */
    fun postJson(path: String, body: JSONObject, timeoutS: Int = 30): Pair<Int, JSONObject> {
        preview?.let { return it.post(path, body) }
        val (conn, base) = open(path, timeoutS)
        try {
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            conn.setRequestProperty("Accept", "application/json")
            conn.setRequestProperty("X-PMOS-App", "1")
            conn.setRequestProperty("Origin", base)
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = check(conn)
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() } ?: "{}"
            return code to (try { JSONObject(text) } catch (e: Exception) { JSONObject() })
        } finally {
            conn.disconnect()
        }
    }

    /** GET raw bytes (a PDF for the PDF viewer, or a viewer page's image), at most `max` bytes. */
    fun getBytes(path: String, max: Int = 26 * 1024 * 1024): Pair<String, ByteArray> {
        val (conn, _) = open(path, 60)
        try {
            val code = check(conn)
            if (code != 200) throw Failed("HTTP $code", code)
            conn.inputStream.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    if (out.size() > max) throw Failed("too large")
                }
                return (conn.contentType ?: "application/octet-stream") to out.toByteArray()
            }
        } finally {
            conn.disconnect()
        }
    }

    companion object {
        @Volatile var preview: Preview? = null

        /**
         * Pair natively: the one-time code goes to /pair as the page's own form would send it, and the cookie comes
         * back in Set-Cookie. Returns null on success, else the reason to show. The cookie is never put in a WebView.
         */
        fun pair(link: PairLink): Pair<String?, String?> {
            val conn = URL("${link.base}/pair").openConnection() as HttpsURLConnection
            try {
                conn.connectTimeout = 15_000
                conn.readTimeout = 30_000
                conn.instanceFollowRedirects = false
                conn.useCaches = false
                conn.requestMethod = "POST"
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
                conn.setRequestProperty("Origin", link.base)
                conn.outputStream.use { it.write("code=${URLEncoder.encode(link.code, "UTF-8")}".toByteArray()) }
                val code = conn.responseCode
                val value = conn.headerFields.entries.filter { it.key.equals("Set-Cookie", ignoreCase = true) }
                    .flatMap { it.value }.firstNotNullOfOrNull { CookieMove.valueOf(it) }
                if (code == 303 && value != null) return value to null
                val page = try { conn.errorStream?.bufferedReader()?.use { it.readText() } ?: "" } catch (e: Exception) { "" }
                val why = when {
                    "expired" in page -> "That code expired. Run the pair command again on the laptop."
                    "not right" in page -> "That code was not right."
                    "No pairing is waiting" in page -> "No pairing is waiting on the laptop. Run the pair command first."
                    else -> "The laptop did not pair (HTTP $code)."
                }
                return null to why
            } catch (e: Exception) {
                return null to "Cannot reach the laptop (${e.javaClass.simpleName}). Is Tailscale on?"
            } finally {
                conn.disconnect()
            }
        }
    }
}

/** The inbox cookie, moved once out of the shared WebView cookie store into Prefs (1.1 kept it there). */
object CookieMove {
    const val NAME = "__Host-pmos_inbox"

    /** The value in a Set-Cookie header or a "name=value; other=value" cookie string, or null. */
    fun valueOf(header: String?): String? {
        if (header == null) return null
        for (part in header.split(';')) {
            val p = part.trim()
            if (p.startsWith("$NAME=")) return p.substring(NAME.length + 1).takeIf { it.isNotEmpty() && it.length <= 200 }
        }
        return null
    }

    /** Main thread. Copies a 1.1 cookie into Prefs (so the pairing survives the update) and deletes the WebView copy. */
    fun migrate(prefs: Prefs) {
        val base = prefs.base ?: return
        val cm = try { CookieManager.getInstance() } catch (e: Exception) { return }
        val old = valueOf(cm.getCookie("$base/"))
        if (old != null && prefs.inboxCookie == null) prefs.inboxCookie = old
        if (old != null) {
            cm.setCookie("$base/", "$NAME=; Max-Age=0; Path=/; Secure; HttpOnly; SameSite=Strict")
            cm.flush()
        }
    }
}
