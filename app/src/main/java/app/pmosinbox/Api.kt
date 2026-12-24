package app.pmosinbox

import android.webkit.CookieManager
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Native calls to the paired laptop's inbox port, carrying the pairing cookie from the app's own storage. Only ever
 * the paired origin (https, the paired host and port); redirects are never followed.
 */
class Api(private val prefs: Prefs) {

    /** Sample data for the preview build only (src/debug); always null in a release build. */
    interface Preview {
        fun get(path: String): JSONObject
        fun post(path: String, body: JSONObject): Pair<Int, JSONObject>
        /** An attached image's bytes (/api/upload/thumb, /api/upload/image), or null. */
        fun bytes(path: String): Pair<String, ByteArray>? = null
        fun header(path: String, name: String): String? = null
        val guards: Boolean get() = false
    }

    class Unpaired : Exception("not paired")
    class Failed(why: String, val code: Int = 0, val body: JSONObject? = null) : Exception(why) {
        /** A sentence for the tab's status line. A 403 names which tailnet check failed, so a refusal is never a
         *  bare "HTTP 403" again (the owner, Dec 10 2026: "I was getting a 403 when trying to load CoS"). */
        fun plain(): String = when {
            code == 404 -> missing(body?.optString("message").orEmpty())
            code == 403 -> when (body?.optString("why")) {
                "no tailnet name" -> "The laptop could not read its Tailscale name. It tries again on its own."
                "no Tailscale login" -> "Tailscale did not say who this device is. Check that Tailscale is on and signed in."
                "wrong host" -> "This device uses an old laptop address. Pair again from Settings."
                else -> "The laptop refused the request (HTTP 403). It tries again on its own."
            }
            code >= 500 -> "The laptop is busy (HTTP $code). It tries again on its own."
            else -> "The laptop answered $message."
        }
    }

    private fun open(path: String, timeoutS: Int, connectS: Int = 15): Pair<HttpURLConnection, String> {
        val base = prefs.base ?: throw Unpaired()
        require(path.startsWith("/")) { "path" }
        val cookie = prefs.inboxCookie ?: throw Unpaired()
        val conn = URL(base + path).openConnection() as HttpURLConnection
        conn.connectTimeout = connectS * 1000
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
            if (code != 200 && code != 404) {
                // The laptop's refusals say why (rt-b7265fdc4a3d): keep it for the line the tab shows.
                val err = try { conn.errorStream?.bufferedReader()?.use { it.readText() }?.let { JSONObject(it) } } catch (e: Exception) { null }
                throw Failed("HTTP $code", code, err)
            }
            val body = (if (code == 200) conn.inputStream else conn.errorStream).bufferedReader().use { it.readText() }
            if (code == 404) throw Failed("not found", 404, try { JSONObject(body) } catch (e: Exception) { null })
            return JSONObject(body).also { reached() }
        } finally {
            conn.disconnect()
        }
    }

    /** POST JSON with the app header and this origin, which the server requires for every app write. `once` keeps Android
     *  from sending it a second time by itself when the connection drops. */
    fun postJson(path: String, body: JSONObject, timeoutS: Int = 30, connectS: Int = 15, once: Boolean = false): Pair<Int, JSONObject> {
        preview?.let { return it.post(path, body) }
        val (conn, base) = open(path, timeoutS, connectS)
        try {
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            conn.setRequestProperty("Accept", "application/json")
            conn.setRequestProperty("X-PMOS-App", "1")
            conn.setRequestProperty("Origin", base)
            val raw = body.toString().toByteArray(Charsets.UTF_8)
            if (once) conn.setFixedLengthStreamingMode(raw.size)
            conn.outputStream.use { it.write(raw) }
            val code = check(conn)
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() } ?: "{}"
            if (code in 200..299) reached()
            return code to (try { JSONObject(text) } catch (e: Exception) { JSONObject() })
        } finally {
            conn.disconnect()
        }
    }

    /**
     * POST raw bytes (an attached image, rt-b7265fdc4a3d) with the app header and this origin, the same gates as a
     * JSON write. Returns the status and the laptop's JSON answer.
     */
    fun postBytes(path: String, bytes: ByteArray, type: String, timeoutS: Int = 60): Pair<Int, JSONObject> {
        preview?.let { return it.post(path, JSONObject()) }
        val (conn, base) = open(path, timeoutS)
        try {
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.setFixedLengthStreamingMode(bytes.size)
            conn.setRequestProperty("Content-Type", type)
            conn.setRequestProperty("Accept", "application/json")
            conn.setRequestProperty("X-PMOS-App", "1")
            conn.setRequestProperty("Origin", base)
            conn.outputStream.use { it.write(bytes) }
            val code = check(conn)
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() } ?: "{}"
            if (code in 200..299) reached()
            return code to (try { JSONObject(text) } catch (e: Exception) { JSONObject() })
        } finally {
            conn.disconnect()
        }
    }

    /** GET raw bytes (a PDF for the PDF viewer, or a viewer page's image), at most `max` bytes. */
    /** `heard` gets the response's headers by name, before the bytes come back. */
    fun getBytes(path: String, max: Int = 26 * 1024 * 1024, heard: ((String) -> String?) -> Unit = {}): Pair<String, ByteArray> {
        preview?.bytes(path)?.let { heard { name -> preview?.header(path, name) }; return it }
        val (conn, _) = open(path, 60)
        try {
            val code = check(conn)
            if (code != 200) throw Failed("HTTP $code", code)
            reached()
            heard { conn.getHeaderField(it) }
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

    /** The laptop answered: tell the app (1.5.2). A listener's own error never fails the request. */
    private fun reached() {
        try { onReached?.invoke() } catch (e: Exception) { }
    }

    companion object {
        /** What a missing page means. A laptop that knows the page and has it switched off says so itself. An older one
         *  has no words for it. */
        fun missing(said: String): String = said.trim().takeIf { it.isNotEmpty() && it != "No such page." }
            ?: "The laptop is still on the older Switchboard server. It updates on its own shortly."

        @Volatile var preview: Preview? = null
        /** Whether screens keep codes, passwords and keys out of pictures. The preview's are invented, so it only does when asked. */
        val guards: Boolean get() = preview?.guards ?: true

        /**
         * Called on any 2xx answer from the laptop, from the request's own thread (1.5.2). The header's "can't reach
         * the laptop for 35 min" stayed while CoS was loading fine (the owner, Dec 10 2026), because only the
         * background watch counted as reaching the laptop; now every answer does.
         */
        @Volatile var onReached: (() -> Unit)? = null

        /**
         * Pair natively: the one-time code goes to /pair as the page's own form would send it, and the cookie comes
         * back in Set-Cookie. Returns null on success, else the reason to show. The cookie is never put in a WebView.
         */
        fun pair(link: PairLink): Pair<String?, String?> {
            val conn = URL("${link.base}/pair").openConnection() as HttpURLConnection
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
