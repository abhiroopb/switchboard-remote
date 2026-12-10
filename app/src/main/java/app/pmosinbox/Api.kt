package app.pmosinbox

import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.net.ssl.HttpsURLConnection

/**
 * Native calls to the paired laptop's console endpoints, carrying the pairing cookie from the WebView store. Only
 * ever the paired origin (https, the paired host and port); redirects are never followed.
 */
class Api(private val prefs: Prefs) {

    class Unpaired : Exception("not paired")
    class Failed(why: String) : Exception(why)

    private val main = Handler(Looper.getMainLooper())

    private fun cookie(base: String): String {
        val latch = CountDownLatch(1)
        var value: String? = null
        val read = { value = try { CookieManager.getInstance().getCookie("$base/") } catch (e: Exception) { null } }
        if (Looper.myLooper() == Looper.getMainLooper()) read() else {
            main.post { read(); latch.countDown() }
            if (!latch.await(10, TimeUnit.SECONDS)) throw Failed("cookie store not ready")
        }
        return value ?: throw Unpaired()
    }

    private fun open(path: String, timeoutS: Int): Pair<HttpsURLConnection, String> {
        val base = prefs.base ?: throw Unpaired()
        require(path.startsWith("/")) { "path" }
        val conn = URL(base + path).openConnection() as HttpsURLConnection
        conn.connectTimeout = 15_000
        conn.readTimeout = timeoutS * 1000
        conn.instanceFollowRedirects = false
        conn.useCaches = false
        conn.setRequestProperty("Cookie", cookie(base))
        return conn to base
    }

    private fun check(conn: HttpURLConnection): Int {
        val code = conn.responseCode
        if (code == 401) throw Unpaired()
        return code
    }

    /** GET a JSON object. Blocking: call off the main thread. */
    fun getJson(path: String, timeoutS: Int = 40): JSONObject {
        val (conn, _) = open(path, timeoutS)
        try {
            conn.setRequestProperty("Accept", "application/json")
            val code = check(conn)
            if (code != 200 && code != 404) throw Failed("HTTP $code")
            val body = (if (code == 200) conn.inputStream else conn.errorStream).bufferedReader().use { it.readText() }
            if (code == 404) throw Failed("not found")
            return JSONObject(body)
        } finally {
            conn.disconnect()
        }
    }

    /** POST JSON with the app header the server requires for a send. */
    fun postJson(path: String, body: JSONObject): Pair<Int, JSONObject> {
        val (conn, base) = open(path, 90)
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

    /** GET raw bytes (a PDF for the PDF viewer), at most `max` bytes. */
    fun getBytes(path: String, max: Int = 26 * 1024 * 1024): ByteArray {
        val (conn, _) = open(path, 60)
        try {
            val code = check(conn)
            if (code != 200) throw Failed("HTTP $code")
            conn.inputStream.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    if (out.size() > max) throw Failed("too large")
                }
                return out.toByteArray()
            }
        } finally {
            conn.disconnect()
        }
    }
}
